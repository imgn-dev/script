## 3. Compiler pipeline

```
Source ─► Lexer ─► tokens ─► Parser ─► syntax tree ─► Binder/Checker ─► bound tree + pattern results
       ─► Lowering ─► lowered tree ─► size check ─► Emitter (Class-File API) ─► class bytes ─► Installer (VM)
```

Each stage is a separate package with its own unit tests, consumes the previous stage's output, and reports problems
to a shared `DiagnosticBag` instead of throwing. The checker runs the pattern analysis (3.7) after binding, whatever
errors the module has; the lowering, the size check and the emitter run only on a module or snippet without errors.
The layouts of types (`internal.layout`, 4.1) serve the lowering and the emitter.

| Stage           | Package                                  | Output                                                    |
|-----------------|------------------------------------------|-----------------------------------------------------------|
| Lexer           | `internal.syntax`                        | a list of `Token` (kind, text, span), ending with `END_OF_FILE` |
| Parser          | `internal.syntax`                        | `SyntaxTree`: sealed-interface records with source spans  |
| Binder/Checker  | `internal.semantics`                     | `BoundTree`: resolved symbols, every expression typed     |
| Pattern analysis | `internal.patterns` (M4)                | per `match` and `if let`: diagnostics and a decision tree (3.7) |
| Lowering        | `internal.lowering` (from M1)            | a simpler bound tree (see 3.4); scalar values only from M4 |
| Size check      | `internal.codegen` (`ModuleSizeCheck`)   | `E0209` before any JVM limit is reached (3.5)              |
| Emitter         | `internal.codegen`                       | class files as `byte[]`                                   |
| Installer       | `internal.runtime`                       | classes defined in a unit class loader and linked in a VM |

### 3.1 Lexer *(M0, comment spans M9)*

Hand-written, single pass over the `String`, producing tokens with a `SourceSpan` (start offset, end offset; line and
column are computed from a line-start table on demand). Invalid characters, unterminated strings and comments, and
malformed or out-of-range literals become diagnostics plus an error token, and lexing continues.

*(M9)* Comments are skipped, and their text is no token. For the editor API (3.8), `Lexer.tokenizeKeepingComments`
also returns the span of each comment, an unterminated block comment included; every module compilation calls it
(`ParsedModule.parse`), so that a compiled module's analysis has its comments; `tokenize`, which snippets call, keeps
none.

### 3.2 Parser *(M0, syntax tree exposed M9, stable after M10)*

Hand-written recursive descent with precedence climbing for binary operators. The syntax tree is a set of records
implementing sealed interfaces (`Expression`, `Statement`, `Declaration`, `Pattern` and `TypeSyntax`), each with
a `SourceSpan`. On a syntax error the parser reports one diagnostic for the statement and resynchronises after the
next `;` at the same brace depth, before the `}` that closes the enclosing block, or before a line that starts with
a statement or declaration keyword (M1), so several syntax errors are reported per run. A missing `}` is reported at
the end of the file, or where a line starts with a top-level `fn` or `export`; a broken function header skips to its
body or to the next declaration, and the function stays declared, so its calls report nothing more (M1). A missing `;`
before a token on a new line is reported and parsing resumes at that token. No syntax error is reported in a statement
that contains a token the lexer already rejected. After an unterminated string, which the lexer ends at the end of
its line, parsing resumes on the next line. The editor API exposes the tree as `SyntaxNode`s, stable API (3.8): one per
construct, of a kind, with its parts by role, spanning its record's span or, for the few records without one (`IfArm`,
`MapEntry`), what it holds; so every node keeps its exact span.

*(M4)* The grammar of data types is in [language 16](../language/16-grammar-summary.md).

- **Declarations.** `StructDeclaration` and `EnumDeclaration` implement the sealed `TypeDeclaration`, with their
  fields or variants, methods and operator definitions (`OperatorDeclaration`, its `-> type` required). A declaration
  with a syntax error in its body is kept, **broken**, with what was parsed before the error, so that its name stays
  declared and its uses report nothing more; a broken operator or function header keeps the definition, its body still
  parsed. `struct` and `enum` join `fn` and `export` among the keywords where a missing `}` ends a block when they
  start a line, and among the declaration keywords where recovery stops; `match` joins the statement keywords.
- **Types.** `TypeSyntax` is a name with type arguments and a `?` (`Named`), or `()` (`Empty`). In a type argument
  list, a token that begins with `>` (`>>`, `>>>`, `>=`, `>>=`, `>>>=`) is split in place by
  `TokenStream.splitGreater()`, its first `>` closing the list and the rest staying the current token, so
  `Option<Option<i32>>` needs no space; the lexer itself is unchanged.
- **Constructions and head expressions.** `path {` is a construction everywhere except at the outer level of a head
  expression (the condition of an `if` or `while`, the iterable of a `for`, the scrutinee of a `match`), where `{` opens
  the body; the parser tracks it with a flag of `TokenStream`, set by `parseCondition` and reset inside parentheses,
  call arguments, interpolations, blocks and `match` arms, so `if p == (Point { x: 1, y: 2 }) { ... }` is a
  construction. A construction counts as one level of nesting, like a call; after a syntax error inside it, the parser
  skips to its `}`. Each postfix operator (call, member access, construction) is a level around all that comes before
  it: `TokenStream` records the deepest nesting reached inside each operator, and `parsePostfixOperators` adds the
  operators that follow it, so the arguments of `vec3(…).x` are two levels deeper than the expression.
- **Patterns** (`PatternParser`, the sealed `Pattern`). A name followed by a name, `_` or `<` starts a type pattern
  (`Hero h`, `Option<i32> o`); `i32.` or `f32.` and a name is a numeric constant; a single name is always a
  `BindingPattern`, which the binder may read as a unit variant; `path {` always starts a struct or variant pattern,
  including in `if let`, where the `=` ends the pattern, and in a `match` arm, where `=>` ends it, so patterns have no
  head-expression restriction. After a syntax error inside a struct pattern, the parser skips past its `}` by
  matching braces, and after one in its arms a `match` skips past its own `}`, so that one mistake gives one error.

*(M5)* The lexer is unchanged: collections use the existing tokens `[`, `]`, `:` and `,`.

- **Literals.** `[` starts a primary expression, a collection literal (`parseCollectionLiteral`): `[:]`, or items
  separated by `,`, with an optional trailing comma, then `]`. An item is an element or an entry `key: value`; a
  literal whose first item is an entry is a `MapLiteral`, otherwise a `ListLiteral` (so `[]` is a list literal), and an
  item of the other form is E0116 and left out. `[` cannot start a block, so a literal needs no parentheses in a head
  expression.
- **Indexing.** `[` after an expression is a postfix operator (`IndexExpression`), a level of nesting like a call; its
  index is a whole expression, so a block or `if` inside it is not a head's. Patterns are unchanged: `[` in a pattern
  is E0111.
- **`for` variables.** `ForStatement` carries an optional index `LoopName` and an element `LoopName` (`for x in c`,
  `for i, x in c`, `for k, v in m`), each a name or `_` (a `null` name) with an `alias` flag for a `var` before it
  (`for var x in c`, `for i, var x in c`); which forms apply to which iterable, and a `var` in the wrong place, are the
  binder's checks (E0287), so that a range and a collection share one grammar.
