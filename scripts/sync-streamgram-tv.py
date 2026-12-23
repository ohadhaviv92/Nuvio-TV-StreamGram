"""Watch published Nuvio TV releases and StreamGram archives. Only --apply may push or dispatch."""
import argparse
import contextlib
from copy import deepcopy
from streamgram_channels import prerelease, select, version_order
from streamgram_integration import verify, FORK_FILES
import hashlib
import json
import re
import subprocess
import tarfile
import tempfile
from pathlib import Path

NUVIO = "NuvioMedia/NuvioTV"
UPSTREAM = "ohadhaviv92/streamgram"
FORK = "ohadhaviv92/Nuvio-TV-StreamGram"
BRANCH = "dev"
WORKFLOW = "android-release.yml"
PINS = Path("streamgram/tv-versions.json")
CONFIG = Path("app/build.gradle.kts")
TAG = re.compile(r"v[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?")


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def api(repo, path):
    return json.loads(run("gh", "api", f"repos/{repo}/{path}"))


def verify_archive(path, pin):
    with path.open("rb") as source:
        if hashlib.file_digest(source, "sha256").hexdigest() != pin["sha256"]:
            raise ValueError("StreamGram archive checksum mismatch")
    with tarfile.open(path, "r:gz") as archive:
        manifests = [m for m in archive if m.name in ("streamgram-release.json", "./streamgram-release.json")]
        if len(manifests) != 1 or not manifests[0].isfile() or manifests[0].size > 1024 * 1024:
            raise ValueError("Expected one StreamGram release manifest")
        metadata = json.load(archive.extractfile(manifests[0]))
        if any(metadata[k] != pin[k] for k in ("version", "commit")):
            raise ValueError("StreamGram archive does not match its release tag")


def fetch_pin(release):
    tag = release["tag_name"]
    name = f"streamgram-{tag}-portable.tar.gz"
    url = f"https://github.com/{UPSTREAM}/releases/download/{tag}/{name}"
    asset, = [a for a in release["assets"] if a["browser_download_url"] == url]
    if not re.fullmatch("sha256:[a-f0-9]{64}", asset.get("digest") or ""):
        raise ValueError("Missing GitHub asset digest")
    pin = dict(version=tag[1:], commit=api(UPSTREAM, f"commits/{tag}")["sha"],
               url=url, sha256=asset["digest"].split(":")[1])
    with tempfile.TemporaryDirectory() as tmp:
        run("gh", "release", "download", tag, "--repo", UPSTREAM, "--pattern", name, "--dir", tmp)
        verify_archive(Path(tmp) / name, pin)
    return pin


def tv_version(name):
    base, marker, bundled = name.split("+sg.", 1)[0].partition(".sg.")
    if marker and not TAG.fullmatch("v" + bundled):
        raise ValueError("Invalid StreamGram suffix")
    return base


def bump(config):
    code, name = version_values(config)
    version = tv_version(name)
    match = re.fullmatch(r"(\d+\.\d+\.)(\d+)(-(?:alpha|beta|rc)\.)(\d+)", version)
    if match:
        new = "".join(match.groups()[:3]) + str(int(match[4]) + 1)
    elif re.fullmatch(r"\d+\.\d+\.\d+", version):
        base, patch = version.rsplit(".", 1)
        new = f"{base}.{int(patch) + 1}"
    else:
        raise ValueError("Unexpected TV versionName")
    return set_version(config, code + 1, new), new


def dispatch(tag):
    print(f"Starting APK build for {tag}")
    run("gh", "workflow", "run", WORKFLOW, "--repo", FORK, "--ref", tag,
        "-f", "mode=publish", "-f", "bundle_credentials=true")


