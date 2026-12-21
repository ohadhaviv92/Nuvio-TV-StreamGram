"""Watch published Nuvio TV releases and StreamGram archives. Only --apply may push or dispatch."""
import argparse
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


def latest(releases, prefix="v"):
    return max((r for r in releases if not r["draft"] and r["published_at"]
                and r["tag_name"].startswith(prefix) and TAG.fullmatch("v" + r["tag_name"].removeprefix(prefix))),
               key=lambda r: (r["published_at"], r["id"]))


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
    base, marker, bundled = name.partition(".sg.")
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
                               "--limit", "100", "--json", "tagName"))
    if any(r["tagName"] == tag for r in published):
        print(f"{tag} already released")
        return
    sha = run("git", "rev-parse", f"refs/tags/{tag}^{{commit}}")
    runs = api(FORK, f"actions/workflows/{WORKFLOW}/runs?head_sha={sha}&event=workflow_dispatch")
    attempts = [r for r in runs["workflow_runs"] if r["head_branch"] in (None, tag, BRANCH)]
    if any(r["status"] != "completed" or r["conclusion"] == "success" for r in attempts):
        print(f"{tag} already running or completed")
    elif len(attempts) >= 2:
        raise RuntimeError(f"Automatic retry exhausted. Inspect APK build for {tag} and rerun manually.")
    else:
        dispatch(tag)


def newer(repo, current):
    pages = json.loads(run("gh", "api", "--paginate", "--slurp", f"repos/{repo}/releases?per_page=100"))
    releases = [r for page in pages for r in page]
    release = latest(releases, "v" if repo == UPSTREAM else "")
    print(f"{repo}: pinned {current}, newest published {release['tag_name']}")
    if release["tag_name"] == current:
        return None
    previous = next(r for r in releases if r["tag_name"] == current)
    if (release["published_at"], release["id"]) <= (previous["published_at"], previous["id"]):
        raise ValueError("Refusing to roll back the current pin")
    return release


def version_values(config):
    code, = re.findall(r"^ *versionCode = ([0-9]+)$", config, re.M)
    name, = re.findall(r'^ *versionName = "([^"]+)"$', config, re.M)
    return int(code), name


def version_key(name):
    match = re.fullmatch(r"(\d+)\.(\d+)\.(\d+)(?:-(alpha|beta|rc)\.(\d+))?", tv_version(name))
    if not match:
        raise ValueError(f"Unsupported TV version {name}")
    return (*map(int, match.groups()[:3]), ("alpha", "beta", "rc", None).index(match[4]), int(match[5] or 0))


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


def sync(apply):
    pins = json.loads(PINS.read_text())
    sg = newer(UPSTREAM, "v" + pins["streamgram"]["version"])
    tv = newer(NUVIO, pins["nuvio"]["tag"])
    if not sg and not tv:
        if not apply:
            release = api(UPSTREAM, "releases/tags/v" + pins["streamgram"]["version"])
            if fetch_pin(release) != pins["streamgram"]:
                raise ValueError("Published archive differs from the current pin")
        elif pins.get("tvSync"):
            resume(pins["tvSync"]["tag"])
        return
    if sg:
        pins["streamgram"] = fetch_pin(sg)
    original = CONFIG.read_text()
    bumped, version = bump(original)
    code, _ = version_values(bumped)
    if tv:
        tag = tv["tag_name"]
        commit = api(NUVIO, f"commits/{tag}")["sha"]
        run("git", "fetch", "--no-tags", f"https://github.com/{NUVIO}.git", f"refs/tags/{tag}")
        if run("git", "rev-parse", "FETCH_HEAD^{commit}") != commit:
            raise ValueError("Nuvio tag changed during fetch")
        run("git", "merge-base", "--is-ancestor", pins["nuvio"]["commit"], commit)
        upstream_code, upstream_version = version_values(run("git", "show", f"{commit}:{CONFIG}"))
        if upstream_version != tag.removeprefix("v"):
            raise ValueError("Nuvio version does not match release tag")
        code = max(code, upstream_code)
        if version_key(upstream_version) > version_key(version_values(original)[1]):
            version = upstream_version
        pins["nuvio"] = {"tag": tag, "commit": commit}
    version += ".sg." + pins["streamgram"]["version"]
    target = "streamgram-tv-v" + version
    print(f"Verified sources for {target}, Android versionCode {code}")
    if not apply:
        print("Preview only. No changes.")
        return
    if run("git", "status", "--porcelain", "--untracked-files=no") or run("git", "branch", "--show-current") != BRANCH:
        raise ValueError("Expected a clean checkout of dev")
    if tv:
        merge_nuvio(commit, original)
    pins["tvSync"] = {"tag": target}
    PINS.write_text(json.dumps(pins, indent=2) + "\n")
    CONFIG.write_text(set_version(CONFIG.read_text(), code, version))
    run("git", "add", "--", str(PINS), str(CONFIG))
    run("git", "diff", "--cached", "--check")
    run("git", "-c", "user.name=github-actions[bot]",
        "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com",
        "commit", "-m", f"Sync Nuvio {pins['nuvio']['tag']} and StreamGram {pins['streamgram']['version']} for TV {version}")
    run("git", "push", "--atomic", "origin", f"HEAD:refs/heads/{BRANCH}", f"HEAD:refs/tags/{target}")
    dispatch(target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true")
    sync(parser.parse_args().apply)
