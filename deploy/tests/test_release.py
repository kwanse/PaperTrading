import io
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import call, patch

from deploy.ec2 import release


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.server = self.root / "server"
        self.web = self.root / "web"
        for root in (self.server, self.web):
            (root / "releases").mkdir(parents=True)
        self.version = "a" * 40 + "-123-1"
        self.digest = "a" * 64
        self.replace("WEB", self.web)
        self.replace("SERVER", self.server)
        self.run_command = self.replace("run")
        self.health = self.replace("check_health")

    def replace(self, name, *args):
        mock = patch.object(release, name, *args)
        self.addCleanup(mock.stop)
        return mock.start()

    def archive(self, name, kind=tarfile.REGTYPE):
        archive = self.root / "web.tar"
        with tarfile.open(archive, "w") as files:
            member = tarfile.TarInfo(name)
            member.type = kind
            member.linkname = "/etc/passwd"
            member.size = 3
            files.addfile(member, io.BytesIO(b"web"))
        return archive

    def test_unsafe_archive_rejected(self):
        for name in ["/absolute", "../escape", "nested/../../file", ".env"]:
            with self.subTest(name=name), self.assertRaises(ValueError):
                release.unpack_web(self.archive(name), self.web)
        for kind in [tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.CHRTYPE]:
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                release.unpack_web(self.archive("index.html", kind), self.web)

    def test_invalid_selection_rejected_before_any_commands(self):
        for version, server in [("../escape", self.digest), (self.version, "skip"), (self.version, "bad")]:
            with self.assertRaises(ValueError):
                release.deploy("bucket", version, server, "skip")
        self.run_command.assert_not_called()

    def test_bad_checksum_stops_before_activation(self):
        payload = self.root / "app.jar"
        payload.write_bytes(b"corrupt")
        with patch("subprocess.check_output", return_value=b"7"), self.assertRaises(ValueError):
            release.download("bucket", "key", payload, self.digest)
        self.assertFalse((self.server / "current").exists())

    def test_frontend_only_never_restarts_api(self):
        archive = self.archive("./index.html")
        self.replace("download").side_effect = lambda bucket, key, path, digest: archive.rename(path)
        release.deploy("bucket", self.version, "skip", self.digest)
        self.assertEqual(b"web", (self.web / "current/index.html").read_bytes())
        self.run_command.assert_not_called()

    def test_failed_initial_start_stops_restart_loop(self):
        self.health.side_effect = RuntimeError
        with self.assertRaises(RuntimeError):
            release.switch({self.server: self.root})
        self.assertFalse((self.server / "current").is_symlink())
        self.assertEqual(call("systemctl", "stop", "papertrading"), self.run_command.call_args)

    def test_unhealthy_api_rolls_back(self):
        release.activate(self.server, self.root)
        self.health.side_effect = [RuntimeError(), None]
        with self.assertRaises(RuntimeError):
            release.switch({self.server: self.server / "releases"})
        self.assertEqual(self.root, (self.server / "current").resolve())
        self.assertEqual(2, self.health.call_count)

    def test_broken_web_rolls_back_both(self):
        for root in (self.server, self.web):
            release.activate(root, self.root)
        with self.assertRaises(FileNotFoundError):
            release.switch({self.server: self.server / "releases", self.web: self.web / "releases"})
        for root in (self.server, self.web):
            self.assertEqual(self.root, (root / "current").resolve())

    def test_keep_current_and_two_inactive(self):
        for index in range(5):
            path = self.server / "releases" / ("a" * 40 + f"-{index}-1")
            path.mkdir()
            if index == 0:
                release.activate(self.server, path)
        release.prune(self.server)
        self.assertEqual(3, len(list((self.server / "releases").iterdir())))
        self.assertTrue((self.server / "current").exists())