def resume(tag):
    # Successful releases outlive workflow history. Never rebuild a published tag.
    published = json.loads(run("gh", "release", "list", "--repo", FORK,
                               "--limit", "100", "--json", "tagName,isDraft"))
    if any(r["tagName"] == tag and not r.get("isDraft") for r in published):
        return True
    sha = run("git", "rev-parse", f"refs/tags/{tag}^{{commit}}")
    runs = api(FORK, f"actions/workflows/{WORKFLOW}/runs?head_sha={sha}&event=workflow_dispatch")
    attempts = [r for r in runs["workflow_runs"] if r["head_branch"] in (None, tag, BRANCH)]
    if any(r["status"] != "completed" for r in attempts):
        print(f"{tag} already running")
    elif len(attempts) >= 2:
        raise RuntimeError(f"Automatic retry exhausted. Inspect APK build for {tag} and rerun manually.")
    else:
        verify(sha, sha)
        dispatch(tag)


def releases(repo):
    pages = json.loads(run("gh", "api", "--paginate", "--slurp", f"repos/{repo}/releases?per_page=100"))
    return [r for page in pages for r in page]


def channels(tv, sg):
    choices = {}
    for stable in (True, False):
        t, g = select(tv, "", stable), select(sg, "v", stable)
        if t and g:
            choices["beta" if prerelease(t) or prerelease(g) else "stable"] = (t, g)
    return choices


def version_values(config):
    code, = re.findall(r"^ *versionCode = ([0-9]+)$", config, re.M)
    name, = re.findall(r'^ *versionName = "([^"]+)"$', config, re.M)
    return int(code), name


def version_key(name):
    return version_order(tv_version(name))


def set_version(config, code, name):
    version_values(config)
    config = re.sub(r"^( *versionCode = )\d+$", lambda m: m[1] + str(code), config, flags=re.M)
    return re.sub(r'^( *versionName = )"[^"]+"$', lambda m: m[1] + f'"{name}"', config, flags=re.M)


def merge_nuvio(commit, original):
    # Resolve only version drift. A conflicting change to the build itself must fail.
    base = run("git", "merge-base", "HEAD", commit)
    if base == commit:
        return
    try:
        run("git", "-c", "user.name=github-actions[bot]", "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com", "merge", "--no-ff", "--no-commit", commit)
    except subprocess.CalledProcessError:
        if run("git", "diff", "--name-only", "--diff-filter=U") != str(CONFIG):
            raise
        with tempfile.TemporaryDirectory() as tmp:
            files = []
            for ref in ("HEAD", base, commit):
                path = Path(tmp) / ref
                source = run("git", "show", f"{ref}:{CONFIG}") + "\n"
                path.write_text(set_version(source, *version_values(original)))
                files.append(str(path))
            merged = run("git", "merge-file", "-p", *files)
            CONFIG.write_text(merged + "\n")
    # Upstream workflows must never replace the fork's signing or sync jobs.
    run("git", "restore", "--source=HEAD", "--staged", "--worktree", "--", ".github/workflows")


BOOTSTRAP = "4cb3e3492a1e17a911702e74926bedecd593edea"  # Nuvio 1.1.1
BOT = ("git", "-c", "user.name=github-actions[bot]", "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com")


def restore_stable_integration(directory, baseline):
    # A separate checkout keeps dev's newer Nuvio beta out of the stable APK.
    def git(*args):
        return run(*BOT, "-C", str(directory), *args)

    # Share the fork's integration, updater and trusted build workflows across both trees.
    shared = [*FORK_FILES, ".gitignore", "STREAMGRAM-TV.md", "STREAMGRAM-STARTUP-AND-ORDERING.md",
              "app/src/*/java/com/nuvio/tv/updater/StreamGramUpdaterTest.kt"]
    for name in ("AbiSelector", "UpdateDownloadStore", "UpdateRepository", "ReleaseSelector",
                 "VersionUtils", "VersionUtilsTest", "ReleaseSelectorTest"):
        shared.append(f"app/src/*/java/com/nuvio/tv/updater/{name}.kt")
    git("restore", f"--source={baseline}", "--staged", "--worktree", "--", *shared)
    for source in (directory / "app/src").glob("*/java/**/*.kt"):
        text = source.read_text()
        if "import android.util.Log\n" in text:
            source.write_text(text.replace("import android.util.Log\n",
                                           "import com.nuvio.tv.streamgram.StreamGramLog as Log\n"))


def snapshot(tag):
    return json.loads(run("git", "show", f"refs/tags/{tag}:{PINS}"))


