"""Shared release classification for the watcher and publisher."""
import re

PREVIEW = re.compile(r"(?:^|[\s._-])(alpha|beta|rc|preview)(?:[\s._-]|$)", re.I)
VERSION = re.compile(r"(\d+)\.(\d+)\.(\d+)(?:-([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*))?")


def prerelease(release):
    return bool(release.get("prerelease") or "-" in release["tag_name"]
                or PREVIEW.search(release.get("name") or ""))


def version_order(version):
    match = VERSION.fullmatch(version)
    if not match:
        raise ValueError(f"Unsupported version {version}")
    suffix = match[4]
    parts = tuple((0, int(s)) if s.isdigit() else (1, s) for s in (suffix or "").split("."))
    return (*map(int, match.groups()[:3]), suffix is None, parts)


def select(releases, prefix, stable):
    eligible = [r for r in releases if not r["draft"] and r["published_at"]
                and r["tag_name"].startswith(prefix)
                and VERSION.fullmatch(r["tag_name"].removeprefix(prefix))
                and not (stable and prerelease(r))]
    return max(eligible, key=lambda r: version_order(r["tag_name"].removeprefix(prefix)), default=None)


def validate_channel(info):
    pins = info["pins"]
    state = pins.get("tvSync", {})
    version = info["version"]
    beta = "-" in version
    for source, key in (("nuvio", "tag"), ("streamgram", "version")):
        if (pins[source].get("prerelease") or "-" in pins[source][key]) and not beta:
            raise ValueError(f"Cannot publish stable with prerelease {source}")
    if state.get("tag") == info["tag"] and "channel" in state:
        if state["channel"] != ("beta" if beta else "stable"):
            raise ValueError("Release channel differs from sync plan")
        if not version.endswith(f"+sg.{pins['streamgram']['version']}.build.{info['versionCode']}"):
            raise ValueError("Bundled version or Android code mismatch")
    return beta
