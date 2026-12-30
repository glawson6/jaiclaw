#!/usr/bin/env bash
# Package the skill-security skill as a single zip suitable for uploading to
# claude.ai/skills, Claude Desktop, or copying into another repo's
# .claude/skills/. Run from this directory; output lands at
# ./dist/skill-security-scan-<version>.zip.
#
# The JBang script compiles the scanner from source. In-repo it reaches the
# sources with a relative //SOURCES path; the zip is self-contained, so the
# four scanner sources are copied next to the script and the //SOURCES lines
# are rewritten to point at them.
#
# Usage:
#   ./build-skill-zip.sh              # version from ./VERSION (or 0.1.0)
#   VERSION=0.2.0 ./build-skill-zip.sh

set -euo pipefail

cd "$(dirname "$0")"

VERSION="${VERSION:-$(cat VERSION 2>/dev/null || echo 0.1.0)}"
SKILL_DIR="plugins/skill-security/skills/skill-security-scan"
SRC_DIR="../src/main/java/io/jaiclaw/skills/security"
OUT_DIR="dist"
STAGE="$OUT_DIR/skill-security-scan"
ZIP="$OUT_DIR/skill-security-scan-$VERSION.zip"

rm -rf "$OUT_DIR"
mkdir -p "$STAGE/scripts/security" "$STAGE/examples"

cp "$SKILL_DIR/SKILL.md" "$STAGE/"
cp "$SKILL_DIR/examples/"* "$STAGE/examples/"
for f in SkillScanSeverity SkillScanFinding SkillScanReport SkillSecurityScanner; do
    cp "$SRC_DIR/$f.java" "$STAGE/scripts/security/"
done
# Rewrite the relative //SOURCES lines to the bundled copies.
sed -E 's#^//SOURCES .*/src/main/java/io/jaiclaw/skills/security/#//SOURCES security/#' \
    "$SKILL_DIR/scripts/SkillScan.java" > "$STAGE/scripts/SkillScan.java"
cp "$SKILL_DIR/scripts/skill-scan" "$STAGE/scripts/"
chmod +x "$STAGE/scripts/skill-scan"

(cd "$OUT_DIR" && zip -qr "$(basename "$ZIP")" "$(basename "$STAGE")")
echo "built $ZIP"
