# Milestone 1: Core language — implementation plan

Based on the approved [design](design.md) (section numbers below refer to it). Package names are relative to
`be.imgn.script`. Every new package, main and test, gets a `package-info.java` with `@NullMarked`.

Each step is a vertical slice through every stage (lexer, parser, checker, lowering, emitter, runtime), ends with
`./mvnw verify javadoc:javadoc` green, and is committed with a message saying what now works. The script suite must
stay complete at every step: a diagnostic code is added to `DiagnosticCode`, `docs/DIAGNOSTICS.md` and a script test in
the same step, so `ScriptSuiteCoverageTest` passes after each one. Existing M0 tests whose meaning changes (listed per
step) are updated in the step that changes them, never to make a failure go away: each change follows from the design.

## Diagnostic codes and messages

Fixed here; each step adds its own. `%s`/`%d` are `String.format` arguments (always `Locale.ROOT`).

| Code  | Message template | Design | Step |
|-------|------------------|--------|------|
| E0006 | retired: moved to "Retired codes" in DIAGNOSTICS.md, removed from `DiagnosticCode` | 6.5 | 7 |
| E0010 | `string is too long for a constant: %d bytes, the limit is %d` (literals, interpolation pieces, folded constants) | 3.2, 6.5 | 5 |
| E0011 | `unterminated string interpolation; close it with '}' on the same line` | 6.5 | 7 |
| E0105 | `code is nested too deeply; the limit is %d levels` | 8.4 | 2 |
| E0106 | `functions can only be declared at the top level of a module` | 4 | 4 |
| E0107 | `only a variable can be assigned` | 3.3 | 2 |
| E0108 | `only functions can be exported` | 1 | 4 |
| E0109 | `ranges cannot be chained` | 5.3 | 3 |
| E0204 | `'%s' expects %d argument%s but got %d` (the third argument is `""` for one expected argument, `"s"` otherwise: `expects 0 arguments`, `expects 1 argument`, `expects 3 arguments`) | 8.3 | 4 |
| E0207 | `'%s' is a function and must be called` | 8.3 | 4 |
| E0209 | `module is too large to compile: %s` (new reasons: `function '%s' generates too much code`, `its string constants exceed %d bytes`) | 4, 3.2 | 4, 5 |
| E0210 | `expected a value of type '%s', found '%s'` | 3, 4, 5 | 2 |
| E0211 | `'if' branches have different types: '%s' and '%s'` | 5.2 | 2 |
| E0212 | `'if' used as a value needs an 'else' branch` | 5.2 | 2 |
| E0213 | `this expression produces no value` | 3.1 | 2 |
| E0214 | `'%s' is already defined in this scope` | 2 | 2 |
| E0215 | `'%s' is a built-in name and cannot be redefined` | 2 | 2 |
| E0216 | `cannot assign to '%s' because it is %s` (`a 'let' variable`, `a parameter`, `a loop variable`, `a constant`, `a function`) | 3.3 | 2 |
| E0217 | `'%s' can only be used inside a loop` | 5.4 | 3 |
| E0218 | `'%s' cannot leave a block that is used as a value` | 5.4 | 3 |
| E0219 | `'return' can only be used inside a function` | 4 | 4 |
| E0220 | `function '%s' returns a value of type '%s', so 'return' needs one` | 4 | 4 |
| E0221 | `function '%s' does not return a value, so 'return' cannot have one` | 4 | 4 |
| E0222 | `function '%s' must return a value of type '%s' on every path` | 4 | 4 |
| E0223 | `use 'return' to return a value from a function` | 4 | 4 |
| E0224 | `module variables are not supported yet; use 'const' for a constant, or declare '%s' inside a block or function` | 1 | 2 |
| E0225 | `'%s' is used before its declaration` | 2 | 5 |
| E0226 | `the initialiser of constant '%s' is not a constant expression` | 3.2 | 5 |
| E0227 | `a range can only be used in a 'for' loop` | 5.3 | 3 |
| E0228 | `cannot iterate over a value of type '%s'` | 5.3 | 3 |
| E0229 | `unknown type '%s'` | 3.1 | 2 |
| E0230 | `'%s' has no member '%s'` | 6 | 6 |
| E0231 | `'%s' is %s, not a value` (`a type`, `a namespace`) | 2 | 6 |
| E0232 | `cannot convert '%s' to '%s'` | 6.2 | 6 |
| E0233 | `division by zero in a constant expression` | 3.2 | 5 |
| E0234 | `function '%s' has too many parameters: %d, the limit is 255` | 4 | 4 |
| E0235 | `constant expressions are too large in total; the limit is %d bytes` | 3.2 | 5 |
| E0236 | `too many errors; stopping after %d` | 8.1 | 1 |
| E0237 | `'%s' is a built-in name that is not supported yet` (types, variants and namespaces of later milestones: `vec2`, `Option`, `Some`, `None`, `random`, `events`...) | 2 | 2 |
| E0238 | `no form of '%s' accepts (%s)` (an overloaded built-in such as `math.abs` called with argument types none of its forms takes; arguments listed as `'bool', 'i32'`) | 7 | 8 |
| W0001 | `'%s' shadows a parameter` | 2 | 4 |
| W0002 | `unreachable code` | 4 | 3 |
| W0003 | `too many warnings; stopping after %d` | 8.1 | 3 |

E0236 is testable in step 1 (101 unknown names); W0003 needs a warning, so it waits for W0002 in step 3.

## Step 1. Diagnostics: source lines, rendering, caps

Files: `Diagnostic`, `internal.syntax.SourceText`, `internal.diagnostics.DiagnosticBag`, `DiagnosticCode`,
`docs/DIAGNOSTICS.md`.

- `SourceText.lineText(int line)`: the line's text without terminator, created on first request and cached in a
  `String[]` indexed by line, so every diagnostic on a line shares one `String` (8.1).
- `Diagnostic` gains the component `sourceLine` (after `location`), checked non-null, and `render()`: header
  `severity[CODE]: message`, `  --> name:line:column`, a gutter as wide as the line number, the line (or a 120-unit
  window around the column with `...` at cut ends), and the caret line: one space per code point before the column
  (tabs copied), then `^` over the span's code units clipped to the line end, at least one. Implemented in a small
  package-private helper `DiagnosticRendering` so `Diagnostic` stays a plain record.
- `DiagnosticBag`: counts errors and warnings separately; the 101st of a severity records E0236 (or W0003, step 3) at
  its span and sets a flag that drops everything later of that severity. `MAXIMUM_DIAGNOSTICS_PER_SEVERITY = 100`.
- Public API Javadoc: `render()`, `sourceLine`, with `@since 0.1.0` (unreleased).

Tests: `DiagnosticRenderingTest` (single-line span, empty span, multi-line span clipped, tab before the column,
surrogate pair before the column, line numbers of 1 and 4 digits, a 10,000-unit line windowed at the start, middle and
end), `DiagnosticBagTest` (cap per severity, final diagnostic span, warnings never add an error), `SourceTextTest`
(same `String` instance for two diagnostics on one line, CRLF and lone CR line texts). Script:
`diagnostics/tooManyErrors.script` (101 unknown names; 100 E0201 expectations plus E0236).

## Step 2. Blocks, local variables, assignment, `if`, `while`, lowering

### Syntax (`internal.syntax`)

- `TokenKind`: no change yet (`const` arrives in step 5).
- `TypeSyntax(String name, SourceSpan span)`.
- `Block(List<Statement> statements, @Nullable Expression trailingExpression, SourceSpan span)`.
- `Expression` gains `BlockExpression(Block block)`, `IfExpression(List<IfArm> arms, @Nullable Block elseBlock, span)`
  with `IfArm(Expression condition, Block block)` (else-if chains flat, 8.4).
- `Statement` gains `VariableDeclaration(boolean mutable, String name, SourceSpan nameSpan, @Nullable TypeSyntax type,
  Expression initializer, span)`, `Assignment(Expression target, AssignmentOperator operator, SourceSpan operatorSpan,
  Expression value, span)`, `IfStatement(IfExpression ifExpression)`, `WhileStatement(Expression condition, Block body,
  span)`, `BlockStatement(Block block)`.
