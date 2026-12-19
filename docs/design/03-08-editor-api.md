### 3.8 Editor API *(M9, M10; stable tree and compiled sources after M10)*

Editors read a module's source through `Engine.analyze(Source, VmDefinitions)`, which compiles it as `compile` does
and returns a `SourceAnalysis` instead of a `CompiledModule`: its tokens, its syntax tree, its diagnostics, the symbol
of each name and the completions at a position. Syntax highlighting, error squiggles, hover, go-to-definition and
completion are built on it; a language server would wrap it. Nothing is installed, no class is defined or run, and a
source with errors throws nothing: its diagnostics are part of the analysis. Like `compile`, it runs on any thread
against a snapshot of a VM's definitions.

```java
SourceAnalysis analysis = engine.analyze(Source.of("combat.script", text), vm.definitions());
analysis.tokens();              // SourceToken(kind, location), comments included, in source order
analysis.syntaxTree();          // SyntaxNode: kind, role, location, children, text, value, flags; the root spans all
analysis.diagnostics();         // those compile reports, in source order
analysis.symbolAt(12, 9);       // Optional<SymbolInfo>: name, kind, type, reference, definition, module
analysis.completionsAt(12, 9);  // List<SymbolInfo>: what completes the name being written there
```

The public types are the API's own, small and immutable: `SourceToken`, `SyntaxNode`, `SymbolInfo` and
`SourceAnalysis`. No internal record, token or symbol crosses the API. An analysis is computed whole when it is
created, so it may be shared between threads.

**Positions.** Lines and columns are 1-based, columns in UTF-16 code units, as in `SourceLocation`. A name covers a
position from its first character up to, but not including, the one after it; a position the source does not have
gives an empty result, a line or column below 1 an `IllegalArgumentException`.

#### Tokens

The lexer keeps the span of each comment when asked (`Lexer.tokenizeKeepingComments`, which every module compilation
calls through `ParsedModule.parse`; a snippet's lexer keeps nothing). `SourceTokens` merges the comments into the tokens
by position and maps each `TokenKind` to a `SourceToken.Kind`: the keywords (`coroutine`, `start` and `wait` among them;
`next`, `until`, `ticks` and `tick` are identifiers), `true`, `false`, `null` and `_` are `KEYWORD`; literals are
`NUMBER` or `STRING`, the string parts of an interpolation (`"hi ${`, `}!"`) being strings and its expressions ordinary
tokens; brackets, `,`, `;`, `:`, `.`, `->`, `=>` and `?` are `PUNCTUATION`; every other symbol, ranges included, is an
`OPERATOR`; a token the lexer rejected is `BAD`. Tokens never overlap, and only whitespace lies between them. The end of
the file, which is empty, is left out.

#### Syntax tree

The tree is stable API, for editors and for hosts that check their content in scripts: the kinds, roles and attributes
that `SyntaxNode` documents keep their meaning, and a later version only adds kinds, roles and flags for new syntax.
It is one node class, not a public hierarchy of node types: a `SyntaxNode` has a `kind()`, the enum `SyntaxNode.Kind`,
one constant per construct; its `location()`; its `children()` in source order, each with its `role()` in it, the enum
`SyntaxNode.Role`, so that `child(Role)` and `children(Role)` give a construct's parts by name, never by position;
`text()`, the name a name node writes or the operator of an operation; `value()`, a literal's value, a `String` with
its escapes decoded by the lexer, an `Integer`, a `Long`, a `Float` or a `Boolean`; and `flags()`, the enum
`SyntaxNode.Flag`: `export`, `export global`, `var`, `coroutine`, a shorthand field, `..`, `?`, `..=`, a negated
constant, `ticks`. Names are nodes of kind `NAME`, so that a declaration's name has its text and its location; a
module's name or a path is one `NAME` whose text joins its segments with `.`. The documentation of each kind lists the
roles of its children and its attributes.

`SyntaxTrees` builds the nodes from the parser's records (3.2) with one exhaustive `switch` per sealed hierarchy
(`TopLevelItem`, `Statement`, `Expression`, `Pattern`, `TypeSyntax`, `IfCondition`), so that a new record does not
compile until it is given a node, and the kinds never derive from class names. A record that only wraps another as a
statement or an expression is the node of what it wraps (`IfStatement` and `IfExpression` are both `IF`,
`BlockStatement` and `BlockExpression` both `BLOCK`), and a boolean condition of an `if` arm is its expression. A
node's span is its record's, or else what its children span (`IF_ARM`, `MAP_ENTRY`, `PARAMETER`); for the few names
the records keep no span of, the parser keeps one where needed (the path of a struct or variant pattern, the
pieces of an interpolated string, each spanning its token), or the walk computes it (a type pattern's binding and a
loop variable's name, the last token of their record's span). A shorthand field initialiser, `Point { x }`, has its
`NAME` and the flag `SHORTHAND`, and no `VALUE`. Children are sorted by where they start, since a record's components
are not always in source order. The root, `MODULE`, spans the whole source.

A source with syntax errors has a tree too: recovery (3.2) keeps what it parsed, and what it could not is an
`ERROR_EXPRESSION` or missing. `SyntaxTreesTest` checks that every kind is in the tree of a source writing every
construct, and that the innermost node around each of its names and literals has a text or a value, which a record
component the walk forgot would not.

#### Compiled sources

`CompiledModule.analysis()` gives a compiled source's `SourceAnalysis`, so that a host that reads the trees of the
sources it compiles parses each once. Compiling keeps the source parsed (`ParsedModule`: its tokens, comments and
tree; the lexer keeps comment spans on every module compilation, which costs a list) and the definitions it was
compiled against, in a `ModuleCompilation` that `CompiledModule` holds, never the installed module, so a VM retains
none of it. The analysis is built when first asked (`LazyAnalysis`, once per module): the tree is checked again
with a `SymbolRecorder`, its diagnostics discarded, since the binders are what records symbols and compiling records
none; nothing is lowered or emitted, and the diagnostics are the compilation's. Recording symbols on every compile
instead cost about a fifth of compile time for hosts that never ask; checking again and building the public form
costs a host that asks about two thirds of a compile, less than analysing the source too, which parses, checks,
lowers and emits it again. For the symbols to be those `analyze` records, the definitions must not change:
`Engine.compile` gets a snapshot, `Vm.load` now compiles against one (copy-on-write, 5.11), and each source of a
batch has its own `BatchScope`, which no longer changes as the batch goes on. A batch parses each source once, for
its imports and to compile it. `CompilationException.analyses()` gives those of the sources a failed compilation
compiled, from the same `LazyAnalysis`; a source of a batch not compiled, after an import cycle or an import of a
source with errors, has none.

#### Symbols

`Compiler.analyze` runs the ordinary path (lexer, parser, `Checker`, and lowering and emission when there are no
errors) with a `SymbolRecorder` in the `BindingContext` (3.3); `compile` passes `null`, which costs one test per
name. The binders report to it:

- each **name resolved**: locals and module names through the scope (a local a lambda captures as the local itself,
  not its capture), imports and exports of imported modules, types (`TypeResolver`), global definitions and namespaces
  (`GlobalPathResolver`, `BindingContext.resolveGlobal`), struct fields and methods, variants, operator definitions at
  their operator, built-in members and namespace functions, events and their `raise` and `subscribe`, declared Java
  classes and their members, pattern paths and field patterns, predeclared names;
- each **declaration**: what `BindingContext.declare` puts in a scope, with the span of its name, and the members of
  each type of the module once their methods are declared;
- each **member access's receiver**, by the start of the member's name, for completion.

A name is recorded at the span of its token; where a binder knows only a larger span (a pattern's path, a type
written through its module), the recorder finds the name's token in it. Names are kept by start offset in a sorted
map, the first record of a name winning, so `symbolAt` is one floor lookup. An unresolved name is not recorded.

`SymbolInfo.type` is the type as diagnostics write it, the module's own types unqualified and another module's
qualified (`combat.Damage`); a function's or a method's is its function type, `self` first for a method, *(M10)* a
coroutine function's `coroutine fn(i32) -> i32`; an operator is named `operator +`. Placeholders `T`, `E` and `K`
stand for what depends on use: `print` is `fn(T)`, `Some` is `Option<T>`, `Err` is `Result<T, E>`, and `sortBy` of a
`List<i32>` is `fn(fn(i32) -> K)`.

**Definitions.** A symbol of this module has its declaration's name as its definition. A symbol of another module (an
import, an export named through its module, a publication) finds it in that module's interface: each
`ModuleInterface` keeps its source's name and the location of each exported declaration's name, by export name and
by `Type.member` for fields, variants, methods and operators (5.8). A module itself is defined at the start of its
source. Engine, host and language definitions have none.

