### 5.8 Modules, global scope, attribution *(M2, M6, M7, M9, M10, after M10)*

Each module has its own namespace and its own cells. The VM's global scope ([language
11.1](../language/11-scopes-snippets-and-modules.md)) holds the definitions the host makes, on the VM or on its engine,
under dotted paths whose proper prefixes are namespaces, and *(M6)* the definitions modules publish with `export
global`; `GlobalPaths` checks a path's syntax and `DefinitionTable` the conflicts between definitions and namespaces.
Name lookup goes through local scopes, the module's top-level names, *(M6)* its imports, then the global scope, so a
module's own name hides a global silently.

**Interfaces** *(M6)*. A compiled module carries its **interface**: its exports (functions, methods and operators of
exported types, variables, constants, structs and sum types), each with an **interface fingerprint** over the transitive
closure of the types it mentions: a function's, method's or operator's parameter and result types; a variable's type and
whether it is `let` or `var`; a constant's type and value (a function part of it by its identity); and, for every struct
and sum type reached through fields, variants, `Option`, `Result`, collections and function types, of any module, its
**layout** only (a struct's fields in order with their types and defaults, a sum type's variants in order with their
form, fields and types). Adding a method to a type, or changing one an importer does not call, changes nothing an
importer depends on. The fingerprints are computed when the exporting module is compiled, each type's layout once. An
installed module's interface is part of the VM's definitions snapshot (5.11), so imports resolve at compile time against
the modules installed when the snapshot was taken, and an import cycle is E0304. `Engine.compileAll` orders a batch by
its imports, then by module name (`BatchCompiler` sorts the batch by `ModuleNames.ORDER` before a Kahn-style pass that
always takes the first source free to come next, so the order never depends on the list's), and compiles each source
against the snapshot plus the interfaces of the sources before it, so a batch's modules import each other as if
installed; `Vm.loadAll` installs them in that order. A module name stays taken until the VM is dropped.
*(M7)* A reload (5.13.10) replaces modules by new versions of their installations: `Engine.compileReload` compiles a
batch, in the same order, against the snapshot without the replaced modules' interfaces and publications, E0304 also
reporting a cycle through an installed importer of a replaced module, and `Vm.installReload` compares the recorded
fingerprints of every installed importer outside the batch with the new versions' interfaces, refusing the whole reload
with one `DefinitionsChangedException` that names each importer and definition that changed (`module 'ui' uses
'combat.Damage', whose layout changed in the reload; reload 'ui' with it`).

**Module names** *(after M10)*. A module's name is dotted (`monsters.skeleton`), each segment an identifier that is not
a keyword nor `_` (`ModuleNames.isValid`); `Source.moduleName()` derives it from the source's path unless the host gave
one ([design 2](02-public-api.md)). The compiler, the definitions snapshot, the linkage and the VM know a module by that
whole string only: there is no tree of modules, a folder is no namespace, and `monsters` and `monsters.skeleton` are
unrelated modules. An import's module path is parsed as segments and looked up joined, binding its last segment
(`ImportDeclaration.ModuleImport.boundName()`), so names in code never hold a module's dots; qualified names and types
stay `binding.member`. Every host method that names a module (`permitReplacement`, the console, calls, watches, fault
isolation, timings) takes the dotted name; a host function's or a global's path keeps its own rules (`GlobalPaths`).

**Module rules** *(after M10)*. An engine may forbid its modules module state, `global` declarations and imports
outside an import rule ([design 2](02-public-api.md), language 2). The settings are part of `CompilerSettings`, as
a `ModuleRules` record, so they reach every compilation of the engine: `Compiler.compileParsed`, which `compile`,
`compileAll`, `compileReload`, `analyze` and the VM's loads share, runs `ModuleRules.check` on the syntax tree before
the checker, and a batch compiles each source once, so a module reports its refused imports once. The check needs the
syntax alone: a top-level `VariableDeclaration` that is `var` (E0316), a `FunctionDeclaration` that is a coroutine
(E0317), any published declaration (E0318), each at its keyword, which it finds among the module's tokens after the
declaration's first, `export` and `global` skipped; and each `ImportDeclaration` against the rule of the longest prefix
that covers the module (E0319), a prefix covering the module of its name and the modules whose names continue it with
`.`. The checker still binds a refused import, so its uses report nothing more, and `ModuleImports` reports no E0301 at
a span where E0319 stands (`DiagnosticBag.reportedAt`), so a refused import has one diagnostic. The console's rebuild
of a module's scope (5.10) does not check them: the module compiled on the same engine.

**Declaration rules** *(after M10)*. An engine may limit a definition of its own, and every definition under it if it
is a namespace, to the modules under given prefixes (`Engine.Builder.restrictDeclaration`), stored in `ModuleRules`
beside the import rules, by path. `ModuleRules.scopeOf(moduleName, globals)` gives the definitions a module sees: the
scope itself without a rule, else a `RestrictedScope` over it whose `lookup` and `definitions` leave out every path
that a rule of its own path or of a namespace above it limits to prefixes none of which covers the module, and whose
`isNamespace` keeps only the namespaces of the paths left. `Compiler.compile`, `analyze` and `compileInModule`, which
every path that compiles a module or a snippet in a module's scope goes through, wrap the scope they are given (a
`BatchScope`, a `ReloadScope` or a snapshot), so the binder, the completions and the symbols of an editor see the
same names, and `BindingContext` declares an engine struct only if the scope defines its name. A hidden path is to the
module a path nothing defines, E0201 or E0229, except to a publication: `PublicationChecks` asks the scope without
the rules, so an `export global` at a hidden path is still E0306 and never reaches installation. A rule hides names,
not types: a value of a hidden class or struct that reaches the module through a function it sees or another
module's export keeps its type, whose members and layout the module uses as any other, since a type in an interface
or a signature is resolved by identity, never by name. A snippet outside any module is compiled against the whole
scope: it is the host's code. Events, which have their own namespace, are not limited; nor are `mapRecord`,
`mapEnum` and codecs, which name no definition.

