"""Check the exact Git tree selected for an APK, without executing candidate code."""
import json
import re
import subprocess
from pathlib import Path

MANIFEST = Path("streamgram/integration-manifest.json")
TV = "app/src/main/java/com/nuvio/tv"


FORK_FILES = [
    ".github/workflows", "streamgram", "scripts/*streamgram*", "scripts/test-tv-gateway.cjs",
    "app/src/*/java/com/nuvio/tv/streamgram/*.kt", "app/src/main/cpp/streamgram",
    "app/src/main/res/values*/streamgram.xml", f"{TV}/ui/screens/settings/StreamGramSettingsScreen.kt",
]


def git(*args):
    return subprocess.check_output(["git", *args], text=True)


def compact(text):
    # Ignore formatting and commented-out hooks. Preserve quoted URLs.
    text = re.sub(r'"(?:\\.|[^"\\])*"|//[^\n]*|/\*.*?\*/|<!--.*?-->|^\s*#[^\n]*',
                  lambda m: m[0] if m[0].startswith('"') else "", text, flags=re.S | re.M)
    return "".join(text.split())


def verify(revision, baseline="HEAD"):
    # Read requirements from the pre-merge fork, never from an incoming upstream tree.
    manifest = json.loads(git("show", f"{baseline}:{MANIFEST}"))
    paths = set(git("ls-tree", "-r", "--name-only", revision).splitlines())
    if "native/usenet/android.gradle.kts" in paths or f"{TV}/core/usenet/BuiltInUsenetOrder.kt" in paths:
        manifest[TV]["core/usenet/BuiltInUsenetOrder.kt"] = ["localOrderKey(url)"]
        manifest[TV]["ui/screens/addon/AddonManagerViewModel.kt"] = ["map(::localOrderKey)"]

    errors = []
    for folder, files in manifest.items():
        for name, requirements in files.items():
            path = str(Path(folder) / name)
            if path not in paths:
                errors.append(f"{path}: missing file")
                continue
            source = compact(git("show", f"{revision}:{path}"))
            for requirement in requirements:
                choices = [requirement] if isinstance(requirement, str) else requirement
                if not any(compact(choice) in source for choice in choices):
                    errors.append(f"{path}: missing {' or '.join(choices)}")

    # The fork owns these files. Upstream changes to them require explicit review.
    changed = git("diff", "--name-only", baseline, revision, "--", *FORK_FILES)
    errors.extend(f"{path}: unexpected change to fork-owned file" for path in changed.splitlines()
                  if path != "streamgram/tv-versions.json")
    if errors:
        raise ValueError("StreamGram integration check failed:\n" + "\n".join(errors))
    print(f"StreamGram integration verified for {revision}")


if __name__ == "__main__":
    verify("HEAD")
