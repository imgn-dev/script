# imgn script

A statically typed game scripting language for Java hosts: scripts compile to JVM bytecode with the Class-File API
and run against a persistent, serializable VM.

## When asked for the next milestone

1. Read `docs/PROJECT_BRIEF.md` in full. It is the authority on requirements and on the process.
2. Follow its section "How a run works": read `docs/MILESTONES.md`, `docs/DESIGN.md`, `docs/LANGUAGE.md` and the
   folder of the most recent milestone under `docs/milestones/`, then resume or start the milestone the tracker
   points to.

Never edit `docs/PROJECT_BRIEF.md` unless the user asks for a change to the requirements.

## Project notes

- Build with `./mvnw` (never `mvn`): `./mvnw verify` is the full build; `./mvnw -Pfast install` skips tests and
  static analysis for a quick local install.
- The script test suite lives in `script/src/test/scripts/`; its comment syntax is in the `README.md` there.
- No Dependabot: do not add `.github/dependabot.yml`.
