"""Gate the packaged application, including dependencies inside the executable JAR."""
import json
import sys
from pathlib import Path


def check(report):
    results = report["Results"]
    if not any(r.get("Type") == "jar" and r.get("Packages") for r in results):
        raise ValueError("No Java dependencies detected in the release")
    blocked = False
    for result in results:
        for issue in result.get("Vulnerabilities", []):
            blocked = True
            print(f"::error::{issue['VulnerabilityID']} {issue['PkgName']} {issue['InstalledVersion']}")
    return not blocked


if __name__ == "__main__":
    sys.exit(0 if check(json.loads(Path(sys.argv[1]).read_text())) else 1)
