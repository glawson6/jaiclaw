# skill-security — Claude Code skill pack

Source for a Claude Code plugin/skill that exposes JaiClaw's
`SkillSecurityScanner` so Claude Code can vet a skill before installing it.

It is the companion of the in-repo JaiClaw skill at
`core/jaiclaw-skills/src/main/resources/skills/skill-security-scan/`, which
drives the `skill_scan` agent tool inside a JaiClaw agent. Both front ends run
the same scanner class, so a verdict from one matches the other. The same
scanner also gates every skill the `SkillLoader` loads
(`jaiclaw.skills.security.mode`, default `block`).

## Layout

```
skill-pack/
├── .claude-plugin/marketplace.json           ← local marketplace manifest
├── plugins/skill-security/
│   ├── .claude-plugin/plugin.json
│   └── skills/skill-security-scan/
│       ├── SKILL.md                          ← Claude Code instructions
│       ├── scripts/SkillScan.java            ← JBang CLI; //SOURCES the scanner from ../src
│       └── examples/{clean,hidden-tag-chars}.md
├── build-skill-zip.sh                        ← packages a self-contained zip into dist/
├── VERSION
└── README.md
```

## Install into Claude Code

**In this repository** (`.claude/` is gitignored, so this is per-checkout):

```bash
ln -s ../../core/jaiclaw-skills/skill-pack/plugins/skill-security/skills/skill-security-scan \
      .claude/skills/skill-security-scan
```

Or register the marketplace: `/plugin marketplace add core/jaiclaw-skills/skill-pack`
then `/plugin install skill-security@jaiclaw-skill-security`.

**Anywhere else**: run `./build-skill-zip.sh` and unzip `dist/skill-security-scan-<version>.zip`
into that project's `.claude/skills/`, or upload the zip through the
claude.ai / Claude Desktop "Install Skill" flow. The zip carries the four
scanner sources next to the script, so it needs only JBang and a JDK 21.

## Runtime path

`scripts/SkillScan.java` is a JBang script (`//JAVA 21`). In-repo it uses
`//SOURCES ../../../../../../src/main/java/io/jaiclaw/skills/security/*.java`
to compile the scanner straight from the module's sources; `build-skill-zip.sh`
rewrites those lines to the bundled copies. No `//DEPS`, no Maven, no network
beyond JBang's own JDK bootstrap.

```bash
cd plugins/skill-security/skills/skill-security-scan
jbang scripts/SkillScan.java examples/clean.md              # exit 0, PASS
jbang scripts/SkillScan.java examples/hidden-tag-chars.md   # exit 2, REJECT (decoded TAG payload shown)
```

## Versioning

Bump `VERSION` before cutting a new zip. The scanner version is whatever the
checked-out JaiClaw sources are; keep the zip's version in step with the
JaiClaw release it was built from.
