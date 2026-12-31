#!/usr/bin/env bash
# Point the <scm> block of the root POM and the BOM at a release tag, or back at main.
#
#   scripts/set-scm-tag.sh v2.0.1    # release commit: <tag>v2.0.1</tag>, <url>.../tree/v2.0.1</url>
#   scripts/set-scm-tag.sh HEAD      # development:    <tag>HEAD</tag>,   <url>.../tree/main</url>
#
# Every module inherits the block, so each published POM names the exact source of its
# release. Called by maven-central-deploy/release.sh.
set -euo pipefail

TAG="${1:?usage: set-scm-tag.sh <vX.Y.Z|HEAD>}"
if [[ "$TAG" != "HEAD" && ! "$TAG" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "set-scm-tag: expected vX.Y.Z or HEAD, got '$TAG'" >&2
    exit 1
fi
REF="$TAG"
[[ "$TAG" == "HEAD" ]] && REF="main"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
for pom in "$ROOT/pom.xml" "$ROOT/jaiclaw-bom/pom.xml"; do
    python3 - "$pom" "$TAG" "$REF" <<'PY'
import re, sys
path, tag, ref = sys.argv[1:]
s = open(path).read()
m = re.search(r'<scm\b[^>]*>.*?</scm>', s, re.S)
if not m:
    sys.exit(f"set-scm-tag: no <scm> block in {path}")
block = m.group(0)
new = re.sub(r'<tag>[^<]*</tag>', f'<tag>{tag}</tag>', block)
new = re.sub(r'(<url>https://github\.com/glawson6/jaiclaw/tree/)[^<]*(</url>)', rf'\g<1>{ref}\g<2>', new)
if '<tag>' not in new or f'/tree/{ref}</url>' not in new:
    sys.exit(f"set-scm-tag: unexpected <scm> layout in {path}")
open(path, 'w').write(s[:m.start()] + new + s[m.end():])
PY
    echo "  $pom -> tag $TAG, url tree/$REF"
done
