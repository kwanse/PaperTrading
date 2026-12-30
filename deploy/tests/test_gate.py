import unittest
from unittest.mock import patch

from deploy.ci import check_jar


class SecurityGateTest(unittest.TestCase):
    def test_unknown_vulnerabilities_block_release(self):
        issue = {
            "VulnerabilityID": "CVE-2026-47884",
            "PkgName": "org.springframework:spring-webmvc",
            "InstalledVersion": "6.2.19",
        }
        with patch.object(check_jar, "uses_views", return_value=True):
            self.assertFalse(check_jar.reviewed(issue))
        with patch.object(check_jar, "uses_views", return_value=False):
            self.assertFalse(check_jar.reviewed(dict(issue, InstalledVersion="6.2.18")))
            self.assertFalse(check_jar.reviewed(dict(issue, VulnerabilityID="new")))

    def test_missing_scan_results_block_release(self):
        with self.assertRaises(ValueError):
            check_jar.check({"Results": []})
