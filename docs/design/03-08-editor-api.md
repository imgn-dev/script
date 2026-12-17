### 3.8 Editor API *(M9, M10)*

Editors read a module's source through `Engine.analyze(Source, VmDefinitions)`, which compiles it as `compile` does
and returns a `SourceAnalysis` instead of a `CompiledModule`: its tokens, its syntax tree, its diagnostics, the symbol
of each name and the completions at a position. Syntax highlighting, error squiggles, hover, go-to-definition and
completion are built on it; a language server would wrap it. Nothing is installed, no class is defined or run, and a
source with errors throws nothing: its diagnostics are part of the analysis. Like `compile`, it runs on any thread
against a snapshot of a VM's definitions.

```java
SourceAnalysis analysis = engine.analyze(Source.of("combat.script", text), vm.definitions());
analysis.tokens();              // SourceToken(kind, location), comments included, in source order
analysis.syntaxTree();          // SyntaxNode(kind, location, children), the root spanning the whole source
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

The lexer keeps the span of each comment when asked (`Lexer.tokenizeKeepingComments`; `compile` does not ask, and its
lexer keeps nothing). `SourceTokens` merges the comments into the tokens by position and maps each `TokenKind` to a
`SourceToken.Kind`: the keywords (`coroutine`, `start` and `wait` among them; `next`, `until`, `ticks` and `tick` are
identifiers), `true`, `false`, `null` and `_` are `KEYWORD`; literals are `NUMBER` or `STRING`, the string parts of an interpolation
(`"hi ${`, `}!"`) being strings and its expressions ordinary tokens; brackets, `,`, `;`, `:`, `.`, `->`, `=>` and `?`
are `PUNCTUATION`; every other symbol, ranges included, is an `OPERATOR`; a token the lexer rejected is `BAD`. Tokens
never overlap, and only whitespace lies between them. The end of the file, which is empty, is left out.

#### Syntax tree

`SyntaxTrees` turns the parser's tree (3.2) into `SyntaxNode`s with one reflective walk, so that the syntax records stay
internal and a new construct appears in the tree with no new code. A node is a record of `internal.syntax` (other than
`SourceSpan`, `Token` and the two roots); its `kind` is the record's simple name (`FunctionDeclaration`,
`BinaryExpression`, `MatchArm`, `Named` for a named type); its children are its components that are such records, alone
or in a list, sorted by where they start, since a record's components are not always in source order (a type's
methods come before its operator definitions). Its span is its `span` component, or else the union of the spans it
holds and of its children's (`IfArm`, `MapEntry`). The accessors of each record class are looked up once
(`ClassValue`). The walk reflects only on the library's own records and runs no script code, so the sandbox (5.4) is
unaffected. The root, `ModuleSyntax`, spans the whole source.

A source with syntax errors has a tree too: recovery (3.2) keeps what it parsed, and what it could not is an
`ErrorExpression` or missing. `SyntaxTreesTest` finds every record class a module can hold from the sealed interfaces
and the record components under `ModuleSyntax`, and checks that each is a node of a source writing every construct.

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

**Tests.** `SourceAnalysisTest`: tokens of every kind with comments and interpolations, the tree's kinds and nesting,
diagnostics equal to `compile`'s for a source with several errors, `symbolAt` on every kind of name (local, parameter,
captured local, pattern binding, loop variable, module variable, constant, function, struct, enum, variant, field,
method, operator, import, publication, host constant, function, variable, namespace and host array, built-in member,
event, Java class and member, predeclared name, *(M10)* a coroutine function at its declaration, a `start` and a
`wait`), declarations, whitespace and unresolved names, completions of names and of members of each kind of
receiver, an analysis on another thread defining and running nothing, an analysis read by several threads, and the
argument checks. `SyntaxTreesTest`, above. `InterfaceFingerprintTest`: an importer installs
where its module's declarations moved, and an analysis finds them where they are.
