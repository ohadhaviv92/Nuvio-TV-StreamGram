"""Exercise the real dev tree and the Stable bootstrap without pushing or dispatching."""
import contextlib
import importlib.util
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("watch", Path(__file__).with_name("sync-streamgram-tv.py"))
watch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(watch)


class Integration(unittest.TestCase):
    def test_dev(self):
        watch.verify("HEAD")

    def test_stable_bootstrap_and_missing_hooks(self):
        baseline = watch.run("git", "rev-parse", "HEAD")
        with watch.candidate_tree(watch.BOOTSTRAP) as directory:
            watch.bootstrap_stable(directory, baseline)
            watch.restore_stable_integration(directory, baseline)
            with contextlib.chdir(directory):
                watch.run("git", "add", "-u")
                watch.run("git", "diff", "--cached", "--check")
                tree = watch.run("git", "write-tree")
                watch.verify(tree, baseline)
                root = Path("app/src/main/java/com/nuvio/tv")
                for name, hook in [
                    ("NuvioApplication.kt", "StreamGramHost.beginStartup(launchedAt)"),
                    ("MainActivity.kt", "waitingForTelegram ||"),
                    ("data/repository/AddonRepositoryImpl.kt", "StreamGramHost.addonLoaded(url, success = true)"),
                    ("data/local/AddonPreferences.kt", "StreamGramOption.RememberOrder.enabled"),
                    ("data/local/LayoutPreferenceDataStore.kt", ".withCatalogPreference(remember)"),
                ]:
                    path = root / name
                    path.write_text(path.read_text().replace(hook, ""))
                watch.run("git", "add", "-u")
                with self.assertRaises(ValueError) as failure:
                    watch.verify(watch.run("git", "write-tree"), baseline)
                for name in ("NuvioApplication", "MainActivity", "AddonRepositoryImpl",
                             "AddonPreferences", "LayoutPreferenceDataStore"):
                    self.assertIn(name + ".kt: missing", str(failure.exception))


if __name__ == "__main__":
    unittest.main()
