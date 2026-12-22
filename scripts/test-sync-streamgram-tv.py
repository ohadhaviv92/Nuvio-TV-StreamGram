"""Offline tests for the TV release watcher. Never use GitHub credentials."""
import hashlib
from streamgram_channels import validate_channel
import importlib.util
import io
import json
import os
import subprocess
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("watch", Path(__file__).with_name("sync-streamgram-tv.py"))
watch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(watch)


def release(number, draft=False):
    return dict(id=number, published_at=f"2026-12-{number:02d}", draft=draft,
                tag_name=f"v1.{number}.0-beta.1", prerelease=True)


class Watcher(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(tmp.name)
        watch.PINS.parent.mkdir()
        watch.CONFIG.parent.mkdir(parents=True)
        watch.PINS.write_text(json.dumps({"streamgram": {"version": "1.2.0-beta.1"}, "node": {}, "nuvio": {"tag":"1.1.0-beta.9"}}))
        watch.CONFIG.write_text('        versionCode = 167\n        versionName = "1.1.0-beta.9"\n')
        self.releases = [release(2), release(5, True), release(4), release(3)]
        self.calls = []

    def mock_gh(self, *args):
        if args[0] == "gh":
            self.calls.append(args)
            if args[1] == "api":
                if watch.NUVIO in args[-1]:
                    return json.dumps([[dict(release(1), tag_name="1.1.0-beta.9")]])
                return json.dumps([self.releases])
            if args[1] == "release":
                return "[]"
            self.assertEqual(args[1:3], ("workflow", "run"))
            return ""
        return subprocess.check_output(args, text=True).strip()

    def test_channels(self):
        stable = dict(release(1), tag_name="1.0.0", prerelease=False)
        final = dict(stable, tag_name="v1.2.0")
        tv_beta = dict(stable, tag_name="1.1.0-beta.1")
        sg_beta = dict(final, tag_name="v1.3.0-beta.1")
        for tv in (stable, tv_beta):
            for sg in (final, sg_beta):
                pairs = watch.channels([stable, tv], [final, sg])
                self.assertEqual(pairs["stable"], (stable, final))
                if tv != stable or sg != final:
                    self.assertEqual(pairs["beta"], (tv, sg))
                else:
                    self.assertNotIn("beta", pairs)
        for metadata in ({"prerelease": True}, {"name": "Preview 1.4.0"}):
            other = dict(final, tag_name="v1.4.0", **metadata)
            self.assertEqual(watch.channels([stable], [final, other])["stable"], (stable, final))
        self.assertEqual(watch.next_version("beta", "1.2.0", "1.2.0"), "1.2.1-beta.1")

    def test_publisher_fails_closed(self):
        info = dict(tag="test", version="1.2.0+sg.1.3.0.build.101", versionCode=101,
                    pins=dict(streamgram=dict(version="1.3.0"), nuvio=dict(tag="1.2.0"),
                              tvSync=dict(tag="test", channel="stable")))
        self.assertFalse(validate_channel(info))
        info["pins"]["streamgram"]["prerelease"] = True
        with self.assertRaises(ValueError):
            validate_channel(info)

    def test_current(self):
        self.releases = [release(2)]
        with patch.object(watch, "run", self.mock_gh):
            watch.sync(True)
        self.assertEqual(len(self.calls), 2)

    def test_version(self):
        config = '    versionCode = 1087\n    versionName = "1.2.0"\n'
        updated, version = watch.bump(config)
        self.assertEqual(version, "1.2.1")
        self.assertIn("versionCode = 1088", updated)
        with self.assertRaises(ValueError):
            watch.bump(config + config)

    def test_bundled_version_is_replaced_on_each_update(self):
        config = '    versionCode = 1088\n    versionName = "1.2.0-beta.9.sg.1.3.0"\n'
        self.assertEqual(watch.bump(config)[1], "1.2.0-beta.10")
        self.assertLess(watch.version_key("1.2.0-beta.9.sg.1.3.0"), watch.version_key("1.2.0-beta.10"))
        self.assertEqual(watch.bump(config.replace("-beta.9", ""))[1], "1.2.1")

    def test_fork_candidate_preserves_upstream_beta_sequence(self):
        candidate = "1.2.0-beta.9.rc.1+sg.1.3.0.build.1089"
        self.assertGreater(watch.version_key(candidate), watch.version_key("1.2.0-beta.9"))
        for upstream in ("1.2.0-beta.9", "1.2.0-beta.10"):
            self.assertEqual(watch.next_version("beta", upstream, candidate), "1.2.0-beta.10")

    def test_existing_stable_pair_waits_for_a_source_change(self):
        pins = json.loads(watch.PINS.read_text())
        pins["tvSync"] = {"stableBaseline": ["1.0.0", "v1.0.0"]}
        pins["nuvio"]["commit"] = "base"
        watch.PINS.write_text(json.dumps(pins))
        tv = dict(release(1), tag_name="1.0.0", prerelease=False)
        sg = dict(tv, tag_name="v1.0.0")
        beta = dict(release(1), tag_name=pins["nuvio"]["tag"])
        with patch.object(watch, "releases", side_effect=[[tv, beta], [sg, release(2)], [tv, beta], [sg, release(3)]]), \
             patch.object(watch, "fetch_pin", return_value=dict(version="1.3.0-beta.1")) as fetch, \
             patch.object(watch, "run", return_value=watch.CONFIG.read_text()), \
             patch.object(watch, "publish_plan") as publish:
            watch.sync(True)
            fetch.assert_not_called()
            watch.sync(True)
            fetch.assert_called_once_with(release(3))
            updated = publish.call_args.args[1]["tvSync"]
            self.assertEqual(updated["stableBaseline"], pins["tvSync"]["stableBaseline"])
            self.assertEqual(updated["channel"], "beta")

    def test_configured_manual_dispatch(self):
        with patch.object(watch, "run", self.mock_gh):
            watch.dispatch("streamgram-tv-v1.2.0-beta.9")
        self.assertIn("bundle_credentials=true", self.calls[-1])
        self.assertIn("mode=publish", self.calls[-1])

    def test_stable_can_advance_while_nuvio_beta_is_unchanged(self):
        tv = dict(release(1), tag_name="1.1.0-beta.9")
        final = dict(tv, tag_name="1.0.0", prerelease=False)
        sg = dict(release(3), tag_name="v1.3.0", prerelease=False)
        source = dict(version="1.3.0", commit="c" * 40, sha256="a" * 64)
        old = dict(nuvio=dict(tag="1.0.0", commit="stable"), streamgram=dict(version="1.2.0"))
        pins = json.loads(watch.PINS.read_text())
        pins["nuvio"]["commit"] = "beta"
        pins["tvSync"] = dict(stableTag="streamgram-tv-v1.0.0", code=170, channel="beta")
        watch.PINS.write_text(json.dumps(pins))
        def config(*args):
            self.assertEqual(args[:2], ("git", "show"))
            return 'versionCode = 150\nversionName = "1.0.0"'
        with patch.object(watch, "releases", side_effect=[[tv, final], [sg]]), \
             patch.object(watch, "snapshot", return_value=old), \
             patch.object(watch, "verify_nuvio", return_value="stable"), \
             patch.object(watch, "fetch_pin", return_value=source), \
             patch.object(watch, "run", side_effect=config), \
             patch.object(watch, "publish_plan") as publish:
            watch.sync(True)
        dev, stable, separate, *_ = publish.call_args.args
        self.assertTrue(separate)
        self.assertEqual(dev["nuvio"]["commit"], "beta")
        self.assertEqual(stable["nuvio"]["commit"], "stable")
        self.assertEqual(stable["tvSync"]["tag"], "streamgram-tv-v1.0.1+sg.1.3.0.build.171")
        self.assertEqual(stable["tvSync"]["channel"], "stable")

    def test_archive(self):
        path = Path("server.tar.gz")
        pin = {"version": "1.2.0", "commit": "a" * 40}
        with tarfile.open(path, "w:gz") as archive:
            data = json.dumps(pin).encode()
            member = tarfile.TarInfo("./streamgram-release.json")
            member.size = len(data)
            archive.addfile(member, io.BytesIO(data))
        pin["sha256"] = hashlib.sha256(path.read_bytes()).hexdigest()
        watch.verify_archive(path, pin)
        with self.assertRaisesRegex(ValueError, "release tag"):
            watch.verify_archive(path, dict(pin, commit="b" * 40))
        with self.assertRaisesRegex(ValueError, "checksum"):
            watch.verify_archive(path, dict(pin, sha256="0" * 64))

    def test_merge_preserves_fork_and_upstream_changes(self):
        git = lambda *args: watch.run("git", "-c", "user.name=test", "-c", "user.email=t@example.org", *args)
        git("init", "-q", "-b", watch.BRANCH)
        workflow = Path(".github/workflows/build.yml")
        workflow.parent.mkdir(parents=True)
        workflow.write_text("fork workflow")
        original = watch.CONFIG.read_text()
        git("add", ".")
        git("commit", "-qm", "base")
        git("switch", "-qc", "upstream")
        watch.CONFIG.write_text(watch.bump(original)[0] + "upstream line\n")
        workflow.write_text("upstream workflow")
        Path("new.kt").write_text("upstream code\n")
        git("add", ".")
        git("commit", "-qm", "new release")
        commit = git("rev-parse", "HEAD")
        git("switch", "-q", watch.BRANCH)
        fork = "fork line\n" + original
        watch.CONFIG.write_text(fork)
        git("commit", "-qam", "fork")
        watch.merge_nuvio(commit, fork)
        self.assertIn("fork line", watch.CONFIG.read_text())
        self.assertIn("upstream line", watch.CONFIG.read_text())
        self.assertTrue(Path("new.kt").exists())
        self.assertEqual(workflow.read_text(), "fork workflow")

    def test_push_and_retry(self):
        def git(*args):
            return watch.run("git", *args)
        git("init", "-q", "-b", watch.BRANCH)
        git("init", "-q", "--bare", "remote.git")
        git("remote", "add", "origin", "remote.git")
        # Exercise the real verifier against the minimal repository, including rejection.
        Path("streamgram/integration-manifest.json").write_text(json.dumps({
            "app": {"Startup.kt": ["host.beginStartup()"]}
        }))
        hook = Path("app/Startup.kt")
        hook.write_text("host.beginStartup()\n")
        Path(".github/workflows").mkdir(parents=True)
        Path(".github/workflows/build.yml").write_text("fork workflow")
        git("add", "app", "streamgram", ".github")
        git("-c", "user.name=test", "-c", "user.email=test@example.org", "commit", "-qm", "upstream")
        pins = json.loads(watch.PINS.read_text())
        pins["nuvio"]["commit"] = git("rev-parse", "HEAD")
        watch.PINS.write_text(json.dumps(pins))
        git("add", "streamgram")
        git("-c", "user.name=test", "-c", "user.email=test@example.org", "commit", "-qm", "start")
        pin = {"version": "1.4.0-beta.1", "commit":"a" * 40, "sha256":"b" * 64}
        with patch.object(watch, "run", self.mock_gh), patch.object(watch, "fetch_pin", return_value=pin) as fetch:
            watch.sync(False)
            self.assertEqual(git("diff"), "")
            before = git("rev-parse", "HEAD")
            with watch.candidate_tree(before) as upstream:
                (upstream / hook).write_text("// host.beginStartup()\n")
                git("-C", str(upstream), "-c", "user.name=test", "-c", "user.email=test@example.org",
                    "commit", "-qam", "remove required hook")
                broken = git("-C", str(upstream), "rev-parse", "HEAD")
            target = json.loads(watch.PINS.read_text())
            target["nuvio"]["commit"] = broken
            target["tvSync"] = {"tag": "broken", "code": 168, "channel": "beta"}
            with self.assertRaisesRegex(ValueError, "Startup.kt: missing host.beginStartup"):
                watch.publish_plan(pins, target, False, None, None, "1.1.0-beta.10")
            self.assertEqual(git("rev-parse", "HEAD"), before)
            self.assertEqual(git("--git-dir=remote.git", "for-each-ref"), "")
            self.assertFalse(any(call[1] == "workflow" for call in self.calls))
            watch.sync(True)
            fetch.assert_called_with(release(4))
            tag = "streamgram-tv-v1.1.0-beta.10+sg.1.4.0-beta.1.build.168"
            self.assertIn(tag, self.calls[-1])
            self.assertIn("bundle_credentials=true", self.calls[-1])
            self.assertEqual(git("rev-parse", "HEAD"), git("--git-dir=remote.git", "rev-parse", tag))
            self.assertIn("versionCode = 168", watch.CONFIG.read_text())
            self.assertEqual(watch.version_values(watch.CONFIG.read_text())[1], tag.removeprefix("streamgram-tv-v"))
            self.assertEqual(watch.bump(watch.CONFIG.read_text())[1], "1.1.0-beta.11")
            self.assertEqual(json.loads(watch.PINS.read_text())["tvSync"]["tag"], tag)
            git("fetch", "-q", "--tags", "origin")
            attempt = dict(head_branch=tag, status="completed", conclusion="failure")
            with patch.object(watch, "api", return_value={"workflow_runs": [attempt]}):
                watch.sync(True)
                self.assertIn(tag, self.calls[-1])
                attempt["status"] = "in_progress"
                watch.sync(True)
                self.assertEqual(self.calls[-1][1], "release")
            self.assertEqual(git("rev-list", "--count", "HEAD"), "3")


if __name__ == "__main__":
    unittest.main()
