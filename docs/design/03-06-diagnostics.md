### 3.6 Diagnostics *(M0, rendering M1, source order M2)*

`Diagnostic` records severity, a stable code (`E` + number for errors, `W` + number for warnings), the message, the
`SourceLocation` with source name, line and column (1-based; columns count UTF-16 code units), and the text of the
source line where it starts (without its line terminator), so that a diagnostic is a small, self-contained value a
host can log or send to an editor. Warnings never fail a compilation; they reach the host through
`CompiledModule.warnings()` and `CompiledSnippet.warnings()` (M2). Every list of diagnostics the API returns, those
of `CompilationException` included, is in **source order**: by start offset, then in the order they were reported
(`DiagnosticOrder`), so a host shows them as an editor would, whatever order the stages report them in. A snippet's
diagnostics have the source name `<snippet>` and lines and columns within its text. `toString()` gives the one-line
form `name:line:column: error E0202: message`, which `CompilationException`'s message uses. `Diagnostic.render()`
produces the human form with a source snippet and a caret line:

```
error[E0202]: operator '+' cannot be applied to 'i32' and 'f32'
  --> combat.script:12:17
   |
12 |     let total = base + bonus;
   |                 ^^^^^^^^^^^^
```

The gutter is as wide as the line number. The carets mark the span on its first line, one per code point, at least
one (a missing `;` has an empty span). The caret line is padded with one space per code point before the column and
copies the source line's tabs, so the carets line up in a terminal, except after characters a terminal shows double
width (CJK, emoji). A source line longer than 120 code units is shown as a window around the column, with `...`
marking the cut ends, so rendering a minified one-line script stays readable and proportional to the window.

*(after M10)* **Diagnostics without a position.** A host reports some problems of its content that no position names:
a definition the game needs that no module defines, a module or a folder the content lacks. `SourceLocation.of(name)`
names a source and no position, its line, column and offsets 0 (`hasPosition()` false); the canonical constructor
accepts exactly that besides a position, so no position is half there. `Diagnostic.error(sourceName, code, message)`
makes an error of a whole source at such a location, and `Diagnostic.error(code, message)` one of the whole program,
whose `location()` is `null`: a component that is `null` there says what it is, where a location with an empty name
would collide with a source named `""`. Neither has a source line (the constructor refuses one). `toString()` prints
`name: error CODE: message` and `error CODE: message`; `render()` the header and ` --> name`, or the header alone.
`SourceLocation.toString()` gives `name:line:column` or `name`, which `Diagnostic`, `ScriptStackFrame`, `SymbolInfo`
and `ScriptTrap.render()` all print. Source order (`DiagnosticOrder.SOURCE_ORDER`, public as
`Diagnostic.sourceOrder()` for a host that sorts its own) puts the whole program's first, then sorts by source name,
and in a source puts the whole source's before its positioned ones; the compiler's lists, of one source, sort by start
as before. The compiler never makes a positionless location: `SourceText.locationOf` gives lines and columns from 1,
and the two other places that build one (`ScriptStacks`, `SymbolRecorder`) give line 1 or more.

**Bounded memory.** A hostile script must not make diagnostics exhaust memory. `SourceText` creates each line's text
at most once, and every diagnostic on that line shares it, so the line texts are never larger than the source.
`DiagnosticBag` records at most 100 errors and, separately, at most 100 warnings, in report order: the 101st error
reported is replaced by one final error `E0236` (`too many errors; stopping after 100`) and the 101st warning by one
final warning `W0003`, each at the span of the diagnostic it replaces, and later ones are ignored. So the cap never
turns a valid module with many warnings into a failure. Since the stages report in their own order and the API sorts
diagnostics by position (M2), the ones kept are not always the first in the source, and `E0236` and `W0003` appear
where their spans sort. The stages keep running (their work is bounded by the source size), but nothing more is
stored. The bag stores each report's code, span and arguments and formats the message only when the diagnostics are
read, so no JDK formatting class is first initialised deep in the compiler's recursion.

Diagnostic codes and messages are listed in `docs/DIAGNOSTICS.md` from M0 on; every diagnostic has at least one script
test, except `E0209`, which is tested from Java (its scripts would be megabytes).

*(after M10)* The list of codes ships with the jar: `Diagnostic.codes()` returns a `Diagnostic.Code` (code, severity,
title) for each constant of `DiagnosticCode`, sorted by code, the title being the constant's name in lower case with
spaces (`UNKNOWN_NAME` is `unknown name`), since a message template, `%s` for some, cannot serve as one. Each heading
of `docs/DIAGNOSTICS.md` reads `### E0201: unknown name`, and `ScriptSuiteCoverageTest` checks that the page's
headings, in order, with their section's severity, are exactly the list. The list is stable as the codes are: a code
keeps its meaning, a retired code is never reused, and a later version may add codes; a constant's name, and so its
title, is part of that promise.
