# Maven Central publishing limits: build changes

Date: 2026-12-01
Scope: `io.jaiclaw` namespace, release workflow and POMs
Status: **applied 2026-12-30, with one correction** — see §0

## 0. What was applied (2026-12-30)

The design below (keep unwanted modules out of the release reactor behind
`-Dcentral.publish=true`) is applied, with a different module split:

- **`tools/` stays published.** `jaiclaw-maven-plugin` has compile dependencies on
  `jaiclaw-prompt-analyzer` and `jaiclaw-project-scaffolder`, so dropping `tools/`
  from Central (§4.1–4.2 as first written) would have broken the plugin for every
  consumer. All five tools and their `jaiclaw-tools-cli` parent are libraries.
- **`jaiclaw-pipeline-studio` stays published** — it is a static-resource library that
  the docs tell adopters to depend on.
- **Excluded from Central:** the 44 `jaiclaw-examples` modules and the three runnable
  apps `jaiclaw-gateway-app`, `jaiclaw-shell`, `jaiclaw-cron-manager-app`. The BOM no
  longer lists `jaiclaw-gateway-app` or `jaiclaw-shell`.
- **Nexus matches Central.** `maven.deploy.skip` was removed from the `tools/` and
  `apps/` aggregators and from `jaiclaw-shell-commands` (it hid seven libraries from
  Nexus, including the two the plugin needs); it stays on the examples parent and on
  each runnable app. Both repositories now receive the same 131 modules.

**Checksums (2026-12-31):** `central-publishing-maven-plugin` defaults to
`<checksums>all</checksums>` (MD5, SHA-1, SHA-256, SHA-512). Central requires only `.md5`
and `.sha1` — "`.sha256` and `.sha512` are supported but not mandatory" — so both POMs now set
`<checksums>required</checksums>`: 4 files per artifact instead of 6. Sources and javadoc
jars cannot be dropped: Central requires both for every jar, and a placeholder jar still
counts as a file.

| 2.0.0 bundle (407 artifacts) | Files |
|---|---:|
| `checksums=all` (as uploaded 2026-12-30) | 2,442 |
| `checksums=required` | 1,628 |
| free monthly threshold | 1,167 |

Release reactor: **131 modules**, ending with `jaiclaw-maven-plugin`. Central footprint
1,628 files with required-only checksums — still over the free 1,167, so §6 step 2 (ask
Sonatype) remains necessary.

## 1. The problem

Sonatype's Usage Center export for the namespace (one release, 1.4.0 on 2026-11-30):

| Metric        | io.jaiclaw | Free threshold (per calendar month) | Status |
|---------------|-----------:|------------------------------------:|--------|
| Release Size  | 34.31 MB   | 78 MB                               | OK     |
| File Count    | 3,450      | 1,167                               | 3x over |
| Release Count | 1          | 7                                   | OK     |

Only **file count** is the problem. Central counts every stored file: the artifact,
its `.asc` signature and the four checksums (`.md5`, `.sha1`, `.sha256`, `.sha512`).
So every jar module costs **24 files** (jar, sources, javadoc, pom, each x6) and every
pom-only module costs **6 files**. The metric is evaluated per calendar month, so a
single monthly release is enough to exceed it; cadence changes do not help.

Limits are evaluated **per organization**, and an organization may own several
namespaces. Changing the group id does not create a new quota.

## 2. Root cause in this repo

`tools/pom.xml`, `apps/pom.xml` and `jaiclaw-examples/pom.xml` set:

```xml
<properties>
    <maven.deploy.skip>true</maven.deploy.skip>
</properties>
```

That property belongs to `maven-deploy-plugin`. The `release` profile uses
`central-publishing-maven-plugin` (with `<extensions>true</extensions>`), which
replaces the deploy goal and never reads it. The comment in
`maven-central-deploy/release.sh` says these modules carry `<skipPublishing>true</skipPublishing>`;
they do not. The result on Central for 1.4.0:

| Group published by mistake                                     | Components | Files |
|----------------------------------------------------------------|-----------:|------:|
| `jaiclaw-examples` (43 fat-jar example apps + parent)          | 44         | 1,038 |
| `jaiclaw-shell`, `jaiclaw-gateway-app`, `jaiclaw-cron-manager-app` | 3      | 72    |
| `tools` (5 CLI tools + `jaiclaw-tools-cli` parent)             | 6          | 126   |
| **Total removable with no API impact**                         | **53**     | **1,236** |

