## 3. Compiler pipeline

```
Source ─► Lexer ─► tokens ─► Parser ─► syntax tree ─► Binder/Checker ─► bound tree
       ─► Lowering ─► lowered tree ─► Emitter (Class-File API) ─► class bytes ─► Installer (VM)
```

Each stage is a separate package with its own unit tests, consumes the previous stage's output, and reports problems
to a shared `DiagnosticBag` instead of throwing.

| Stage           | Package                                  | Output                                                    |
|-----------------|------------------------------------------|-----------------------------------------------------------|
| Lexer           | `internal.syntax`                        | a list of `Token` (kind, text, span), ending with `END_OF_FILE` |
| Parser          | `internal.syntax`                        | `SyntaxTree`: sealed-interface records with source spans  |
| Binder/Checker  | `internal.semantics`                     | `BoundTree`: resolved symbols, every expression typed     |
| Lowering        | `internal.lowering` (from M1)            | a simpler bound tree (see 3.4)                            |
| Emitter         | `internal.codegen`                       | class files as `byte[]`                                   |
| Installer       | `internal.runtime`                       | classes defined in a unit class loader and linked in a VM |

### 3.1 Lexer *(M0)*

Hand-written, single pass over the `String`, producing tokens with a `SourceSpan` (start offset, end offset; line and
column are computed from a line-start table on demand). Invalid characters, unterminated strings and comments, and
malformed or out-of-range literals become diagnostics plus an error token, and lexing continues.

### 3.2 Parser *(M0)*

Hand-written recursive descent with precedence climbing for binary operators. The syntax tree is a set of records
implementing sealed interfaces (`Expression`, `Statement`, `Declaration`, later `Pattern` and `TypeSyntax`), each with
a `SourceSpan`. On a syntax error the parser reports one diagnostic for the statement and resynchronises after the
next `;` at the same brace depth, before the `}` that closes the enclosing block, or before a line that starts with
a statement or declaration keyword (M1), so several syntax errors are reported per run. A missing `}` is reported at
the end of the file, or where a line starts with a top-level `fn` or `export`; a broken function header skips to its
body or to the next declaration, and the function stays declared, so its calls report nothing more (M1). A missing `;`
before a token on a new line is reported and parsing resumes at that token. No syntax error is reported in a statement
that contains a token the lexer already rejected. After an unterminated string, which the lexer ends at the end of
its line, parsing resumes on the next line. The syntax tree is the one the editor API exposes (M9), so it keeps every
node's exact span.