- `AssignmentOperator` enum: `ASSIGN` and the eleven compound forms, each mapping to its `BinaryOperator` (or none).
  Step 2 supports `=` and the compound forms of the arithmetic operators; the bitwise ones are accepted by the parser
  and resolved through the same table once step 6 adds their binary operators.
- `Parser`:
  - `parseStatement` dispatches on the first token: `let`/`var` → declaration; `if` → `IfStatement`; `while`; `{` →
    `BlockStatement`; otherwise an expression, then `;` (expression statement) or an assignment operator (assignment;
    target must be a `NameExpression`, else E0107 at the target).
  - `parseBlock`: statements until `}`; an expression followed by `}` is the trailing expression; an `if` or block
    statement that is last and not followed by `;` becomes the trailing expression (5.1). A missing `}` at end of file
    is E0102 `expected '}'`.
  - `parsePrimary` adds `{` (block expression) and `if` (if expression, `else` optional at parse time; E0212 is the
    checker's).
  - **Head expressions** (`if`/`while` conditions): parsed with a flag that stops `parsePrimary` from taking `{` as a
    block expression, so `if x {` reads `x` as the condition. A block in a condition needs parentheses.
  - **Nesting** (8.4): `enterNesting()` is called for each block, each `if`/`while` statement, each parenthesised
    expression, prefix operator, call and operator-chain level as today; `else if` arms are parsed in a loop without
    nesting. E0105 message reworded.
  - **Recovery** (8.2): `skipToStatementEnd` tracks brace depth: it stops after a `;` at depth 0, before a `}` at depth
    0 (left for the enclosing block), or before a statement-starting keyword (`let var const fn export if while for
    return break continue`) that begins a line. Bad-token and unterminated-string rules kept.

### Semantics (`internal.semantics`)

The checker is split by concern, each class small enough for the Checkstyle limits:

| Class | Responsibility |
|-------|----------------|
| `Checker` | entry point; module-level passes; owns the `Scope` chain and the shared state |
| `StatementBinder` | statements: declarations, assignment, `if`, loops, blocks, expression statements |
| `ExpressionBinder` | literals, names, operators, calls, blocks and `if` as values |
| `Scope` | a block's names (`LinkedHashMap<String, Symbol>`), its parent, and whether it is a value-block boundary (step 3) |
| `Symbol` (sealed) | `LocalVariable(name, type, kind, declarationSpan)` with `LocalKind` `LET`, `VAR`, `PARAMETER`, `LOOP_VARIABLE`; later `FunctionSymbol`, `ConstantSymbol` |
| `TypeResolver` | `TypeSyntax` → `BuiltinType`, E0229 for any other name |
| `PredeclaredNames` | the reserved names of design 2 and what each is (type, namespace, function, variant); E0215 |

- Bound tree additions: `BoundExpression.LocalRead(LocalVariable)`, `BoundExpression.Block(BoundBlock)`,
  `BoundExpression.If(arms, elseBlock, type)`; `BoundStatement.VariableDeclaration(LocalVariable, initializer)`,
  `Assignment(LocalVariable, value)`, `CompoundAssignment(LocalVariable, BoundBinaryOperator, value, operatorSpan)`,
  `If(arms, @Nullable elseBlock, completesNormally)`, `While(condition, body, constantTrue, completesNormally)`,
  `BlockStatement(BoundBlock)`. `BoundBlock(statements, @Nullable trailingValue, completesNormally)`.
- Typing: E0210 on annotation mismatch, assignment, conditions (`bool`); E0213 for a unit initialiser; E0211/E0212 for
  `if` values; E0214 duplicate in the same block; E0215; E0216 for `let` (others in later steps); assignment to an
  unknown name is E0201. Expression statements accept calls, blocks and `if` (E0206 otherwise), and a statement block's
  trailing expression follows the same rule.
- `print` keeps its special binding; M0's `ExpressionStatement` rule is generalised.

### Lowering (`internal.lowering`, new)

`Lowerer.lower(BoundModule) → BoundModule`. Step 2 rules: `While` → `Loop(LoopTarget, @Nullable condition, body,
step = empty, completesNormally)`; `CompoundAssignment` → `Assignment` of a `Binary` (keeping `operatorSpan`); statements
after a non-completing statement in a block are dropped. `LoopTarget` is an identity object shared by a loop and the
`break`/`continue` statements targeting it (step 3). The emitter throws `IllegalStateException` on `While`, `For` or
`CompoundAssignment`.

### Code generation (`internal.codegen`)

- `LocalSlots`: allocates JVM slots in stack order per block (`enterBlock`/`exitBlock`), and records for each script
  local its `LocalVariableTable` entry (name, descriptor: `I`, `F`, `Z` for `bool`, `Ljava/lang/String;`, start and end
  labels). Hidden locals have no entry.
- `ControlFlowEmitter`: `if` statements and expressions (arms in order; no `goto` after an arm that does not complete
  normally; merge label bound only if some arm completes), `Loop` (condition at the top; `continue` label before the
  step; exit label bound only when the loop completes normally), blocks.
- `StatementEmitter`: declarations (`istore`/`fstore`/`astore`), assignment, block statements. Line entries at each
  statement and each condition (9.2).
- `ExpressionEmitter`: `LocalRead` (`iload`/`fload`/`aload`), block and `if` values.
- `ModuleSizeCheck`: node counting extended to every new node; per-statement budget unchanged.

### Tests

Java: `ParserTest` (declarations, assignment and E0107, blocks with and without trailing expression, trailing `if`
rule, `if` chains as one node, head-expression `{`, recovery at `}` and at a keyword on a new line, nesting counter
including blocks), `CheckerTest` (scopes and shadowing, each new diagnostic, error-type suppression through a
variable), `LowererTest` (while, compound assignment, dropped statements), `EmitterTest` (`LocalVariableTable` entries
with names, `Z` for bool, scopes; every class verifies), `CompilerLimitsTest` (10,000 nested blocks → E0105; a 5,000-arm
`else if` chain → E0209 and a 400-arm chain compiles; the stack cases of amendments 1 and 29 in a child JVM).

Script files (top-level code uses blocks, since module variables are M2):
- `variables/`: `letInferred`, `varAssigned`, `typeAnnotation`, `typeAnnotationMismatch` (E0210), `unknownType`
  (E0229), `initializerWithoutValue` (E0213), `assignToLet` (E0216), `assignWrongType` (E0210), `assignToUnknownName`
  (E0201), `assignToExpression` (E0107), `duplicateInSameBlock` (E0214), `shadowInInnerBlock`, `declarationSeesOuterName`
  (`let x = x + 1;`), `scopeEndsWithBlock` (E0201), `builtInNameRedefined` (E0215, `let math = 1;`),
  `compoundAssignment` (each arithmetic form), `compoundDivisionByZero` (trap line), `compoundAssignmentWrongType`
  (E0202), `chainedAssignment` (E0102).
- `control/`: `ifStatement`, `ifElse`, `elseIfChain`, `ifConditionNotBool` (E0210), `ifExpression`,
  `ifExpressionWithoutElse` (E0212), `ifBranchesDiffer` (E0211), `blockExpression`, `blockWithoutValue` (E0213),
  `trailingIfIsBlockValue`, `trailingIfInStatementBlock`, `blockStatementUnusedValue` (E0206), `nestedIfExpressions`.
- `loops/`: `whileLoop`, `whileConditionNotBool` (E0210), `whileFalseNeverRuns`, `whileWithBlockCondition` (in
  parentheses).
- `syntax/`: `missingClosingBrace`, `recoveryAtClosingBrace`, `recoveryAtKeyword`, `blocksNestedTooDeeply` (E0105).
- Updated M0 files: `syntax/expressionNestedTooDeeply` and `syntax/operatorChainTooLong` (E0105 message).

## Step 3. `for`, ranges, `break`, `continue`, reachability warnings

- Syntax: `ForStatement(String variableName, SourceSpan nameSpan, Expression iterable, Block body, span)`,
  `BreakStatement(span)`, `ContinueStatement(span)`, `RangeExpression(Expression start, boolean inclusive, Expression
  end, SourceSpan operatorSpan, span)` at precedence 5 (non-chainable, like comparisons). `BinaryOperator` is not used
  for ranges: they are their own node.
- Checker: `for` binds a `LOOP_VARIABLE` (E0216 on assignment); its iterable must be a `RangeExpression` (parentheses
  removed) with `i32` bounds (E0210), anything else E0228; a range anywhere else E0227. `break`/`continue` resolve the
  innermost `LoopTarget` (E0217 outside loops; E0218 if a value-block boundary lies between). `Reachability` (new, in
  `internal.semantics`) computes "completes normally" by design 4's rules and finds the first unreachable statement of
  each block (W0002, statements still bound). `While.constantTrue` is set when the condition is the literal `true`
  (step 5 generalises to constant expressions).
- Lowering: `For` → block of hidden end local + loop variable + `Loop` as in design 9.3 (exclusive: condition `i <
  end`, step `i = i + 1`; inclusive: guard `If(start <= end)`, no condition, step `if i == end break; i = i + 1`).
  Synthetic nodes carry completion and their `LoopTarget`. A `While` with `constantTrue` becomes a `Loop` without
  condition.
- Emitter: `Break` → `goto` exit; `Continue` → `goto` continue label; exit and continue labels registered per
  `LoopTarget`.

Tests: `ReachabilityTest`; `LowererTest` (both `for` forms, constant-true `while`); `EmitterTest` (a `for` loop
variable in the `LocalVariableTable`, hidden end local absent). Script files in `loops/`: `forExclusive`,
`forInclusive`, `forEmptyRange`, `forBoundsEvaluatedOnce`, `forBoundsLeftToRight`, `forInclusiveToMaximum`,
`forExclusiveFromMinimum`, `forParenthesisedRange`, `forOverNonRange` (E0228), `forFloatBounds` (E0210),
`assignLoopVariable` (E0216), `rangeOutsideFor` (E0227), `breakLeavesLoop`, `continueSkipsRest`,
`continueInForAdvances`, `nestedLoopsBreakInner`, `breakOutsideLoop` (E0217), `continueOutsideLoop` (E0217),
`breakFromValueBlock` (E0218), `breakInsideLoopInsideValueBlock` (allowed), `whileTrueWithBreak`,
`unreachableAfterBreak` (W0002), `unreachableStatementStillChecked` (W0002 and E0201), `forVarNotYetSupported`
(E0102). `diagnostics/tooManyWarnings.script` (100 W0002 plus W0003; the module still loads and runs).

## Step 4. Functions, returns, call-depth fallback

- Syntax: `FunctionDeclaration(boolean exported, String name, SourceSpan nameSpan, List<Parameter> parameters,
  @Nullable TypeSyntax returnType, Block body, span)`, `Parameter(name, nameSpan, TypeSyntax type)`,
  `ReturnStatement(@Nullable Expression value, span)`. `ModuleSyntax(source, List<TopLevelItem> items)` with `sealed
  interface TopLevelItem permits Statement, FunctionDeclaration`. `fn` inside a block: E0106, skip the declaration by
  brace matching. `export` not before `fn`: E0108.
- Checker: pass 1 declares every function (E0214 duplicates, E0215, E0234); pass 2 binds bodies with a function
  context (return type). `FunctionSymbol(name, parameterTypes, returnType, exported)`; `BoundExpression.Call(
  FunctionSymbol, arguments)`; `BoundFunction(symbol, parameters, body)`; `BoundModule(moduleName, source, functions,
  initializer)`. Calls: E0204 (generalised; `print` uses it too), E0210 per argument, E0207 for a function name used
  without call, E0208 unchanged. Returns: E0219, E0220, E0221, E0210 for a wrong value type; missing return E0222 at the
  function name; E0223 when the body's reachable end has a trailing expression (no E0206 then). W0001 when a body-level
  local shadows a parameter; E0214 for duplicate parameters.
- Emitter: `FunctionEmitter` emits one method per function: `ACC_PUBLIC` if exported else `ACC_PRIVATE`, `ACC_STATIC`,
  descriptor from the parameter and return types, `MethodParameters` attribute, parameters in slots 0.., body, and a
  final `return` only if the body completes normally (unit functions). `Call` → `invokestatic` of the module class with
  a line entry. `Return` → `ireturn`/`freturn`/`areturn`/`return`.
- `ModuleSizeCheck`: per-function code estimate (E0209 `function '%s' generates too much code`) and pool entries per
  function (name, descriptor, method reference, `LocalVariableTable` and `MethodParameters` names and descriptors).
- Runtime: `ScriptStacks` unchanged (method name = function name). `TrapKind.CALL_DEPTH_EXCEEDED`; `ApiAccess.Factory`
  gains `newScriptTrap(TrapKind, Throwable cause)` whose frames come from the cause's stack trace;
  `ScriptTrap(kind, cause)` constructor. `ModuleInstaller.runInitializer` catches `StackOverflowError` around the
  proxy's `run()` and throws the trap. `VmRuntime.exportedFunction(moduleName, functionName, MethodType)` finds the
  public method of an installed module (an `IllegalArgumentException` if absent or not exported) and returns it wrapped
  with `MethodHandles.catchException(handle, StackOverflowError.class, converter)`, where the converter is
  `CallDepth.trap(StackOverflowError)` adapted with `dropArguments` and `asType`.
- **Warm-up** (design 4): `RuntimeWarmUp.run()` in `internal.runtime`, called from a static initialiser of
  `VmRuntime`, calls every support method on every path and creates one trap of each kind; each step that adds a
  support method adds it here. A unit test asserts that `RuntimeWarmUp` covers every static method `CompilerRuntime`
  lists, so it cannot fall behind.
- Child-process test `StackOverflowRecoveryTest`: starts `java` (from `java.home`) with the test class path running a
  small `main` class in test sources (`OverflowProbe`) that loads a script whose recursion overflows while each frame
  first divides by zero and then calls every helper, and then runs every helper and trap in the same and a new VM,
  printing `ok`; the test asserts exit code 0 and `ok`. Steps 6–8 extend the probe's script as helpers are added.

Tests: `ParserTest`, `CheckerTest` (two passes, forward calls, mutual recursion), `EmitterTest` (method flags,
descriptors, `MethodParameters`, `LocalVariableTable` of parameters, the `if`/`return` function of design 9.3 verifies),
`VmRuntimeTest` (`exportedFunction` finds exported, rejects private and unknown; its handle turns a stack overflow into
`CALL_DEPTH_EXCEEDED` with the cause), `ScriptTrapTest`-style check of a full stack through three functions,
`CompilerLimitsTest` (function too large). Script files in `functions/`: `callFunction`, `callBeforeDeclaration`,
`functionWithParameters`, `functionReturnsValue`, `unitFunctionFallsOffEnd`, `earlyReturnFromUnitFunction`,
`recursion` (factorial), `mutualRecursion`, `argumentsLeftToRight`, `wrongArgumentCount` (E0204), `wrongArgumentType`
(E0210), `functionUsedAsValue` (E0207), `duplicateFunction` (E0214), `duplicateParameter` (E0214),
`parameterIsImmutable` (E0216), `parameterShadowedWarns` (W0001), `localShadowsFunction`, `missingReturn` (E0222),
`missingReturnOnOnePath` (E0222), `returnFromBothBranches`, `whileTrueNeedsNoReturn`, `returnValueFromUnitFunction`
(E0221), `returnWithoutValue` (E0220), `returnWrongType` (E0210), `returnOutsideFunction` (E0219),
`trailingExpressionInsteadOfReturn` (E0223 only), `trailingIfInsteadOfReturn` (E0223 only), `functionInsideBlock`
(E0106), `exportFunction`, `exportNonFunction` (E0108), `unitCallAsValue` (E0213), `tooManyParameters` (E0234, 256
parameters on a few lines), `returnInsideValueBlock`. `traps/`: `trapInsideFunctionReportsItsLine`,
`trapStackThroughCalls`, `runawayRecursion` (`call depth exceeded`, function on one line). Updated M0 files:
`print/printNotCalled` and `print/printStatementWithoutCall` (E0207 message).

## Step 5. Constants and folding

- `TokenKind.CONST_KEYWORD` (reserved; `keywordReserved` test extended). Syntax `ConstantDeclaration(name, nameSpan,
  @Nullable TypeSyntax type, Expression initializer, span)`, a `Statement` (allowed at top level and in blocks).
- Checker: E0224 (step 2) gains its `const` suggestion now that the keyword exists; before, the message says `declare '%s' inside a block or function`. `ConstantSymbol(name, type,
  @Nullable Object value)` (value `null` for an erroneous constant). Top-level constants are declared and folded in
  order in pass 1, before function bodies; top-level code referencing a later constant → E0225 (the checker knows each
  constant's declaration index). `BoundExpression.ConstantValue(Object value, type)` replaces every constant use.
- `ConstantFolder` (new): folds a bound expression to a value or reports why not (`NOT_CONSTANT`, `DIVISION_BY_ZERO`,
  `TOO_LONG`, `BUDGET_EXHAUSTED`), implementing every M1 operator with Java's own operations (`int` wrapping, `float`,
  `String.compareTo`), short-circuit `&&`/`||`, conversions and text forms through `TextForms`. `FoldingBudget` (1 MiB,
  shared by one compilation) is charged before each string is built (modified UTF-8 length, computed from the operands'
  lengths) and before each string comparison (both lengths). For a `const`: E0226, E0233, E0010, E0235. For a `while`
  condition: any non-value result means "not constant", silently.
- `ModuleSizeCheck`: sums the modified UTF-8 bytes of distinct string constants; above 8 MiB → E0209 `its string
  constants exceed 8388608 bytes`.
- Lowering and emission: `ConstantValue` emits as a literal (`ldc` or short forms).

Tests: `ConstantFolderTest` (every operator, wrapping, NaN, `-0.0`, short circuit, division by zero, budget charging for
intermediate strings and comparisons, each constant folded once), `CheckerTest`, `CompilerLimitsTest` (doubling chain →
E0010; many 64 KiB constants → E0235; many `bool` constants comparing large strings → E0235; 5,000 doubling `i32`
constants compile in under a second; 8 MiB of distinct literals → E0209; a `while` condition `1 / 0 == 0` compiles
and traps). Script files in `constants/`: `integerConstant`, `constantWithType`, `constantTypeMismatch` (E0210),
`constantFromConstants`, `constantArithmeticWraps`, `constantFloat`, `constantStringConcatenation`,
`constantInFunctionDeclaredLater`, `constantInBlock`, `constantNotConstant` (E0226), `constantDivisionByZero` (E0233),
`constantShortCircuitSkipsDivision`, `constantUsedBeforeDeclaration` (E0225), `assignToConstant` (E0216),
`constantMatchesRuntime` (each operator folded and computed at run time print the same), `constantTooLong` (E0010,
built by doubling), `constantsTooLargeInTotal` (E0235, design reviewer's 40-line form), `whileTrueConstant`
(`const forever = true; while forever { ... break; }`), `duplicateConstant` (E0214), `constantAndFunctionClash`
(E0214). `variables/`: `topLevelLet` (E0224), `topLevelVar` (E0224).

## Step 6. Operators, conversions, numeric members

- `BinaryOperator` gains `BIT_OR` (6), `BIT_XOR` (7), `BIT_AND` (8), `SHIFT_LEFT`, `SHIFT_RIGHT`,
  `SHIFT_RIGHT_UNSIGNED` (9); `UnaryOperator.BIT_NOT`. `OperatorTable` adds the `i32` entries and string ordering.
- Member access: `Expression.MemberAccess(Expression receiver, String name, SourceSpan nameSpan, span)` parsed as a
  postfix (`.` identifier), a call of a member is `CallExpression(MemberAccess, ...)`. `MemberResolver` (new, in
  `internal.semantics`) resolves, by receiver: the type names `i32`/`f32` (constants of design 6.3 → `ConstantValue`),
  the namespace `math` (functions and constants, step 8), values of type `f32` (`isNaN`, `isFinite`) and `string`
  (step 7). Unknown member → E0230; a method without call → E0207; a type or namespace used as a value → E0231.
- Conversions: a call whose callee is the name `i32`, `f32` or `string` → `BoundExpression.Conversion(target,
  operand)`; arity E0204, disallowed source E0232; same-type conversion lowered away.
- `BuiltinFunction` (record in `BuiltinTable`, amendment 4): every built-in callable with its receiver or parameter types, result type and how it
  compiles (a `RuntimeMember`, or an inline instruction sequence such as `isNaN` = `dup; fcmpl; ...`). Bound node
  `BuiltinCall(BuiltinFunction, List<BoundExpression> arguments)`.
- Emitter: `iand ior ixor ishl ishr iushr`, `~` as `iconst_m1; ixor`, string ordering via `String.compareTo`,
  conversions `i2f`/`f2i`/`TextForms.of`, `isNaN` inline, `isFinite` via `DeterministicMath.isFinite` (the support
  class is created here with that one method and grows in step 8).
- `CompilerRuntime`: `String.compareTo`, `DeterministicMath` type and `isFinite`.

Tests: `ParserTest` (new precedence levels, `flags & mask == 0`), `CheckerTest`, `EmitterTest`, `SandboxAuditTest`
(new members accepted, `String.compareTo` with a wrong descriptor rejected). Script files: `bitwise/`: `and`, `or`,
`xor`, `not`, `shiftLeft`, `shiftRightArithmetic`, `shiftRightLogical`, `shiftCountMasked`, `bitwiseBindsTighterThan
Comparison` (named `bitwisePrecedence`), `bitwiseOnBool` (E0202), `compoundBitwiseAssignment`. `comparison/`:
`stringOrdering`, `stringOrderingByCodeUnit` (non-ASCII and surrogates), `stringOrderingEmpty` (replacing M0's
`stringOrderingNotSupported`). `conversions/`: `integerToFloat`, `integerToFloatRounds` (16777217), `floatToInteger
Truncates`, `floatToIntegerSaturates`, `nanToInteger`, `infinityToInteger`, `toString`, `toStringOfFloat`,
`sameTypeConversion`, `boolToInteger` (E0232), `stringToFloat` (E0232), `conversionArgumentCount` (E0204).
`numbers/`: `integerLimits`, `floatConstants` (each, printed), `epsilon`, `isNaN`, `isFinite`, `unknownMember` (E0230),
`typeAsValue` (E0231), `methodNotCalled` (E0207), `isNaNOnInteger` (E0230). Updated M0 file:
`syntax/laterOperatorNotYetSupported` (now uses an operator still unsupported, `?`).

## Step 7. Strings: members and interpolation

- `TrapKind.INDEX_OUT_OF_BOUNDS` (`index out of bounds`). `Strings` gains `substring(String, int, int)` (trap),
  `contains`, `trim`, and `interpolate` with 2, 3, 4 and `String[]` parameters; `String.length`, `startsWith`,
  `endsWith` on the allowlist. `MemberResolver` adds the string members.
- Lexer: `StringLiteralScanner` returns, for a string with `${`, a `STRING_START` token and pushes an interpolation
  frame; the `Lexer` main loop tracks `{`/`}` depth per frame; a `}` at depth zero resumes string scanning, producing
  `STRING_MIDDLE` or `STRING_END`. A line end inside a frame: E0011 and a bad token, resuming on the next line. E0010
  per piece. E0006 retired (constant removed; DIAGNOSTICS.md "Retired codes"; `ScriptSuiteCoverageTest` reads that
  section, asserts its codes are absent from `DiagnosticCode`, and excludes them from both checks).
- Parser: `InterpolatedString(List<String> pieces, List<Expression> parts, span)`; a part is a full expression (nesting
  +1). Checker: every M1 type that has a value (`i32`, `f32`, `bool`, `string`) can be interpolated, so the only
  error is E0213 for a part without a value. Folding of constant interpolations
  (budget-charged). Lowering → `BuiltinCall(INTERPOLATE_n, texts)` with `Conversion`s to string for non-string parts.

Tests: `LexerTest` (token sequences for nested interpolations, braces inside, strings inside, E0011, line end recovery),
`ParserTest`, `LowererTest`, `StringsTest`-style checks through scripts only (no tests in the support package).
Script files: `strings/`: `length`, `lengthCountsCodeUnits`, `substring`, `substringEmpty`, `substringOutOfBounds`
(trap), `substringStartAfterEnd` (trap), `contains`, `startsWithEndsWith`, `trim`, `lengthIsNotCallable` (E0208),
`unknownStringMember` (E0230). `interpolation/`: `interpolateEachType`, `interpolateExpression`,
`interpolateNestedString`, `interpolateIfExpression`, `interpolateBlock` (braces inside), `interpolateFiveParts`
(array form), `dollarWithoutBrace`, `escapedDollarBrace`, `emptyInterpolation` (E0101), `unterminatedInterpolation`
(E0011), `interpolateUnit` (E0213), `interpolatedConstant`, `interpolationAtStartAndEnd`. `traps/`:
`indexOutOfBoundsReportsItsLine`. Removed: `lexical/interpolationNotSupported` (its code is retired).

## Step 8. The math library

- `DeterministicMath`: one static method per function and overload of design 7, each a few lines, no static state.
  `MemberResolver`: the `math` namespace (functions by argument types, `pi`/`tau` constants, E0204 for wrong counts,
  E0210 for mismatched argument types, mixing `i32` and `f32` included). `BuiltinFunction` entries. Allowlist entries.
  Warm-up calls each.
- `MathPrecisionTest` (test sources, package `internal.runtime`): a `BigDecimalReference` helper (40+ digits, π to 90
  digits, argument reduction), arguments from edge values, powers of two and a seeded `SplittableRandom` (seeded, so
  the sample is the same everywhere); asserts exact, correctly rounded or faithful results per function, infinity on
  overflow. `MathGoldenTest`: a committed resource `math-golden.txt` with a few hundred lines `function arguments
  → result bits` (hexadecimal `Float.floatToRawIntBits`), generated once by a documented test method that is disabled
  by default (`@EnabledIfSystemProperty`), and compared bit for bit.

Script files in `math/`: one per function family (`abs`, `absOfMinimum`, `minMax`, `minMaxNaN`, `minMaxNegativeZero`,
`clamp`, `clampLowAboveHigh`, `sign`, `floorCeilTrunc`, `round`, `roundHalfAwayFromZero`, `roundNegativeZero`, `sqrt`,
`sqrtNegative`, `pow`, `expLog`, `expOverflow`, `trigonometry`, `inverseTrigonometry`, `atan2`, `hypot`, `lerp`,
`piTau`), plus `mixedArgumentTypes` (E0238, `math.min(1, 2.0)`), `singleFormWrongType` (E0210, `math.sqrt(1)`), `wrongArgumentCount` (E0204), `unknownMathFunction` (E0230),
`mathAsValue` (E0231), `mathFunctionNotCalled` (E0207).

## Step 9. Benchmarks

- `script-benchmarks/pom.xml` after json's: parent `be.imgn.script:parent`, skip properties, `jmh-core` and
  `jmh-generator-annprocess` at the version `./mvnw versions:display-property-updates` reports as latest (1.37 when
  this plan was written), `exec-maven-plugin` (version managed by the parent) running `org.openjdk.jmh.Main`. Root POM
  lists the module; the release workflow already deploys only `parent` and `script`.
- `be.imgn.script.benchmarks.SpringBenchmark` (script function vs Java, one damped spring over 500 steps with
  `math.sin` and `math.sqrt`) and `CallOverheadBenchmark` (tiny function through `exportedFunction` vs a Java static
  method). Both load the script once per trial through `VmRuntime` (class path).
- Run with `-prof gc` on this machine; results, machine and JDK in `docs/milestones/01-core-language/benchmarks.md`.
- `ci.yml` builds the module as part of `verify` (it has no tests; the build proves it compiles).

## Step 10. Documents and final check

- `LANGUAGE.md`: sections 2 (module body in M1, `const`), 3.2 (keyword `const`, predeclared names), 3.3
  (interpolation), 5.1–5.3 (variables, `const`, functions), 6.1 (levels; nesting limit wording), 6.3 (string
  ordering), 6.5 (string members, no case mapping), 6.6, 6.8, 6.9, 7 (statements, trailing `if`, value-block rule,
  `for`), 14.2 (`f32.epsilon`, `minPositive`), 14.3 (precision table), 15 (`index out of bounds` in M1, `call depth
  exceeded` fallback in M1), 16 and 16.1 (grammar of the M1 subset). Tags changed to say what works.
- `DESIGN.md`: 1.4 (benchmark module exists), 3.4 (lowering stage and what stays in the emitter), 3.5 (functions,
  `LocalVariableTable`, `MethodParameters`, size checks, OSR note), 3.6 (rendering, caps), 5.4 (allowlist table), 5.6
  (call-depth fallback, warm-up), 5.7 (`TextForms` as allocation point), 5.14 (no case mapping; NaN bits).
- `DIAGNOSTICS.md`: every code of this plan; "Retired codes" section.
- `script/src/test/scripts/README.md`: unchanged syntax; note on writing top-level tests inside blocks until M2.
- `README.md`: status line.
- Final check: a fresh clone of the branch, `./mvnw -B verify javadoc:javadoc`; count tests and script files.

## Risks

| Risk | Mitigation |
|------|------------|
| Checkstyle method length (60), complexity (12) and return count (4) in the checker and emitter | the split into binders and emitters above; `switch` over sealed sub-families delegating to small methods |
| Error Prone `ImmutableEnumChecker` on `BuiltinFunction` holding `ScriptType` lists | `BuiltinType` is an enum (immutable); lists stored as `List.of(...)` (`ImmutableList`-compatible), or the table kept as records in a class, as M0 did for operators |
| Class-File API rejects labels bound past the code end, dead `goto`s | completion flags drive emission (step 2, 3, 4); `EmitterTest` cases for each shape; `PATCH_DEAD_CODE` for expression-level dead code |
| `LocalVariableTable` ranges for dead or empty scopes | entries only for locals whose start label precedes their end label; verified by `ClassFile.verify` and an `EmitterTest` case |
| `StackOverflowError` tests flaky | trap kind and the one-line function; the child-process test checks recovery, not the depth |
| Child process unavailable on CI | it uses only `java.home` and the test class path, which Surefire provides |
| Math reference too slow | sample size a few thousand arguments per function; `BigDecimal` series with bounded terms |
| `ScriptSuiteCoverageTest` failing mid-milestone | codes added with their script tests in the same step |
| Hidden `invokedynamic` in support code (lambdas) breaks the warm-up promise | `RuntimeWarmUpTest` plus a test that walks the support classes' class files and rejects `invokedynamic` |
| Benchmark on the class path while `script` is a named module | JMH runs on the class path, where the `script` jar is part of the unnamed module and its internal packages are accessible; documented in the benchmark module's POM |

## Amendments from the plan review, round 1

These amendments take precedence over the steps above where they differ. Design 8.4 (stack size) and 9.3 (dead-code
example) were amended with them.

1. **Stack budget (blocker).** The small-stack test uses a 512 KiB thread (design 8.4, amended): the reviewer measured
   M0's parser at about seven frames per parenthesis level, about 384 KiB for 256 levels. Step 2 merges the parser's
   per-level methods where readable (`parseBinary` with its operator loop; `parseUnary` with `parsePostfix`), then
   measures each recursive stage (parser, checker, lowering, emitter, size check) with a probe test that finds the
   smallest stack compiling the deepest accepted program, and records the figures in `benchmarks.md`. Steps 3–7 rerun
   the probe as stages grow. If a stage cannot fit in 512 KiB, it is restructured; the limit of 256 is not lowered
   without amending the design.
2. **E0224 moves to step 2** (table updated), so a top-level `let`/`var` has a defined meaning from the step that parses
   it; `variables/topLevelLet` and `topLevelVar` move to step 2. `lexical/keywordReserved.script` is rewritten in step 2
   with `match`, which stays reserved through M1. The name of a rejected top-level variable is declared with the error
   type, so its uses add nothing.
3. **M0 tests changed per step** (complete list): step 1 `OutcomeComparisonTest` (`Diagnostic` constructor); step 2
   `keywordReserved`, `expressionNestedTooDeeply`, `operatorChainTooLong`; step 4 `printNotCalled`,
   `printStatementWithoutCall` (E0207 message); step 5 `CompilerLimitsTest.anOverlongStringLiteralGetsADiagnostic`
   (E0010 message); step 6 `stringOrderingNotSupported` (replaced), `laterOperatorNotYetSupported`; step 7
   `interpolationNotSupported` (removed). `printWithTwoArguments` and `printWithoutArguments` keep their text and are
   not changed. In step 5, once E0010 has a script test (`constants/constantTooLong`), E0010 leaves
   `CODES_TESTED_FROM_JAVA`, and the suite README and DIAGNOSTICS.md say only E0209 is tested from Java.
4. **Built-in table as records** (step 6, risk table). `BuiltinFunction` is a record (name, receiver or parameter types,
   result type, how it compiles) held in a final class `BuiltinTable` with lookup maps, as M0's `OperatorTable` does;
   no enum holds a `List`, a `ScriptType` field of a sealed type, or a record (the reviewer showed `ImmutableEnumChecker`
   rejects each). A plain enum of keys is used only where a key is needed.
5. **Stack-overflow probe** (step 4). The probe script exports `fn probe(depth: i32) -> i32` that recurses `depth`
   times and, at the bottom, first uses every helper and then divides by zero. The child's `main` (`OverflowProbe`)
   calls it with growing depths until the trap kind becomes `call depth exceeded`, then runs every helper and trap in
   the same VM and in a new one, and reports through its exit code (0 success, a distinct code per failure); no
   `System.out`. The child's `-cp` is built from `jdk.module.path`, `java.class.path` and the test output directory,
   so everything runs on the class path in the unnamed module.
6. **Scope labels** (steps 2–4). A local's scope-end label is separate from branch labels and always bound (at the end
   of its block's code, or at the end of the method), whatever reachability says, since the Class-File API fails on an
   unbound label in a local-variable entry. `EmitterTest`: a block-local in the last block of a function whose body ends
   in `return`.
7. **Member access counts toward nesting** (step 6, design 8.4 amended): each `.name` is a level, like a call;
   `CompilerLimitsTest` case with 100,000 chained member accesses.
8. **Benchmark module** (step 9), following json exactly: `excludeArtifacts` in the `central-publishing-maven-plugin`
   configuration of the benchmark POM (the release workflow deploys the whole reactor, so the earlier statement was
   wrong); its `package-info.java` without `@NullMarked`, which `-Xlint:processing -Werror` rejects with the JMH
   processor, and the only package exempt from the rule at the top of this plan; `jmh-generator-annprocess` on
   `annotationProcessorPaths` with `combine.children="append"`, not as a dependency; `@State` fields set in `@Setup`
   get placeholder initialisers for NullAway.
9. **Top-level recovery** (step 4, design 8.2). A broken function header skips to its body's `{` (parsed normally) or,
   if none comes before the next line starting with `fn`/`export`/`const`/`let`/`var`, to that line. A missing `}`
   ends the function at a line starting with `fn` or `export`, reported as E0102 `expected '}'`. The parser's
   `statementHasError` flag is saved and reset for each nested statement and restored after, so one error per
   statement is reported at every depth. Tests: `ParserTest` cases, and scripts `diagnostics/errorInEachFunction`
   (three functions, three errors), `syntax/missingBraceBeforeFunction`, `syntax/brokenFunctionHeader`.
10. **Later built-in names** (steps 2, 6, 8): E0237 (table) wherever a reserved name of a later milestone is used as a
    type, value, call or namespace. Scripts (step 2): `names/laterTypeName` (`let v: vec2 = ...`), `names/laterVariant`
    (`print(None)`), `names/laterVariantCall` (`Some(1)`), `names/laterNamespace` (`random.nextI32(6)`, step 6, once member access parses),
    `names/laterNamespaceAsValue` (`let e = events;`).

Minor amendments:

11. E0204's message pluralises by its own argument (table).
12. The linear-time folding test counts `ConstantFolder` operations (a package-private counter) instead of timing.
13. The golden table is generated by a `main` class in test sources (`MathGoldenTableGenerator`), not a disabled test.
14. The head-expression flag (no block in `if`/`while` conditions) is cleared inside parentheses, call arguments,
    interpolation parts and blocks, as LANGUAGE.md 16 restricts only the outer level; `ParserTest` covers
    `if s == "${ {1} }" {`.
15. Added tests: E0216 "a function" (`functions/assignToFunction`); `syntax/forTwoVariables` (E0102);
    `syntax/forMissingIn` (E0102); `syntax/parameterWithoutType` (E0102); `interpolation/interpolationPieceTooLong`
    is Java-only (64 KiB) in `CompilerLimitsTest`; `constants/erroneousConstantUsesAreSilent`;
    `loops/whileConditionFaultsAtRunTime` (`while 1 / 0 == 0`, trap); `CompilerLimitsTest` cases for too many functions
    for the pool, thousands of errors and thousands of warnings; `EmitterTest` cases for the expression-level dead code
    of design 9.3.
16. After E0235, the budget is exhausted: later constants whose folding needs it get the error type silently (one
    E0235 per compilation); folding that needs no string work continues.
17. Interpolation drops empty text pieces; a string with a single remaining part lowers to that part's text form
    (`"${s}"` is `s`, `"${x}"` is `TextForms.of(x)`), so no one-argument `interpolate` is needed.
18. Chained ranges (`0..1..2`) report E0109 (table), not E0103.
19. `1.isNaN()` lexes as a malformed number (E0007; see amendment 39); `numbers/isNaNOnInteger` uses a variable, and LANGUAGE.md
    6.7 notes that a member of a number literal needs parentheses.
20. `RuntimeWarmUpTest` also exercises the `String` instance members on Latin-1 and UTF-16 receivers, and asserts that
    no support class has a `<clinit>` (by reading its class file).
21. E0238 (table) for an overloaded built-in called with argument types none of its forms takes; E0210 stays for
    single-form built-ins. Script `math/absOfBool` (E0238) in step 8.
22. Step 10 also fixes DESIGN.md 1.1 (`script-benchmarks/`) and the DIAGNOSTICS.md introduction (`render()`).
23. Code the lowering synthesises for a `for` (guard, step, hidden local) is attributed to the line of the `for` header.
24. Carets: one per code point of the span, matching the padding.
25. A `CALL_DEPTH_EXCEEDED` trap copies its cause's stack trace (`setStackTrace`), so the `ScriptTrap` Javadoc's
    statement that its Java stack trace holds the script frames stays true.
26. Design 9.3's dead-code example corrected (amended there): `print(if c { return 1; 0 } else { return 2; 0 })`; a
    trailing expression after a non-completing statement gets W0002 and is dropped by lowering.
27. Symbols (`LocalVariable`, `FunctionSymbol`, `ConstantSymbol`) are final classes with identity equality, not
    records, so two locals never collide as map keys.
28. `ModuleSizeCheck` runs on the lowered tree, after lowering; its 16-bytes-per-node bound is rechecked against the
    largest M1 node emissions (string ordering, inline `isNaN`, `interpolate` with an array) and raised if any exceeds
    it, with a unit test that compares the estimate with the real size of a class built from one node of each kind.

## Amendments from the plan review, round 2

These also take precedence over the steps. Design 8.4 was amended with amendment 29.

29. **Stack probes run in child JVMs** (amendment 1 revised). The reviewer showed that a `StackOverflowError` during
    the first `String.format` of a process can leave the JDK's locale provider unusable for the rest of that JVM. So:
    every small-stack case (the deepest accepted program, the rejected far-beyond-limit inputs, and the stack probe)
    runs in its own child JVM, one attempt per process, started as in amendment 5 and reporting by exit code. The
    accepted cases must pass with headroom: everything compiles at 384 KiB, and the test asserts 512 KiB. The parser
    records E0105 without formatting at depth (diagnostics store their code and arguments; the message is formatted
    when the `Diagnostic` is built, after parsing), and `Compiler` formats each `DiagnosticCode` message once on first
    use at normal depth, so no first-time class initialisation happens at the deepest point. The measured figures (this
    machine is Linux aarch64; CI is Linux x64) go in `benchmarks.md`. Design 8.4's "half the JVM's default" is
    corrected: the default thread stack is 1 MiB on Linux x64 and about 2 MiB on Linux aarch64.
30. **E0109 script test** (step 3): `loops/rangesChained.script` (`for i in 0..1..2 {}`).
31. `names/laterNamespace` moves to step 6; `MemberResolver` reports E0237 before E0230.
32. **`else if` chain test** (step 2): a 5,000-arm chain gets exactly E0209 with no stack overflow; a 400-arm chain
    compiles and runs.
33. **Folding grows with the operators** (steps 6 and 8). Step 6 extends `ConstantFolder` to bitwise operators,
    shifts, `~`, string ordering (budget-charged by both lengths) and conversions, and adds `constants/constantBitwise`,
    `constantConversion`, `constantStringOrdering` and `constantFromBuiltInConstants` (`i32.max`, `f32.epsilon`);
    step 8 adds `math.pi`/`math.tau` to it with a case in `constantFromBuiltInConstants`. Each step extends
    `constantMatchesRuntime` with its operators.
34. **No cascades from broken declarations** (steps 2, 4, 5). Once the name of a `let`, `var`, `const` or `fn` has
    parsed, the declaration is kept even if the rest fails: an `ErrorExpression` initialiser, or error-typed parameters
    and return type for a function whose header breaks. The name is declared with the error type, so uses report
    nothing more. Scripts `diagnostics/noCascadeFromBrokenDeclaration` (step 2) and
    `noCascadeFromBrokenFunctionHeader` (step 4).
35. **Messages for token kinds without fixed text.** E0101 and E0102 describe them in words: `an identifier`, `a
    number`, `a string`, `the end of the file`, `the end of an interpolation` (`expected an identifier, found 'var'`;
    `expected an expression, found the end of an interpolation` for `"${}"`). `Parser.reportExpected` uses a
    description per `TokenKind` instead of `kind.name()`. As implemented, the found token is named by
    `TokenKind.describe()` instead (`found identifier 'print'`, `found end of file`), and `"${}"` reports `found '}'`
    (implementation amendment 15).

Minor amendments:

36. Step 8: `math/mixedArgumentTypes` is E0238 (overloaded `min`); `math/singleFormWrongType` is E0210 (`math.sqrt(1)`).
37. The pattern `switch`es are split into sealed sub-families from step 2 (syntax: `Literal`, `Operation`,
    `ControlExpression`, `Reference`; bound tree likewise), so no `switch` exceeds about eight cases; the extra frame
    per level is counted in amendment 29's measurement.
38. W0001 applies to any local, loop variable or block constant in a function that shadows one of its parameters,
    at any block depth; `functions/parameterShadowedInNestedBlock`.
39. `1.isNaN()` lexes as the malformed number `1.isNaN` (E0007); amendment 19's text is corrected accordingly.
40. The rule that an `if`/`while` condition cannot start a block expression without parentheses is recorded in
    design.md 5 now and in LANGUAGE.md 7 and 16 in step 10.
41. Amendment 3's list adds `LexerTest.invalidStringContentIsReportedOnceAndTheStringStillEnds` (step 7) and the
    structural updates of `ParserTest`, `CheckerTest` and `EmitterTest` when `BoundModule` and `ModuleSyntax` change
    (step 4), plus `SyntaxPrinter` cases in every step that adds syntax.
42. After E0105 the parser skips the over-deep construct by counting brackets iteratively; the 10,000-nested-blocks
    test asserts exactly one diagnostic.
43. The overflow probe's depth search doubles until the first overflow, then retries ten depths just below it, so the
    helpers run near the edge.
44. `MathGoldenTableGenerator` writes its file with `Files.writeString`, never `System.out`.
45. Unit values: E0205 stays for `print(f())`; a unit argument to a function, an operand of an operator, an
    initialiser or an interpolation part reports E0213; `f() == f()` reports E0213 for the left operand only.
    Scripts `functions/unitArgument`, `operators/unitOperand`.
46. E0223 vs E0206: expression statements are checked for E0206 in a second walk after reachability of the body's end
    is known; the trailing `if` at a function's reachable end is skipped there.
47. Stale step text updated to match the amendments (256 KiB, the enum, the print files, E0224, W0003 count).
48. Added tests: `variables/localShadowsConstant`, `variables/compoundAssignmentStringAndFloat`, and `EmitterTest`
    line entries for `return`, loop conditions and loop steps.

## Amendments during implementation

These points differ from the steps and amendments above. Each was found while implementing.

1. **Deferred formatting** (step 1, amendment 29): `DiagnosticBag` stores each report's code, span and arguments and
   formats the message only when the diagnostics are read. No JDK formatting class is then first initialised deep
   in the compiler's recursion, so the "warm up formatting" part of amendment 29 is not needed.
2. **E0231 and E0224** (step 2): E0231 (a type or a namespace used as a value) arrives with the names of step 2
   rather than in step 6. The E0224 message already mentions `const`, so it does not change in step 5.
3. **Streams in recursive stages** (step 2): each stage that recurses over the tree uses plain loops. Streams and
   `forEach` added enough frames per level that nested `if` statements at the limit needed 386 KiB of stack, more than
   the 384 KiB the plan allows. With loops, the deepest accepted programs need at most 276 KiB on Linux x64.
4. **Else-if chain size** (step 2): `ModuleSizeCheck` budgets 16 bytes per node, so a chain of 200 arms that each call
   `print` compiles, but 400 such arms already exceed the per-statement budget. `CompilerLimitsTest` uses 200 arms for
   the case that compiles and 5,000 arms for E0209.
5. **Constants** (step 5): a use of a constant becomes a literal node of the bound tree, not a separate
   `ConstantValue` node, so later stages need no extra case.
6. **Unexpected statement start** (step 2): a statement starting with a token no statement can start with is skipped
   up to its end, so that `match x;` gives one error.
7. **Reachability** (step 3): there is no separate `Reachability` class. The statement binder computes each bound
   statement's `completesNormally()` as it binds it, tracks whether the code being bound can be reached in
   `BindingContext` (so a `break` counts only when reachable), and reports W0002 through `UnreachableWarning`, once per
   block or module. `ReachabilityTest` tests all of it.
8. **Stack figures** (amendment 29, after step 3): with `for` added, the deepest accepted programs need at most 284 KiB
   (a value block nested 253 times), measured with the probe on Linux x64; `CompilerStackTest` covers `for` as well.
9. **Abandoned function bodies** (step 4): when E0105 abandons a function's body, the function is still declared,
   broken (empty body, unknown signature), as one whose header is broken, so its calls report nothing more.
   `FunctionDeclaration.brokenHeader` is named `broken`. `CompilerStackTest` also nests the mixed program in a
   function; the stack figures of amendment 8 are unchanged (at most 284 KiB).
10. **Trailing values and E0223** (step 4, amendment 46): E0223 is reported when a value-returning function can reach
    the end of its body and the body ends with a value, directly or in the blocks of a final `if` or block; the
    E0206 checks of those trailing values are deferred until this is known.
11. **Constant binding** (step 5): `ConstantBinder` declares every top-level constant, then folds them in source order,
    after function headers and before any body or statement; diagnostics therefore come function headers first, then
    constants, then the rest. A constant declaration binds to an empty block statement (no code). Top-level code may
    use a top-level constant only from the end of its declaration (`const c = c + 1;` is E0225). E0233 is reported at
    the dividing operator, E0226 and E0010 at the initialiser, E0235 at the constant's name. The folder caches the
    modified UTF-8 length of each string it sees, so measuring a constant's string costs its length once.
12. **Stack figures** (after step 5): folding adds frames per nesting level; the deepest constant initialiser (254
    nested additions) needs 315 KiB, the most of any program, still within the 384 KiB of amendment 29.
    `CompilerStackTest` covers it.
13. **Member access and conversions** (step 6): `ExpressionBinder` dispatches a call by callee: a member access goes to
    `MemberResolver`, a name to a module function, `print` or a conversion, anything else to E0208. Calling a constant
    of a type (`i32.max()`) is E0208, like calling any `i32` value. A member access on a later namespace
    (`random.nextI32(6)`) is reported once, as E0237, before any member lookup.
14. **Stack figures** (after step 6): the deepest constant initialiser (254 nested additions) now needs 323 KiB, still
    the most of any program; 253 nested conversions need 315 KiB, and 253 chained member accesses, which are always
    rejected in M1 (no member returns a value with members), are bound within 280 KiB. `CompilerStackTest` covers
    nested conversions in a statement and in a constant.
15. **Interpolation tokens** (step 7): the lexer keeps its open interpolations on a stack, not in recursion, so deep
    nesting costs no lexer stack. Diagnostics name a `STRING_MIDDLE` or `STRING_END` token by the `}` it starts with
    (`"${}"` is "expected an expression, found '}'"). E0011 spans from the innermost open `${` to the end of the line;
    an unterminated string inside an interpolation is reported once, as E0002, and closes the open interpolations.
    `Token.isUnterminatedString` covers both bad tokens, so parser recovery resumes on the next line after either.
16. **Interpolation helpers** (step 7): `Strings.interpolate` of three and four texts chains `concat`: Java's `+`
    compiles to an `invokedynamic` (design 4 rules it out of support classes, and `RuntimeWarmUpTest` checks it),
    and Error Prone rejects the equivalent `StringBuilder` chain. The `String[]` form joins into a buffer of the
    exact length. Lowering drops empty pieces, and an interpolation left with a single text (`"${s}"`) becomes that
    text. `ModuleSizeCheckTest` checks the 16-bytes-per-node estimate against the largest emissions (amendment 28);
    the largest node, a string ordering, emits eleven bytes.
17. **Stack figures** (after step 7): 254 nested interpolations need 276 KiB, in a statement or a constant; the
    maximum is still the constant initialiser of 254 nested additions, 323 KiB. `CompilerStackTest` covers nested
    interpolations.
18. **Math library** (step 8): the forms of the `math` functions are listed once, as `CompilerRuntime.MATH_FUNCTIONS`
    (the allowlist), and `BuiltinTable` derives the `BuiltinFunction` forms from their descriptors. Diagnostics name a
    namespace function qualified (`'math.sqrt' expects 1 argument`, `no form of 'math.min' accepts ('i32', 'f32')`).
    `math.pi()` is E0208, like calling any `f32` value. `MathPrecisionTest` checks faithfulness as "one of the two
    `float` values around the exact result", an infinity counting as the value beyond `f32.max`, so a result whose
    exact value lies between `f32.max` and the rounding threshold may be either; a meta-test checks that two ulps off
    fails. `MathGoldenTest` holds 396 calls of the `f32` forms; its generator is a test method enabled only by the
    system property `math.golden.output`.
19. **Benchmarks** (step 9): the exported script functions are called through `MethodHandleProxies` interfaces (a
    benchmark method cannot declare `throws Throwable` under Checkstyle), so `CallOverheadBenchmark` adds a Java
    method called through the same kind of proxy as the fair baseline. `benchmarks.md` also holds the stack figures
    (amendment 1) and records that `StrictMath.sin` allocates 32 bytes per call, for M8's allocation budget.
20. **No `invokedynamic` in support classes** (step 10): the promised check is `RuntimeWarmUpTest`'s
    `noSupportClassUsesInvokedynamic`; it found the string `+` of amendment 16 and the one in the error message of
    `Linkage.entry` (M0), both now `concat`. The benchmark POM sets `detectOfflineLinks` to false: javadoc would link
    the unnamed benchmark package to the script module's apidocs and warn that it mixes named and unnamed modules.
21. **Expressions that cannot complete normally** (implementation review, round 1, blocker): a declaration whose
    initialiser always returns (`let v = { return 1; 2 };`) gave a class the JVM rejected (`ClassFormatError`: the
    dead store was patched away, so `max_locals` did not cover the variable's `LocalVariableTable` entry), and the
    patched dead code's `athrow` frame named `Throwable`, which the sandbox audit rejects. Design 4 and 9.3 now say
    that a statement does not complete normally when an expression it always evaluates cannot
    (`semantics.ExpressionCompletion`), and lowering removes every instruction after such an expression
    (`lowering.Completion`), so no dead code reaches the emitter. A consequence visible to scripts: the statements
    after such a statement get W0002, and a function whose last statement cannot complete this way needs no final
    `return`. Scripts: `functions/variableInitialisedByAReturningBlock`, `variableInitialisedByAnEndlessLoop`,
    `ifExpressionWhoseBranchesReturn`, `valueThatCannotCompleteNeedsNoReturn`, `valueThatCannotCompleteInManyPositions`.
22. **Warm-up coverage** (implementation review, round 1, blocker): the warm-up ran `sin`, `cos` and `tan` on small
    angles only, so a script could make the first large-angle call, which initialises `FdLibm$RemPio2` and
    `FdLibm$KernelRemPio2`, at the edge of the stack, leaving those classes, and `StrictMath.sin` of large angles,
    broken for the whole process. The warm-up now also runs them on `2^30`. `WarmUpCoverageTest` starts a child JVM
    with `-Xlog:class+init` (`ClassInitialisationProbe`) and fails if any support method, called with extreme
    arguments after the warm-up, initialises a class; it failed on exactly these two classes before the fix.
    `OverflowProbe` now runs the M1 helpers too and searches the deepest depth that reaches them, then runs every depth
    around it.
23. **Implementation review, round 2** (two should-fix, three minor findings):
    - *Generated-code linkage.* The first `ldc` of the VM's services in a script class resolves a dynamic constant
      through `Linkage.entry`, which links method handles and spins `LambdaForm` classes; the warm-up never did, so a
      script's first `print` could initialise them deep in a recursion. `RuntimeWarmUp` now also compiles a tiny module
      that prints, calls a function and traps in it, and runs it in a unit of its own through `ModuleInstaller` (not
      through a `VmRuntime`, whose static initialiser runs the warm-up). `ClassInitialisationProbe` now compiles and
      installs a module before its `Start` marker and runs it between the markers (prints, calls, a division trap, an
      out-of-bounds `substring`, a stack overflow); before the fix it failed on four `LambdaForm` hidden classes,
      `Linkage` and `ScriptStackFrame` (no warm-up trap had script frames).
    - *Overflow probe.* `OverflowProbe`'s first call ran every helper shallowly, so it could not find a warm-up gap. Its
      `probe` function now takes a flag: it finds the edge with calls that skip the helpers (doubling, then binary
      search), then runs the helpers from 16 depths above the edge downward, one depth at a time, so the first call
      to reach them runs them at the edge. `StackOverflowRecoveryTest` starts the child JVM with `-Xint`: with the JIT,
      compilation and deoptimisation moved the edge between the search and the calls (the probe took a minute or
      failed); interpreted, it takes about half a second. With `RuntimeWarmUp.LARGE_ANGLE` set to `0.5f`, the probe
      still passes: `FdLibm$RemPio2` is first initialised by the call that completes, right after one that overflowed,
      because an earlier helper needs more stack than the large-angle path, so every call with less room overflows
      before it reaches `sin`. A probe calling only `math.sin(100000000.0)` passes too: no overflow lands inside that
      class initialisation. The overflow test therefore checks recovery; `WarmUpCoverageTest` is the check that
      catches a warm-up gap (it fails on `FdLibm$RemPio2` with that setting).
    - *Dead code.* The emitter sets `ClassFile.DeadCodeOption.KEEP_DEAD_CODE`, with which the Class-File API refuses
      to compute a stack map frame for dead code (an `IllegalArgumentException`, the type it also uses for JVM
      limits); `ModuleClassEmitter.emit` rethrows it as an `IllegalStateException` (an internal error), so dead code
      lowering leaves is never reported as a module too large. `EmitterTest` emits an unlowered module to check it.
    - *Lowering invariant.* `LoweringInvariantTest` walks the lowered trees of 32 programs with values that cannot
      complete in many positions and checks `Completion`'s invariant against the checker's full analysis
      (`ExpressionCompletion`).
    - *`Completion.sequence`* requires an operand that cannot complete, and throws `IllegalStateException` otherwise.
