# imgn script

A statically and strongly typed scripting language for games written in Java. Game developers and modders write
gameplay logic in scripts; the host game compiles them at run time to JVM bytecode (with the JDK's Class-File API) and
runs them against a persistent, serializable VM.

**Status:** under construction, milestone by milestone; milestone 1, the core language, is implemented. See
[docs/MILESTONES.md](docs/MILESTONES.md) for where the project stands. Not released yet.

## Documents

- [Language reference](docs/LANGUAGE.md): the language as designed, with the milestone that implements each part.
- [Design](docs/DESIGN.md): the architecture of the compiler, the runtime and the VM.
- [Diagnostics](docs/DIAGNOSTICS.md): every compile error and warning.
- [Project brief](docs/PROJECT_BRIEF.md): the requirements and the milestone process.

## Building

Java 25 and the Maven Wrapper:

```
./mvnw verify javadoc:javadoc
```

The script test suite lives in [script/src/test/scripts](script/src/test/scripts); each test is a script whose
comments state what it must print, which errors it must report or where it must trap.

## License

[Apache License 2.0](LICENSE).
