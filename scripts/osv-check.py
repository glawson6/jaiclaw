#!/usr/bin/env python3
"""OSV.dev dependency gate for the JaiClaw reactor.

Reads the output of `./mvnw -B dependency:list` (every module), queries OSV.dev for each
third-party Maven coordinate and fails when a coordinate has a known vulnerability that is not
listed in .security/osv-ignore.json.

Why this exists: the OWASP dependency-check job needs a current NVD database, and a missing or
stale NVD feed fails silently. OSV needs no key and is current to the day; it found the JJWT
advisory (CVE-2026-142242) that a five-month-old NVD cache could not see.

Usage:
    ./mvnw -B dependency:list -fae > deplist.log
    python3 scripts/osv-check.py deplist.log [--ignore .security/osv-ignore.json]

Exit codes: 0 clean; 1 findings, an ignore entry needing attention, or a scan that saw too few
coordinates; 2 usage or OSV unreachable.

Ignore entries (.security/osv-ignore.json) need "coordinate" (groupId:artifactId), "id"
(OSV/GHSA id), "reason" and "review_by" (YYYY-MM-DD). An entry stops counting as accepted risk
when its review date has passed, or when OSV reports a fixed version for that advisory — that is
the cue to upgrade and delete the entry.
"""
import argparse
import datetime
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

OSV_BATCH = "https://api.osv.dev/v1/querybatch"
OSV_VULN = "https://api.osv.dev/v1/vulns/"
BATCH_SIZE = 100
MIN_COORDINATES = 400  # 2026-12-28 baseline: 648 third-party coordinates across 174 modules
ANSI = re.compile(r"\x1b\[[0-9;]*m")
# groupId:artifactId:type[:classifier]:version:scope after "[INFO]"
DEP_LINE = re.compile(
    r"^\[INFO\]\s+([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+):(?:jar|pom|war|zip|aar)(?::[A-Za-z0-9_.-]+)?"
    r":([0-9][A-Za-z0-9_.+-]*):(compile|runtime|provided|test|system|import)\b"
)


def parse_coordinates(path):
    coords = set()
    with open(path, encoding="utf-8", errors="replace") as handle:
        for raw in handle:
            match = DEP_LINE.match(ANSI.sub("", raw).rstrip())
            if not match:
                continue
            group, artifact, version, _scope = match.groups()
            if group == "io.jaiclaw" or group.startswith("io.jaiclaw."):
                continue
            coords.add((group, artifact, version))
    return sorted(coords)


def post_json(url, body, attempts=5):
    data = json.dumps(body).encode()
    for attempt in range(attempts):
        try:
            request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"})
            with urllib.request.urlopen(request, timeout=180) as response:
                return json.load(response)
        except (urllib.error.URLError, TimeoutError, ValueError) as exc:
            print(f"  OSV request failed (attempt {attempt + 1}/{attempts}): {exc}", file=sys.stderr)
            time.sleep(5 * (attempt + 1))
    sys.exit("ERROR: OSV.dev unreachable — no result, do NOT read this run as clean.")


def get_json(url, attempts=5):
    for attempt in range(attempts):
        try:
            with urllib.request.urlopen(url, timeout=180) as response:
                return json.load(response)
        except (urllib.error.URLError, TimeoutError, ValueError) as exc:
            print(f"  OSV request failed (attempt {attempt + 1}/{attempts}): {exc}", file=sys.stderr)
            time.sleep(5 * (attempt + 1))
    sys.exit("ERROR: OSV.dev unreachable — no result, do NOT read this run as clean.")


def fixed_versions(vuln, group, artifact):
    name = f"{group}:{artifact}"
    fixes = []
    for affected in vuln.get("affected", []):
        if affected.get("package", {}).get("name") != name:
            continue
        for rng in affected.get("ranges", []):
            fixes += [event["fixed"] for event in rng.get("events", []) if "fixed" in event]
    return fixes


def severity(vuln):
    return (vuln.get("database_specific") or {}).get("severity") or "UNKNOWN"


def load_ignores(path):
    if not path or not os.path.exists(path):
        return []
    with open(path, encoding="utf-8") as handle:
        entries = json.load(handle)
    for entry in entries:
        missing = [key for key in ("coordinate", "id", "reason", "review_by") if not entry.get(key)]
        if missing:
            sys.exit(f"ERROR: {path}: entry {entry} is missing {missing}")
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("deplist", help="output of ./mvnw -B dependency:list")
    parser.add_argument("--ignore", default=".security/osv-ignore.json")
    parser.add_argument("--min-coordinates", type=int, default=MIN_COORDINATES)
    args = parser.parse_args()

    coords = parse_coordinates(args.deplist)
    print(f"{len(coords)} third-party Maven coordinates")
    if len(coords) < args.min_coordinates:
        print(f"FAIL: expected at least {args.min_coordinates} coordinates. dependency:list most "
              "likely failed part-way — treat this run as PRODUCING NO DATA, not as clean.")
        return 1

    hits = {}
    for start in range(0, len(coords), BATCH_SIZE):
        chunk = coords[start:start + BATCH_SIZE]
        queries = [{"package": {"purl": f"pkg:maven/{g}/{a}@{v}"}} for g, a, v in chunk]
        results = post_json(OSV_BATCH, {"queries": queries}).get("results", [])
        if len(results) != len(chunk):
            sys.exit("ERROR: OSV returned a malformed batch response.")
        for coord, result in zip(chunk, results):
            ids = [vuln["id"] for vuln in result.get("vulns", [])]
            if ids:
                hits[coord] = ids

    ignores = load_ignores(args.ignore)
    today = datetime.date.today()
    failures, accepted, attention = [], [], []
    used = set()
    for (group, artifact, version), ids in sorted(hits.items()):
        for vuln_id in ids:
            vuln = get_json(OSV_VULN + vuln_id)
            label = f"{group}:{artifact}:{version} {vuln_id} ({severity(vuln)}) {vuln.get('summary', '')}".strip()
            fixes = fixed_versions(vuln, group, artifact)
            entry = next((e for e in ignores
                          if e["coordinate"] == f"{group}:{artifact}"
                          and (e["id"] == vuln_id or e["id"] in vuln.get("aliases", []))), None)
            if entry is None:
                failures.append(f"{label} — fixed in: {', '.join(fixes) or 'no release yet'}")
                continue
            used.add(id(entry))
            if fixes:
                attention.append(f"{label} — ignored, but a fix now exists ({', '.join(fixes)}): "
                                 "upgrade and delete the ignore entry")
            elif datetime.date.fromisoformat(entry["review_by"]) < today:
                attention.append(f"{label} — ignore entry expired {entry['review_by']}: re-review it")
            else:
                accepted.append(f"{label} — accepted until {entry['review_by']}: {entry['reason']}")

    stale = [f"{e['coordinate']} {e['id']}" for e in ignores if id(e) not in used]

    lines = [f"## OSV dependency gate", "", f"{len(coords)} coordinates checked, "
             f"{len(hits)} with advisories.", ""]
    for title, items in (("Unaccepted findings", failures), ("Ignore entries needing attention", attention),
                         ("Accepted (ignored with reason)", accepted),
                         ("Ignore entries that matched nothing (delete them)", stale)):
        if items:
            lines += [f"### {title}", ""] + [f"- {item}" for item in items] + [""]
    report = "\n".join(lines)
    print(report)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as handle:
            handle.write(report + "\n")

    return 1 if failures or attention else 0


if __name__ == "__main__":
    sys.exit(main())
