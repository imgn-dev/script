# imgn script

A statically typed game scripting language for Java hosts: scripts compile to JVM bytecode with the Class-File API
and run against a persistent, serializable VM.

## Feature work

The milestones of `docs/PROJECT_BRIEF.md` are over: all eleven are complete, and no milestone is ever added. A
request for new features is plain feature work, not a milestone. Start it without proposing a milestone cut, without
the four phases and review rounds of the brief, and without touching `docs/MILESTONES.md`. The brief stays the record
of the original requirements; `docs/milestones/` is history.

1. Read the indexes `docs/design/README.md` and `docs/language/README.md`, then only the chapters the feature touches.
2. Decide the design yourself and build the feature whole: parser to emitter, public API, tests, diagnostics, and the
   language reference, design chapters and guide kept current. `docs/TODO.md` lists the features asked for and not
   yet built; remove an entry when it is done.
3. Delegate large features to implementation agents (model `opus`), one at a time in one worktree, each with a whole
   feature and one commit. The main session orchestrates and checks.
   - **Brief each agent** with the worktree path and branch, the feature's requirements, the design decisions already
     taken, and the documents to read: the two indexes, the design and language chapters the feature touches, and
     `script/src/test/scripts/README.md`. Remind it of the Java conventions and of tests first for a bug.
   - **While it works,** the agent uses the narrowest build that answers its question: `./mvnw -o -q -Pfast compile`
     to check that main code compiles, `./mvnw -o -q -pl script test -Dtest=<classes>` for the tests it touches.
     The full build runs once, before the commit.
   - **The agent's own definition of done:** `./mvnw -B clean verify` and `./mvnw -B -Pfast compile javadoc:javadoc`
     pass, every new behaviour has a Java test or a script test, and one commit on the worktree branch, with a message
     following the git rules.
   - **Before the next feature,** read the agent's diff. Send fixes back to the same agent with `SendMessage`, rather
     than fixing them in the main session.

Never edit `docs/PROJECT_BRIEF.md` unless the user asks for a change to the requirements.

## Project notes

- The language reference is `docs/language/` and the design is `docs/design/`: one file per chapter (long design
  chapters per section), each directory indexed by its `README.md`. Read an index first, then only the chapters
  you need. A new chapter gets its own file and an entry in the index.
- Build with `./mvnw` (never `mvn`): `./mvnw clean verify` is the full build, about one minute; the `fast`
  profile skips tests, Checkstyle and Error Prone, for a compile check or a local install in about 15 seconds.
- Test classes run concurrently (`script/src/test/resources/junit-platform.properties`); the methods of one class
  run in order on one thread. A test class must not depend on state another class changes.
- The script test suite lives in `script/src/test/scripts/`; its comment syntax is in the `README.md` there.
- No Dependabot: do not add `.github/dependabot.yml`.
- `script-docs` holds the user guide (`src/main/markdown`) and generates the site published at imgn.dev/script: the
  guide, and the language reference from `docs/language/` (with `docs/DIAGNOSTICS.md`), under `reference/`. Every
  code block of the guide is checked by its tests; a broken link in the guide or the reference fails the build. Its
  conventions are in `script-docs/README.md`.