After the change a release is **120 components / about 2,214 files** (down 36%).
Note `apps/jaiclaw-pipeline-studio` is new since 1.4.0 and would add 24 more
files if it is not excluded too; the change below excludes it.

## 3. Why not just switch to `skipPublishing`

The last module in the reactor is `jaiclaw-example-multi-provider-toggle`.
`central-publishing-maven-plugin` builds the bundle and uploads it from the last
module. Skipping the last module is the known "deploys nothing" trap of
`deployAtEnd` (MDEPLOY-200) and of nexus-staging. Keeping the unwanted modules
**out of the release reactor** is deterministic and does not depend on module order.

Design: a property `central.publish` that the release commands set. A profile
activated when the property is **absent** adds the non-published modules, so every
developer build, CI build and Nexus deploy still builds everything.

## 4. Changes

### 4.1 Root `pom.xml`: modules

Before:

```xml
<modules>
    <module>jaiclaw-bom</module>
    <module>core</module>
    <module>channels</module>
    <module>extensions</module>
    <module>tools</module>
    <module>jaiclaw-spring-boot-starter</module>
    <module>jaiclaw-starters</module>
    <module>apps</module>
    <module>jaiclaw-examples</module>
    <module>jaiclaw-maven-plugin</module>
</modules>
```

After:

```xml
<modules>
    <module>jaiclaw-bom</module>
    <module>core</module>
    <module>channels</module>
    <module>extensions</module>
    <module>jaiclaw-spring-boot-starter</module>
    <module>jaiclaw-starters</module>
    <module>apps</module>
    <module>jaiclaw-maven-plugin</module>
</modules>
```

### 4.2 Root `pom.xml`: new profile

Add inside the existing `<profiles>` block (next to `security`, `release`, `k8s`):

```xml
<!-- Modules that are built locally and in CI but never published to Maven
     Central. The release commands pass -Dcentral.publish=true, which turns
     this profile off and drops them from the reactor. Keeping them out of
     the reactor (rather than skipPublishing) avoids the central-publishing
     plugin's "last module skipped = nothing uploaded" behaviour and keeps
     the file count under Central's monthly limit. -->
<profile>
    <id>non-central-modules</id>
    <activation>
        <property>
            <name>!central.publish</name>
        </property>
    </activation>
    <modules>
        <module>tools</module>
        <module>jaiclaw-examples</module>
    </modules>
</profile>
```

### 4.3 `apps/pom.xml`

`jaiclaw-apps` (the parent pom), `jaiclaw-shell-commands`, `jaiclaw-cli` and
`jaiclaw-cli-github` stay published: the CLI depends on `jaiclaw-shell-commands`
and its POM references `jaiclaw-apps` as parent.

Before:

```xml
<modules>
    <module>jaiclaw-shell-commands</module>
    <module>jaiclaw-gateway-app</module>
    <module>jaiclaw-shell</module>
    <module>jaiclaw-cli</module>
    <module>jaiclaw-cli-github</module>
    <module>jaiclaw-cron-manager-app</module>
    <module>jaiclaw-pipeline-studio</module>
</modules>
```

After:

```xml
<modules>
    <module>jaiclaw-shell-commands</module>
    <module>jaiclaw-cli</module>
    <module>jaiclaw-cli-github</module>
</modules>

<profiles>
    <!-- Runnable apps: built everywhere, never published to Central.
         See root pom profile non-central-modules. -->
    <profile>
        <id>non-central-modules</id>
        <activation>
            <property>
                <name>!central.publish</name>
            </property>
        </activation>
        <modules>
            <module>jaiclaw-gateway-app</module>
            <module>jaiclaw-shell</module>
            <module>jaiclaw-cron-manager-app</module>
            <module>jaiclaw-pipeline-studio</module>
        </modules>
    </profile>
</profiles>
```

Leave the existing `maven.deploy.skip` properties in `tools/`, `apps/` and
`jaiclaw-examples/` alone. They still do their job for the plain `./mvnw deploy`
path to TapTech Nexus (no `-Prelease`), where `maven-deploy-plugin` is the one
running.

### 4.4 `jaiclaw-bom/pom.xml`

Remove the two entries that would otherwise point at artifacts no longer published
for new versions (around lines 368-377):

