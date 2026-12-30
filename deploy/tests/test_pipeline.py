"""Exercise the workflow scripts without AWS credentials or network access."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

CI = Path(__file__).resolve().parents[1] / "ci"


class PipelineTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = dict(os.environ, PATH=f"{self.root}:{os.environ['PATH']}")
        self.output = self.root / "out"

    def executable(self, name, body):
        path = self.root / name
        path.write_text("#!/bin/bash\nset -eu\n" + body)
        path.chmod(0o700)

    def execute(self, name, **env):
        return subprocess.run(
            ["bash", CI / name], env=dict(self.env, **env), cwd=self.root,
            capture_output=True, text=True, timeout=5,
        )

    def test_paths(self):
        self.executable("gh", "echo abc")
        self.executable("git", 'if [[ $1 == diff ]]; then echo "$CHANGE"; fi')
        for path, web, server in [
            ("papertrading-web/index.html", "true", "false"),
            ("papertrading-server/gradlew", "false", "true"),
            ("deploy/aws/stack.yml", "true", "true"),
        ]:
            self.output.write_text("")
            result = self.execute("changes.sh", GITHUB_EVENT_NAME="push", GITHUB_REPOSITORY="owner/repo",
                                  CHANGE=path, GITHUB_OUTPUT=str(self.output))
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(f"web={web}\nserver={server}\n", self.output.read_text())

    def publish(self, receipt):
        self.executable("aws", """
echo "$*" >> out
if [[ $1 == s3 ]]; then echo "$RECEIPT"; fi
""")
        self.executable("sleep", "exit 0")
        self.executable("sha256sum", "shasum -a 256 \"$1\"")
        (self.root / "artifacts").mkdir()
        (self.root / "artifacts/web.tar").write_bytes(b"test")
        return self.execute("publish.sh", BUCKET="bucket", INSTANCE="i-" + "1" * 17,
                            GITHUB_SHA="a" * 40, GITHUB_RUN_ID="123", GITHUB_RUN_ATTEMPT="1",
                            SERVER="false", WEB="true", RECEIPT=receipt)

    def test_publish_only_selected_component(self):
        result = self.publish("success")
        self.assertEqual(0, result.returncode, result.stderr)
        commands = self.output.read_text()
        self.assertIn("--if-none-match *", commands)
        self.assertIn("PaperTrading-Deploy", commands)
        self.assertIn("Server=skip", commands)
        self.assertNotIn("app.jar", commands)

    def test_failure_receipt_fails_the_job(self):
        self.assertNotEqual(0, self.publish("failed").returncode)
