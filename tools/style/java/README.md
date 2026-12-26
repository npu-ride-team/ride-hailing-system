# Java conventions

Run from the repository root with JDK 21 or newer and Maven on `PATH`:

```sh
node tools/style/java-format.mjs --write
node tools/style/java-format.mjs --check
node --test tools/style/java/java-style.test.mjs
```

The wrapper also accepts `apply` and `check`. `JAVA_HOME` selects the JDK, `MVN_CMD` selects
the Maven executable, and Maven 3.9's `MAVEN_ARGS` can provide local settings. Machine paths,
credentials and proxy settings belong in local configuration, not in this repository.

`--write` snapshots parsed Java literal values, adds missing control-flow braces, formats
all Java sources, verifies the literal values, and runs the convention checks. `--check`
runs the read-only formatter and Checkstyle checks. The same checks are available through
`mvn -f java-style-pom.xml verify`; `spotless:apply` and `spotless:check` run the formatter
alone and do not add braces.

The formatter includes production sources, tests, quality-profile tests, the distributed
lab, and these Java tools. `JavaStyle.java` uses the JDK compiler AST and statement source
positions, preserving strings, text blocks and comments when it inserts braces. Its
literal comparison checks the decoded Java values, including text-block indentation.
The regression test executes a fixture before and after repair and tests dangling `else`,
all supported loop forms, labels, comments, strings, text blocks and repeated repair.

## Fixed tooling and scope

- Spotless Maven plugin 3.10.4 with Eclipse JDT 4.35 provides formatting.
- `config/style/java-eclipse.xml`, profile `Alibaba-Ride-Java21`, derives from the
  [official Alibaba Eclipse profile](https://github.com/alibaba/p3c/blob/master/p3c-formatter/eclipse-codestyle.xml).
  Its header records the upstream file's SHA-256. Upstream comments were removed,
  the profile was renamed, and compiler language settings were updated to Java 21.
  It uses four spaces and a 120-column wrapping target. Existing indivisible literals
  and text-block contents retain their values rather than being rewritten to meet a margin.
- Maven Checkstyle plugin 3.6.0 with Checkstyle 10.21.4 enforces braces, naming of packages,
  types, methods, fields, constants and variables, modifier order, uppercase `L` suffixes,
  array declaration style, one statement per line, source filenames, explicit imports,
  unused imports, final newlines and absence of tabs.

Checks do not claim to automate the entire Alibaba development manual. API naming,
domain terminology, class responsibilities, exception design, concurrency and SQL design
still require review. Existing API names, JSON fields, database schemas and message text
remain compatibility constraints. Wildcard imports are rejected; replace them with the
actual resolved imports instead of guessing a package's contents.
