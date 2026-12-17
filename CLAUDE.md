# imgn script

A statically typed game scripting language for Java hosts: scripts compile to JVM bytecode with the Class-File API
and run against a persistent, serializable VM.

## When asked for the next milestone

1. Read `docs/PROJECT_BRIEF.md` in full. It is the authority on requirements and on the process.
2. Follow its section "How a run works": read `docs/MILESTONES.md`, the indexes `docs/design/README.md` and
   `docs/language/README.md`, then only the chapters the work touches, and the folder of the most recent milestone
   under `docs/milestones/`; then resume or start the milestone the tracker points to.
3. Cut the plan into few, large steps: one step is a whole feature, from the parser to the emitter with its tests
   and its diagnostics, not one compiler layer of a feature. Each agent costs a fixed time to read its way in, so
   aim for at most 15 steps in a milestone, even a large one.
4. Delegate the implementation phase to implementation agents (model `opus`), one step of `plan.md` at a time. The
   same goes for the code changes that address review findings. The main session orchestrates and checks; it does
   not write production code or tests itself.
   - **Brief each agent** with the worktree path and branch, the step's text, every plan amendment that touches it,
     and the documents to read: the brief, `design.md`, `plan.md`, the two indexes, the design and language chapters
     the step touches, and `script/src/test/scripts/README.md`. Point it to the code it builds on. Remind it of the
     Java conventions, tests first for a bug, and that a deviation from the plan is recorded as an amendment in
     `plan.md`, never made silently.
   - **While it works,** the agent uses the narrowest build that answers its question: `./mvnw -o -q -Pfast compile`
     to check that main code compiles, `./mvnw -o -q -pl script test -Dtest=<classes>` for the tests it touches.
     The full build runs once, before the commit.
   - **The agent's own definition of done:** `./mvnw -B clean verify` and `./mvnw -B -Pfast compile javadoc:javadoc`
     pass, every new behaviour has a Java test or a script test, and one commit on the worktree branch, with a message
     following the git rules.
   - **Before the next step,** read the agent's diff and check the step against the plan. Send fixes back to the
     same agent with `SendMessage`, rather than fixing them in the main session.
   - **Rerun `./mvnw -B clean verify` in the main session** after every third step, before each review round and
     before the squash, not after every step: the agent's own full build covers the steps in between.
   - **Run agents one at a time:** each step builds on the last, and they share one worktree.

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