#### Completions

`completionsAt` looks at the identifier the position is in or at the end of. After a `.`, it lists the members of the
receiver the binders recorded there: a value's fields, methods and built-in members (a struct's, a collection's, a
`string`'s, a `Subscription`'s, a Java object's instance members), a sum type's variants, an imported module's exports,
a global namespace's definitions and namespaces, `events`' events and namespaces or an event's `raise` and
`subscribe`, a declared class's static members, and a predeclared type's or namespace's constants and functions.
Elsewhere, it lists the names visible there: the locals declared before it whose innermost enclosing construct (a block,
a match arm, an `if` arm, a lambda, a function, an operator, a handler, a loop) encloses it too, innermost first; the
module's declarations and imports; the global scope's top-level definitions and namespaces; and the predeclared names,
without `random` on an engine without the built-in generator (5.14), where `symbolAt` resolves no symbol for it either
and the analysis reports E0314.
A name hides the later ones of the same name. Each completion's reference is the identifier being written, which an
editor replaces, or an empty span at the position.

A source ending at the `.` has no member access to record: `x.` does not parse as one. An editor completes `x.` by
analysing the text with a placeholder name after the `.` and asking at its end. The list is not filtered by what is
already written; an editor filters it as the user types.

**Tests.** `SyntaxNodeTest`: one walk over a module writing every top-level form, its kinds and named parts, literal
values (plain, escaped and interpolated strings, numbers, booleans, names) and a shorthand initialiser.
`CompiledModuleAnalysisTest`: the analysis of `compile`, `compileAll`, `compileReload`, `Vm.load` and `loadAll`, and
those of a `CompilationException`, equal to `analyze`'s for the same source and definitions, symbols and completions at
every position included. `SourceAnalysisTest`: tokens of every kind with comments and interpolations, the tree's kinds
and nesting, diagnostics equal to `compile`'s for a source with several errors, `symbolAt` on every kind of name (local,
parameter, captured local, pattern binding, loop variable, module variable, constant, function, struct, enum, variant,
field, method, operator, import, publication, host constant, function, variable, namespace and host array, built-in
member, event, Java class and member, predeclared name, *(M10)* a coroutine function at its declaration, a `start` and a
`wait`), declarations, whitespace and unresolved names, completions of names and of members of each kind of receiver, an
analysis on another thread defining and running nothing, an analysis read by several threads, and the argument checks.
`SyntaxTreesTest`, above. `InterfaceFingerprintTest`: an importer installs where its module's declarations moved, and an
analysis finds them where they are.
