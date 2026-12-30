import io
import unittest
from contextlib import redirect_stdout

from deploy.ci import check_jar


class SecurityGateTest(unittest.TestCase):
    def test_scanned_jar_with_no_findings_passes(self):
        jar = {"Type": "jar", "Packages": [{"Name": "org.springframework:spring-webmvc"}]}
        self.assertTrue(check_jar.check({"Results": [jar]}))

    def test_all_findings_block_release_including_former_exceptions(self):
        package = "org.springframework:spring-webmvc"
        for cve in ("CVE-2026-47884", "CVE-2026-47890", "new"):
            with self.subTest(cve=cve):
                issue = {"VulnerabilityID": cve, "PkgName": package, "InstalledVersion": "6.2.19"}
                jar = {"Type": "jar", "Packages": [{"Name": package}], "Vulnerabilities": [issue]}
                with redirect_stdout(io.StringIO()) as output:
                    self.assertFalse(check_jar.check({"Results": [jar]}))
                self.assertIn(f"::error::{cve}", output.getvalue())

    def test_missing_scan_results_block_release(self):
        with self.assertRaises(ValueError):
            check_jar.check({"Results": []})