def same_sources(pins, pair):
    tv, sg = pair
    return (pins["nuvio"]["tag"] == tv["tag_name"] and
            "v" + pins["streamgram"]["version"] == sg["tag_name"])


def next_version(channel, upstream, last):
    base = upstream.split("-")[0]
    if channel == "beta" and "-" not in upstream:
        # A StreamGram-only preview must also look like a beta to older clients.
        major, minor, patch = base.split(".")
        upstream = f"{major}.{minor}.{int(patch)+1}-beta.1"
    if not last or version_key(upstream) > version_key(last):
        return upstream
    major, minor, patch = tv_version(last).split("-")[0].split(".")
    if channel == "stable":
        return f"{major}.{minor}.{int(patch)+1}"
    # A TV-only candidate keeps its upstream beta number until the next sync.
    previous = re.sub(r"\.rc\.\d+$", "", tv_version(last))
    suffix = re.search(r"-(alpha|beta|rc)\.(\d+)$", previous)
    if suffix:
        return f"{major}.{minor}.{patch}-{suffix[1]}.{int(suffix[2])+1}"
    return f"{major}.{minor}.{int(patch)+1}-beta.1"


def sync(apply):
    pins = json.loads(PINS.read_text())
    state = pins.get("tvSync", {})
    original = CONFIG.read_text()
    code, current = version_values(original)
    pairs = channels(releases(NUVIO), releases(UPSTREAM))
    if not pairs:
        raise ValueError("No published source pair")
    for name, (tv, sg) in pairs.items():
        print(f"{name} sources: Nuvio {tv['tag_name']}, StreamGram {sg['tag_name']}")
    if apply and state.get("tag") and not resume(state["tag"]):
        return
    stable_tag = state.get("stableTag")
    stable = snapshot(stable_tag) if stable_tag else None
    # Publish at most one version per tick. A newer stable build needs a fresh
    # beta build too, since Android will reject a lower versionCode.
    for channel, pair in pairs.items():
        # The initial stable pair predates channel tracking. It was never a TV release.
        if channel == "stable" and not stable_tag and state.get("stableBaseline") == [
            source["tag_name"] for source in pair
        ]:
            continue
        previous = stable if channel == "stable" else pins
        if previous and same_sources(previous, pair) and (
            channel == "stable" or state.get("channel", "beta") == "beta"
        ):
            continue
        break
    else:
        print("Both channels are current")
        return
    tv, sg = pair
    tag = tv["tag_name"]
    separate = channel == "stable" and version_order(tag) < version_order(pins["nuvio"]["tag"])
    if previous:
        if version_order(tag) < version_order(previous["nuvio"]["tag"]) or (
                version_order(sg["tag_name"][1:]) < version_order(previous["streamgram"]["version"])):
            raise ValueError("Refusing to roll back a source pin")
    target_pins = deepcopy(pins)
    target_pins["streamgram"] = fetch_pin(sg)
    if previous:
        old = previous["streamgram"]
        if old["version"] == sg["tag_name"][1:] and any(
            old[k] != target_pins["streamgram"][k] for k in ("commit", "sha256")
        ):
            raise ValueError("Pinned StreamGram release changed")
    if tag == pins["nuvio"]["tag"]:
        commit = pins["nuvio"]["commit"]
    else:
        commit = verify_nuvio(tag)
    if previous and previous["nuvio"]["tag"] == tag and previous["nuvio"]["commit"] != commit:
        raise ValueError("Pinned Nuvio tag changed")
    upstream_code, upstream_version = version_values(run("git", "show", f"{commit}:{CONFIG}"))
    if upstream_version != tag:
        raise ValueError("Nuvio version does not match release tag")
    target_pins["nuvio"] = {"tag": tag, "commit": commit}
    for key, release in (("nuvio", tv), ("streamgram", sg)):
        target_pins[key]["prerelease"] = prerelease(release)
    code = max(code, state.get("code", 0), upstream_code - 1) + 1
    last = stable_tag.removeprefix("streamgram-tv-v") if stable_tag else None
    version = next_version(channel, tag, last if channel == "stable" else current)
    version += f"+sg.{target_pins['streamgram']['version']}.build.{code}"
    target = "streamgram-tv-v" + version
    state = {"tag": target, "channel": channel, "code": code}
    if channel == "stable" or stable_tag:
        state["stableTag"] = target if channel == "stable" else stable_tag
    elif "stableBaseline" in pins.get("tvSync", {}):
        state["stableBaseline"] = pins["tvSync"]["stableBaseline"]
    target_pins["tvSync"] = state
    print(f"{channel}: Nuvio {tag}, StreamGram {sg['tag_name']} -> {target}")
    if not apply:
        print("Preview only. No changes.")
        return
    publish_plan(pins, target_pins, separate, stable, stable_tag, version)