**Declaration locations** *(M9)*. An interface also keeps the name of its module's source and the `SourceLocation` of
the name of each exported declaration: by export name, and by `Type.member` for the fields, variants, methods and
operator functions of its exported types (a variant's fields by `Type.Variant.field`). The editor API (3.8) finds there
where an import or a publication is defined. The locations are no part of an export nor of any fingerprint: moving a
declaration, or adding a line above it, changes nothing an importer depends on.

**Installation checks** *(M6)*. A compiled module records, for each definition of another module it uses (each method
and operator it calls counted on its own), the fingerprint it was compiled against, as it records the host
definitions it uses. Before it links anything, `install` checks that each module the unit uses is installed in this VM
and that every recorded fingerprint, the types reached included, equals the installed one; otherwise it throws
`DefinitionsChangedException` naming the first difference, in the order the unit first uses them, and installs
nothing. So a change of layout never reaches linking, where a call site of another type would throw a raw
`WrongMethodTypeException`, and never passes silently, as a reordering of two `i32` fields would. Linkage then resolves
by module name against the current installation (5.2), so a module compiled against one installation of a module
links to another with the same interface, in this VM or in another VM of the engine.

**Ownership of global paths** *(M6)*. Every global path has one owner, the engine, the host or a module, and only its
owner defines, redefines or assigns it, unless the host lets a module take over a function. A module **publishes** at
the one-segment path of the name of each `export global` declaration:

| Published        | Other modules and snippets                        | The host                                  |
|------------------|---------------------------------------------------|-------------------------------------------|
| a function       | call it, take it as the path's value              | calls it as an exported function          |
| a constant       | use its value, folded                             | —                                         |
| a variable       | read it; never assign or change it (E0240)        | reads it through `vm.variable(path)` (a)  |
| a struct or enum | name, construct and match it, as an imported type | —                                         |

(a) When its type is one a host variable can have (`i32`, `i64`, `f32`, `bool`, `string` and the declared classes,
nullable or not); its `set` throws `IllegalStateException`. Other types are refused with `IllegalArgumentException`,
whose message points to `Vm.console()` (5.18.4) and `Vm.inspect()` (5.18.1), which show a value of any type as text.

A published path that is already defined or is a namespace is E0306 at compile time. The paths are **reserved** when
the installation starts, so that a host definition of one, or one that would make it a namespace, throws
`IllegalStateException`, and a module installed in between that defined one makes `install` throw
`DefinitionsChangedException`; they become visible to later snapshots when the initialiser returns, and a failed
installation frees them. A published function's definition carries its script signature (`ScriptFunctionSignature`,
which, unlike a host function's, may hold struct, sum, collection and function types); other modules call it through
the VM's call site of the path, whose target is the owner's script call site (5.5), and read a published variable
through the owner's cell, an `ImportedVariable` linkage entry resolved by owner and name, as an import would. A
publication's fingerprint is keyed by its path, so that a function's is the same whichever module owns it, and the
owner is part of what `install` compares.

**Path values** *(M6)*. A published function taken as a value through its path is the VM's immortal value of the path
(the `GlobalFunctionValue` linkage entry), whose target is the dynamic invoker of the path's call site: it runs what
the path names at each call, a replacement included. A host function's path is not a value, even after a module
replaced it, since its call site has the host's record-taking type.

**Replacement** *(M6)*. `Vm.permitReplacement(path, module)` lets one module replace a function the host defined in
this VM or a module published; an engine definition, which every VM shares, cannot be replaced. The permission is part
of the definitions snapshot, since E0306 is decided at compile time, and `install` checks it again. The module's
function must have the same script signature and, for a host function, take and return only host types (E0306
otherwise). When the initialiser returns, the path's call site is retargeted and the module becomes the path's owner:
a module's published path to the new module's script call site; a host function's call site, whose type takes records
and whose wrapper maps exceptions, to the module function's host bridge (`f$host`, 5.16) inside the same wrapper. Code
compiled against the old definition keeps working, values taken through the path follow, and the previous owner's
code calls its own function directly by name. Once a module owns a path, the host can never define it again in this
VM. Only functions can be replaced: replacing a variable or a type would change state or layouts that other modules
compiled against, which only a reload can rebind, together with the modules that use them (5.13.10).

**Attribution.** The brief asks that the host can attribute "everything to a module: which module defined a name,
which module a runtime error came from, and how much time each module used". *(M6)* The first two are implemented:
`Vm.definingModule(path)` names the module that published or replaced a global path, empty for the host's and the
engine's definitions and for namespaces, and a compiled module's exports are its own; a trap names the module of its
innermost script frame, a lambda's frame or a handler's belonging to the module whose source contains it, and a call
through a function value of a failed installation names that module (5.6); an event handler's trap reaches the host's
listener with its module (5.12). *(M10)* A coroutine's trap names the module of its innermost frame, as any trap does, and counts
toward the allowance of the coroutine's starting module, the module whose code ran `start`: a module that starts many
coroutines of another module's function answers for their traps and spends its own share of a tick's budget. *(M9)* The time, steps and bytes each module used are measured in a VM of a timed
engine (5.18.3): the module whose code was entered last is charged, inclusive of what it calls, so the clock is read
only where a module is entered, at host entries and before event handlers, and never on a script call site or a
function-value call, which stay unwrapped (5.5).
