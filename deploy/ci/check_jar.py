"""Gate the packaged application, including dependencies inside the executable JAR."""
import datetime
import json
import re
import sys
from pathlib import Path

# Spring advisories apply only to XSLT views and SSE view fragments respectively.
# Re-evaluate on a framework change, use of view rendering, or the review date.
VIEW_ADVISORIES = {"CVE-2026-47884", "CVE-2026-47890"}
VIEW_API = re.compile(r"Xslt|FragmentsRendering|ModelAndView|ViewResolver|@Controller\b|\.fragment\(")


def uses_views():
    root = Path("papertrading-server/src/main")
    sources = [p for p in root.rglob("*") if p.suffix in (".kt", ".java", ".xml", ".kts")]
    return not sources or any(VIEW_API.search(path.read_text()) for path in sources)


def reviewed(issue):
    return (
        issue["PkgName"] == "org.springframework:spring-webmvc"
        and issue["InstalledVersion"] == "6.2.19"
        and issue["VulnerabilityID"] in VIEW_ADVISORIES
        and datetime.date.today() < datetime.date(2027, 3, 1)
        and not uses_views()
    )


def check(report):
    results = report["Results"]
    if not any(r.get("Type") == "jar" and r.get("Packages") for r in results):
        raise ValueError("No Java dependencies detected in the release")
    blocked = False
    for result in results:
        for issue in result.get("Vulnerabilities", []):
            advisory = reviewed(issue)
            blocked |= not advisory
            level = "warning" if advisory else "error"
            print(f"::{level}::{issue['VulnerabilityID']} {issue['PkgName']} {issue['InstalledVersion']}")
    return not blocked


if __name__ == "__main__":
    sys.exit(0 if check(json.loads(Path(sys.argv[1]).read_text())) else 1)