def verify_nuvio(tag):
    commit = api(NUVIO, f"commits/{tag}")["sha"]
    run("git", "fetch", "--no-tags", f"https://github.com/{NUVIO}.git", f"refs/tags/{tag}")
    if run("git", "rev-parse", "FETCH_HEAD^{commit}") != commit:
        raise ValueError("Nuvio tag changed during fetch")
    return commit


def publish_plan(pins, target_pins, separate, stable, stable_tag, version):
    state = target_pins["tvSync"]
    target, code, channel = state["tag"], state["code"], state["channel"]
    commit = target_pins["nuvio"]["commit"]
    if run("git", "status", "--porcelain", "--untracked-files=no") or run("git", "branch", "--show-current") != BRANCH:
        raise ValueError("Expected a clean checkout of dev")
    message = f"Sync {channel} TV {version}"
    baseline = run("git", "rev-parse", "HEAD")
    with candidate_tree(baseline) as dev:
        if separate:
            with candidate_tree(stable_tag or BOOTSTRAP) as directory:
                base = stable["nuvio"]["commit"] if stable else BOOTSTRAP
                if not stable_tag:
                    bootstrap_stable(directory, baseline)
                with contextlib.chdir(directory):
                    merge_release(base, commit)
                    restore_stable_integration(directory, baseline)
                    revision = commit_candidate(target_pins, code, version, message)
                verify(revision, baseline)
            pins["tvSync"] = state
            with contextlib.chdir(dev):
                PINS.write_text(json.dumps(pins, indent=2) + "\n")
                run(*BOT, "commit", "-am", message)
                dev_revision = run("git", "rev-parse", "HEAD")
        else:
            with contextlib.chdir(dev):
                merge_release(pins["nuvio"]["commit"], commit)
                revision = commit_candidate(target_pins, code, version, message)
            verify(revision, baseline)
            dev_revision = revision

        # Nothing touches dev, the remote or the release workflow until verification succeeds.
        run("git", "push", "--atomic", "origin", f"{dev_revision}:refs/heads/{BRANCH}", f"{revision}:refs/tags/{target}")
        run("git", "merge", "--ff-only", dev_revision)
    dispatch(target)


@contextlib.contextmanager
def candidate_tree(ref):
    with tempfile.TemporaryDirectory() as tmp:
        directory = Path(tmp).resolve() / "candidate"
        run("git", "worktree", "add", "--quiet", "--detach", str(directory), ref)
        try:
            yield directory
        finally:
            run("git", "worktree", "remove", "--force", str(directory))


def bootstrap_stable(directory, baseline):
    patch = subprocess.check_output(["git", "show", f"{baseline}:streamgram/nuvio-1.1.1.patch"])
    subprocess.run(["git", "-C", str(directory), "apply", "--index", "-"], input=patch, check=True)
    run(*BOT, "-C", str(directory), "commit", "-m", "Integrate StreamGram on Nuvio 1.1.1")


def merge_release(base, commit):
    if base != commit:
        run("git", "merge-base", "--is-ancestor", base, commit)
        merge_nuvio(commit, CONFIG.read_text())


def commit_candidate(pins, code, version, message):
    PINS.write_text(json.dumps(pins, indent=2) + "\n")
    CONFIG.write_text(set_version(CONFIG.read_text(), code, version))
    run("git", "add", "-u")
    run("git", "diff", "--cached", "--check")
    run(*BOT, "commit", "-m", message)
    return run("git", "rev-parse", "HEAD")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true")
    sync(parser.parse_args().apply)
