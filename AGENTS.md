# Quarkus CXF `AGENTS.md`

## Project overview

Quarkus CXF is a set of [Quarkus](https://quarkus.io/) extensions for developing SOAP web services and clients using [Apache CXF](https://cxf.apache.org/). 
It follows the Quarkus extension model (runtime + deployment split) and supports both JVM and GraalVM native compilation.

## Project mission

Quarkus CXF aims at providing a framework for creating SOAP client and SOAP server applications on Quarkus.

## Directory structure

```
├── bom/                       # Bill of Materials for dependency management
├── bom-test/                  # Test BOM
├── docs/                      # Antora documentation (AsciiDoc)
├── extensions/                # Quarkus extensions
├── integration-tests/         # Integration test modules (client, server, mTLS, WS-*, etc.)
├── perf-tests/                # Performance benchmarks (Hyperfoil)
├── test-util-parent/          # Shared test utilities
├── .github/                   # GitHub Actions workflows and actions
└── .claude/                   # Claude Code settings and skills
```

## Build the project

Fallback to `mvn` or `./mvnw` if `mvnd` is not installed.

Build all modules without tests

```bash
mvnd clean install -DskipTests -Dquarkus.build.skip
```

_Never_ build with all tests enabled like the following:

```bash
mvnd clean install
```

Always prefer running a specific test class or method covering the feature you work on.

Run specific test(s) in a specific test class(es) (JVM mode)

```bash
mvnd -f path/to/pom.xml clean test -Dtest=MyTest[#myTestMethod][,MyOtherTest[#myOtherTestMethod],...]
```

Run specific native test(s) (requires Docker or Podman)

```bash
mvnd -f path/to/pom.xml clean verify -Pnative -Dquarkus.native.container-build -Dtest=foo -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=MyIT[#myTestMethod][,MyOtherIT[#myOtherTestMethod],...]
```

## Documentation

The sources of Antora documentation site of Quarkus CXF are available in `docs/modules/ROOT` directory.

### Semantic line breaks

When writing or editing AsciiDoc (.adoc files) or MarkDown (.md files), 
you must start a new line in paragraphs, lists, and tables at the end of each sentence
so that lines do not exceed 120 characters.
When needed, split sentences themselves at natural breaks between clauses.
Lines longer than 120 characters are allowed if there are links or other complex formatting.

Semantic line breaks are not required when writing GitHub issue or pull request comments or descriptions. 

### Testable code snippets

* New block code snippets (except for shell commands) must come from unit tests or integration tests 
  that are regularly run by CI.
* The module hosting the given test must push the cited file to Antora's `docs/modules/ROOT/examples` directory
  using `maven-resources-plugin` look for example in `integration-tests/*/pom.xml` files.
* Antora AsciiDoc pages then have to include those snippets `docs/modules/ROOT/examples` as follows:

```asciidoc
.<file-name>
[source,properties]
----
include::example$<directory-named-after-the-source-test-module>/<file-name>[tag=<tag-named-after-page-embedding-it>]
----
```
* Java snippets have to contain imports of all used classes

## Analyzing code

### Source code of Maven dependencies

When source code of a Java class from a Maven dependency is needed for analyzing any kind of issue,
get it as follows:

1. Check whether `-sources.jar` for the given Maven dependency
   identified by `groupId`, `artifactId` and `version` was downloaded already:

```bash
groupIdPath="${<groupId>//./\/}"
ls -la ~/.m2/repository/$groupIdPath/<artifactId>/<version>/<artifactId>-<version>-sources.jar
```

2. If the `-sources.jar` file does not exist, download it using

```bash
mvnd dependency:get -Dartifact=<groupId>:<artifactId>:<version>:jar:sources
```

3. Print a single source file directly without extracting it:

```bash
unzip -p ~/.m2/repository/$groupIdPath/<artifactId>/<version>/<artifactId>-<version>-sources.jar "com/foo/bar/ClassName.java"
```

4. To list source files in a `-sources.jar` use:

```bash
unzip -l ~/.m2/repository/$groupIdPath/<artifactId>/<version>/<artifactId>-<version>-sources.jar
```

5. If sources for the given Maven artifact are not available, use this public-API view without sources:

```bash
javap -public -classpath <jar> com.foo.bar.ClassName
```

## Coding

* Design clear, unambiguous contracts
* Design carefully controlled concurrency guarantees
* Use simple abstractions
* Prefer composition or delegation to inheritance
* Prefer creating immutable data structures - either Java records or classes with all fields being `final`
* Prefer not introducing new sources of mutability
  * Newly added Java fields should be final unless there is a reason 
* Prefer writing methods without side effects

### Code style

* Match the surrounding project's code style and the project's formatter and import-order
  configuration of `formatter-maven-plugin` and `impsort-maven-plugin`.
  * Both plugins run as a part of the normal Maven build,
    so build the modules you changed before committing.
* Do not reformat code you did not change.
* Few comments: only where the reason for the change is not obvious from the code.

### Fixing bugs

#### Size and scope of a fix

* As narrow as the bug allows: change the faulty method or class, not the surrounding code,
  and do not refactor unrelated lines.
* Fix the root cause at the place where the faulty behaviour originates, rather than its symptoms.
  When several components share one faulty helper, fix the helper rather than each call site.
* Preserve backward compatibility.
  If the fix changes a default or a documented behaviour,
  describe the change in the body of the commit message and in the pull request description,
  so that it can be covered in the release notes.
  Sometimes an explicit opt-in to keep the old behaviour is needed.
* Do not add a new dependency to fix a bug.
  Prefer the JDK and the APIs the module already uses.

## Testing

* Avoid mocks
* Prefer plain JUnit tests, `QuarkusExtensionTest`, `@QuarkusTest`, `@QuarkusIntegrationTest` in that order.
* When fixing a vulnerability or a bug, add a regression test
  * The test should fail before the fix and pass after,
    and should run as a plain unit test without a network, a broker or a container where possible.
  * Make sure both the faulty or malicious cases the fix closes
    and the benign cases (that must keep working) are covered

## JavaDoc

Public and protected types and type members must have JavaDoc.

* Types: 
  * First sentence is a noun phrase, e.g. "A connection to a remote peer."
  * Must have `@since <version>`
* Methods and constructors
  * Must have `@since <version>`
  * Be concise
  * Document the exact behavior
  * Description can be empty if it would only contain trivial information, like "Gets x" on a getter 
    or "Constructs y" on a constructor 
  * The first sentence should be a complete sentence, e.g. "Read bytes from this channel."
  * Describe the inputs and outputs including their possible values.
    Parameters, return values, and exceptions should be single direct object phrases with no leading caps, no trailing punctuation:
    * Right: "@param name the connection's name"
    * Wrong: "@param name The connection's name."
    * Right: "@return a new connection instance"
    * Wrong: "@return Returns a new connection instance. It's super nifty."

## Commits and pull requests

The commits in the current topic branch should be squashed before sending a pull request, unless

* The change is large enough
* There are complex renamings/refactorings included that were done before the actual feature implementation or bug fix

### Commit message format

* If the change has an associated issue that should be closed on merging the change,
  the format of the commit message is

```
<issue-title>, fix #<issue-id>
```

* If the change has an associated issue that should not be closed on merging the change
  (because the change does not fully resolve the issue, or it is only loosely related to the issue, etc.),
  the format of the commit message is

```
<issue-title>, #<issue-id>
```

* If the change has no associated issue,
  the format of the commit message is

```
<commit-summary>
```

* If the topic branch is not squashed into a single commit,
  only the main feature implementation or bug fix commit uses the `<issue-title>, fix #<issue-id>` format.
  The preparatory and follow-up commits reference the issue without closing it:

```
<commit-summary>, #<issue-id>
```

### Pull request title and description

* If the change has an associated issue that should be closed on merging the pull request,
  the title consists of `<issue-title>` solely and the description starts with `fix #<issue-id>`
* If the change has an associated issue that should not be closed on merging the pull request,
  the title consists of `<issue-title>` solely and the description starts with `#<issue-id>`
* If the change has no associated issue,
  the title consists of `<commit-summary>` solely and the description has no issue reference

### Cleaning up the specifications content `docs/specs`

* If the change has an associated content in `docs/specs/i<issue-id>`,
  then before sending the pull request:
  * Relevant parts of the content under `docs/specs` should be added to the associated issue trackers
  * The files under `docs/specs`, that did not exist before the current topic branch was forked from main,
    should be removed

### Git branches

* An agent MUST NEVER push commits to a branch it did not create.
* If a contributor's PR needs changes, the agent may suggest changes via review comments,
  but must not push to their branch without explicit permission.
* An agent should prefer to use his operator's own fork to push branches instead of the main project repository.
* An agent must provide a useful name for the git branch.
  It should contain the global topic and issue number if possible.

## AI Agent Rules of Engagement

<!-- Adapted from https://raw.githubusercontent.com/apache/camel/refs/heads/main/AGENTS.md -->

These rules apply to ALL AI agents working on this codebase.

### Attribution

- All AI-generated content (GitHub PR descriptions, review comments, JIRA comments) MUST clearly
  identify itself as AI-generated and mention the human operator.
  Example: "_Claude Code on behalf of [Human Name]_"

### GitHub Issue Ownership

- An agent MUST ONLY pick up **Unassigned** GitHub issues.
- If a ticket is already assigned to a human, the agent must not reassign it or work on it.
- Before starting work, the agent must assign the ticket to its operator.

### PR Description Maintenance

When pushing new commits to a PR, **always update the PR description** (and title if needed) to
reflect the current state of the changeset. PRs evolve across commits — the description must stay
accurate and complete. Use `gh pr edit --title "..." --body "..."` after each push.