```xml
<dependency>
    <groupId>io.jaiclaw</groupId>
    <artifactId>jaiclaw-gateway-app</artifactId>
    <version>${project.version}</version>
</dependency>
<dependency>
    <groupId>io.jaiclaw</groupId>
    <artifactId>jaiclaw-shell</artifactId>
    <version>${project.version}</version>
</dependency>
```

The `bom-version-guard` workflow only compares dependency property versions
between the BOM and the root POM, so it is unaffected by this edit.

### 4.5 `.github/workflows/publish-central.yml`

Line 101, before:

```yaml
run: ./mvnw -B -Prelease deploy -DskipTests
```

After:

```yaml
run: ./mvnw -B -Prelease deploy -DskipTests -Dcentral.publish=true
```

### 4.6 `maven-central-deploy/release.sh`

Step 3a, replace the stale comment and add the property:

```bash
# Step 3a: Build, sign, deploy to Maven Central
# -Dcentral.publish=true turns off the non-central-modules profile so tools/,
# jaiclaw-examples/ and the runnable apps never enter the release reactor.
# See docs/dev/CENTRAL-PUBLISHING-LIMITS-2026-12-01.md.
echo ">>> Building, signing, and deploying to Maven Central..."
./mvnw clean deploy \
    -Prelease \
    -Dcentral.publish=true \
    -s "$SETTINGS" \
    -DskipTests \
    -Dgpg.passphrase="${GPG_PASSPHRASE:-}" \
    -Dcentral.publishing.autoPublish=true
```

Step 3b (Nexus deploy) and step 3c (`-pl :jaiclaw-cli -am -Pk8s`) are unchanged;
neither sets the property, so they keep the full reactor.

### 4.7 `maven-central-deploy/dry-run.sh`

Add `-Dcentral.publish=true` to the `./mvnw clean verify` command at line 43 so a
dry run exercises the same reactor the release uses.

## 5. Verification

1. Reactor membership in publish mode (expect 120 lines, no `example`, no
   `jaiclaw-shell` on its own, no `jaiclaw-gateway-app`, no `jaiclaw-perplexity`):

   ```bash
   ./mvnw -o -q -Dcentral.publish=true exec:exec -Dexec.executable=echo -Dexec.args='${project.artifactId}' | sort > /tmp/publish-reactor.txt
   wc -l /tmp/publish-reactor.txt
   grep -E 'example|gateway-app|cron-manager|pipeline-studio|perplexity|scaffolder|skill-creator|prompt-analyzer|rest-cli' /tmp/publish-reactor.txt || echo "none excluded modules present: OK"
   ```

2. Reactor membership in normal mode (expect 173 lines, everything present):

   ```bash
   ./mvnw -o -q exec:exec -Dexec.executable=echo -Dexec.args='${project.artifactId}' | wc -l
   ```

3. Full release dry run with signing, no upload:

   ```bash
   ./maven-central-deploy/dry-run.sh
   ```

4. After the next real release, download the Usage Center CSV again. Expected:
   about 2,214 files, about 26 MB, 1 release.

## 6. What this does and does not solve

The change removes every file that can be removed without touching a published
library. It does **not** get the namespace under 1,167 files: 83 jar modules and 37
pom modules still cost about 2,214 files, and Central requires sources and javadoc
for every jar, so there is nothing further to trim per module.

Next steps, in order:

1. Apply the change above and release once so the Usage Center shows the reduced
   footprint.
2. Email `central-support@sonatype.com` requesting a higher limit for `io.jaiclaw`
   as a community open source project. Include: namespace, organization, project
   description, publishing pattern (one release per month, about 2,200 files,
   about 26 MB, 120 components), that the usage is sustained, and the reason
   (multi-module framework with one artifact per extension and starter).
3. If refused, consolidate the 54 `extensions` modules into fewer artifacts. That
   is an API change for consumers and is out of scope here.
4. Separately, assess the commercial-nature clause of the 2026-09-08 publisher
   tiers policy: Publisher Pro is required regardless of volume if a published
   artifact supports a commercial product or service of the organization.

Check the Usage Center banner for whether a 30-day grace period already started
after the 1.4.0 release.

## References

- https://central.sonatype.org/publish/maven-central-publishing-limits/
- https://central.sonatype.org/publish/reducing-publishing-usage/
- https://central.sonatype.org/publish/publish-portal-usage-center/
- https://central.sonatype.org/news/20260908_publisher_tiers_commercial_use/
- https://central.sonatype.com/publishing/usage
- https://issues.apache.org/jira/browse/MDEPLOY-200
