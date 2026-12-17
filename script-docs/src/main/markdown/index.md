# imgn script

imgn script is a statically typed scripting language for games written in Java. Gameplay code, quests, dialogue
conditions and mods are written in scripts; the game compiles them while it runs, to JVM bytecode, and runs them in a
VM whose state it can save and restore. A script reaches only what the host gives it: the globals and functions it
defines, the Java classes it declares, the events it raises. Every type is checked before anything runs, so a typo or
a wrong type is a compile error with a code and a line, not a failure in the middle of a quest.

## Setup

The library needs Java 25, and nothing else at run time:

```xml
<dependency>
    <groupId>be.imgn.script</groupId>
    <artifactId>script</artifactId>
    <version>${script.version}</version>
</dependency>
```

On the module path, the game's module requires `be.imgn.script`. Scripts are compiled into classes of their own,
outside the game's module, so a Java class the game declares for scripts to use is in a package the module exports:

```java
module game {
    requires be.imgn.script;

    exports game.world;
}
```

## A first script

A script is a module: its functions, its variables, and statements that run when it is loaded. Save this as
`scripts/hello.script`:

```script
fn greeting(name: string) -> string {
    return "Hello, ${name}!";
}

export fn greet(name: string) {
    print(greeting(name));
}

print(greeting("world")); // expect: Hello, world!
```

`greeting` is private to the module; `greet` is exported, so the game can call it. Throughout this guide, a comment
`// expect:` shows what its line prints, and the build checks that it does.

A mistake is found before the script runs. Assigning a string to an `i32` is error E0210, reported at its line:

```script invalid
let count: i32 = "three"; // expect error E0210: expected a value of type 'i32', found 'string'
```

## The smallest host

The host creates an [`Engine`](api:be.imgn.script.Engine), the configuration that scripts compile against, and a
[`Vm`](api:be.imgn.script.Vm) from it, which holds the scripts' state. It loads the file as a
[`Source`](api:be.imgn.script.Source), whose name gives the module its name, `hello`, then calls the exported
function:

```java
var engine = Engine.create();
var printed = new ArrayList<String>();
var vm = engine.newVm(printed::add);

var file = scripts.resolve("hello.script");
vm.load(Source.of(file.getFileName().toString(), Files.readString(file)));
vm.call("hello", "greet", "Oksana");
// printed holds "Hello, world!" and "Hello, Oksana!"
```

`print` writes to whatever the VM is given: here a list, in a game its console or its log. Loading compiles the
module, runs its top-level statements, and installs it; a module with errors throws a
[`CompilationException`](api:be.imgn.script.CompilationException) that holds every
[`Diagnostic`](api:be.imgn.script.Diagnostic), and installs nothing. A call that faults, such as a division by zero,
throws a [`ScriptTrap`](api:be.imgn.script.ScriptTrap) with the script's stack, and the VM stays usable.

An engine is immutable and thread-safe, and many VMs can share it; a VM is confined to one thread at a time.

## Contents

Writing scripts:

- [Basics](basics.md): values and types, variables and constants, functions, strings, control flow and `Option`.
- [Structs and sum types](structs-and-sum-types.md): value types, methods, operators, enums, `Option` and `Result`.
- [Pattern matching](pattern-matching.md): `match`, patterns that take values apart, exhaustiveness and `if let`.
- [Collections](collections.md): lists, arrays and maps, loops, `for var`, searching and sorting, value semantics.
- [Functions and lambdas](functions-and-lambdas.md): function types, lambdas, captures, and what allocates.
- [Modules](modules.md): imports and exports, module state, reloading, and the global scope.
- [Events](events.md): handling, raising and subscribing to the game's events.
- [Coroutines](coroutines.md): cutscenes and patrols written with `wait`, handles and cancelling.
- [Errors and limits](errors.md): compile errors and warnings, traps, and running under limits.
- [Standard library](standard-library.md): numbers, math, vectors, randomness and text.

Embedding in a game:

- [Embedding](embedding.md): the engine, a VM and its globals, loading modules, calling scripts, time and threads.
- [Java classes](java-classes.md): declaring classes, types across the boundary, exceptions, type patterns and host
  arrays.
- [Host events](host-events.md): declaring and raising events, the order of handlers, and handlers that trap.
- [Snippets](snippets.md): conditions in the game's data, what a snippet sees, caching, and replacing a function.
- [Saving](saving.md): saving and restoring a VM, Java objects in a save, migrations, and damaged saves.
- [Reloading](reloading.md): hot reload of running modules, coroutines across a reload, rollback, and disabling a
  module.
- [Limits](limits.md): a metered engine, resource limits, deciding what a mod deserves, and what limits cost.
- [Tooling](tooling.md): diagnostics, an editor, a console, watches, a profiler and a Java debugger.
- [Performance](performance.md): what calls, snippets, saves and reloads cost, and script code against Java code.
- [Questions](questions.md): why a language of its own, sandboxing, determinism, threads and shipping scripts.

The [language reference](../../../../docs/language/README.md) describes the language in full, and
[the diagnostics](../../../../docs/DIAGNOSTICS.md) list every compile error and warning. The
[API documentation](https://imgn.dev/script/api/) covers every version.
