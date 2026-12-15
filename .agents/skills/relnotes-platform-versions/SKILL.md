---
name: relnotes-platform-versions
description: Set the Quarkus Platform versions in the release notes index table by inspecting the Quarkus Platform BOMs in Maven Central. Usage - /relnotes-platform-versions (all releases), /relnotes-platform-versions <version>... (e.g., /relnotes-platform-versions 3.40.4) or /relnotes-platform-versions --since <period> (e.g., --since 6w or --since 3m)
argument-hint: "[<version>...] | [--since <number>d|w|m]"
---

# Release Notes Platform Versions Skill

Set the Quarkus Platform column of the table in `docs/modules/ROOT/pages/release-notes/index.adoc`
to the Quarkus Platform version in which the given Quarkus CXF release first became available.

All the work is done by the single-file Java program `UpdatePlatformVersions.java`
located in the same directory as this file.
It requires only the Java version required for building the project and network access to Maven Central.
Do not reimplement its logic by hand.

## How the Quarkus Platform version is determined

* The program reads all versions of `io.quarkus.platform:quarkus-cxf-bom` from
  https://repo1.maven.org/maven2/io/quarkus/platform/quarkus-cxf-bom/
  and looks up the version of `io.quarkiverse.cxf:quarkus-cxf` managed by each of them.
  `io.quarkiverse.cxf:quarkus-cxf` is the runtime artifact of the `quarkus-cxf-core` module.
* The Quarkus Platform cell of a Quarkus CXF release is set to the lowest final Quarkus Platform version
  managing exactly that Quarkus CXF version.
  Quarkus Platform pre-releases, such as `3.40.0.CR1` or `4.0.0.Beta2`, are ignored.
* The cell is emptied if no final `quarkus-cxf-bom` manages that Quarkus CXF version.
* Rows are left untouched if
  * They do not refer to a single release, such as the rows linking the aggregated release notes
  * Their release is older than the oldest release managed by any `quarkus-cxf-bom`
* Only the Quarkus Platform cells are changed.

## Steps

### 1. Map the arguments to program arguments

| User asks for | Program arguments |
|---|---|
| No arguments, all releases | none |
| One or more specific Quarkus CXF releases, e.g. `3.40.4 3.33.16` | `3.40.4 3.33.16` |
| Releases of recent weeks or months, e.g. `--since 6w`, "last 6 weeks", "past 3 months" | `--since 6w`, `--since 3m` |

The period passed to `--since` is a number followed by `d` (days), `w` (weeks) or `m` (months).
It is compared with the Release date column of the table, hence rows without release date are never selected by it.
Release versions and `--since` are mutually exclusive.

### 2. Run the program

Run the following command from the root directory of the Quarkus CXF source tree:

```bash
java .agents/skills/relnotes-platform-versions/UpdatePlatformVersions.java [<version>...] [--since <period>]
```

The program edits `index.adoc` in place and prints a report.
Add `--dry-run` to get the report without changing the file.

If the program exits with a non-zero code, report the error message to the user and stop.

### 3. Review the result

```bash
git diff -- docs/modules/ROOT/pages/release-notes/index.adoc
```

Make sure that the diff contains only the changes listed in the `Changed` section of the program's report.

### 4. Report to the user

Summarize the program's report:

* `Changed` - the releases whose Quarkus Platform cell was set, corrected or emptied, with the old and the new value.
  Point out the cells that were emptied, because a value maintained by a human was removed there.
* `Not available in any final Quarkus Platform release` - the releases whose cell is empty after the run.
  This is expected for releases that were superseded by a newer release before the next Quarkus Platform release
  and for releases newer than the newest Quarkus Platform release.
  Quarkus Platform is typically released on Wednesday following the Quarkus CXF release.

### 5. Commit the changes

Skip this step if the program did not change anything.

Checkout a new topic branch, unless the current branch is a topic branch already:

```bash
git checkout -b "$(date +%y%m%d)-relnotes-platform-versions"
```

Commit only the release notes index:

```bash
git add docs/modules/ROOT/pages/release-notes/index.adoc
git commit -m "Update Quarkus Platform versions in the release notes index"
```

Do not push unless the user asks for it.
