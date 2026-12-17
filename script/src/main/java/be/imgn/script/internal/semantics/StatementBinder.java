package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.Block;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.Statement;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds statements and blocks, declares local variables, and computes whether each statement completes normally
/// (design 4).
final class StatementBinder {

    /// The name of the hidden counter of a range loop whose variable is `_`.
    private static final String HIDDEN_COUNTER_NAME = "index";

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final AssignmentBinder assignments;
    private final ConstantBinder constants;
    private final ModuleVariableBinder moduleVariables;
    private final IfConditionBinder conditions;

    /// While the body of a function that returns a value is bound: the breaches of the statement rule by the
    /// expressions at the end of the body, unused values (E0206) and discarded results (E0248). They are reported
    /// only if the end of the body cannot be reached; otherwise the function gets the one error that says to use
    /// `return` (design 4).
    private @Nullable List<StatementRule.Violation> deferredUnused;

    /// Whether the statement being bound ends the body of a function that returns a value: the body's trailing
    /// expression, or, through blocks, `if`s and `match`es used as statements, the trailing expression of one of
    /// their blocks or the body of one of their arms.
    private boolean inTrailingChain;

    /// Whether the body of a `for var` loop is being bound, where a `wait` is not allowed (milestone 10
    /// design 2.4).
    private boolean inForVar;

    StatementBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.assignments = new AssignmentBinder(context, expressions);
        this.constants = new ConstantBinder(context, expressions);
        this.moduleVariables = new ModuleVariableBinder(context, expressions);
        this.conditions = new IfConditionBinder(context, expressions);
    }

    IfConditionBinder conditions() {
        return conditions;
    }

    ModuleVariableBinder moduleVariables() {
        return moduleVariables;
    }

    ConstantBinder constants() {
        return constants;
    }

    /// Binds `statement`, which binds to one statement: any but a `wait` whose result is taken or discarded,
    /// which only a block holds ([#bindInto]).
    BoundStatement bind(Statement statement) {
        var statements = new ArrayList<BoundStatement>(1);
        bindInto(statement, statements);
        if (statements.size() != 1) {
            throw new IllegalStateException("not a statement that binds to one: " + statement);
        }
        return statements.getFirst();
    }

    /// Binds `statement` into `statements`: one statement, or, for a `wait f(args)` (milestone 10 design 2.3), its
    /// `wait`, then the statement that takes or discards the result of the child it joins.
    private void bindInto(Statement statement, List<BoundStatement> statements) {
        switch (statement) {
            case Statement.WaitStatement wait -> expressions.coroutines().bindWait(wait, inForVar, statements);
            case Statement.VariableDeclaration declaration
            when !context.isAtTopLevel() && CoroutineBinder.waitIn(declaration.initializer()) != null ->
                bindResultDeclaration(declaration, statements);
            case Statement.Assignment assignment
            when CoroutineBinder.waitIn(assignment.value()) != null ->
                assignments.bindResult(assignment, inForVar, statements);
            default -> statements.add(bindOne(statement));
        }
    }

    private BoundStatement bindOne(Statement statement) {
        return switch (statement) {
            case Statement.ExpressionStatement _, Statement.DiscardStatement _ -> bindDiscarding(statement);
            case Statement.VariableDeclaration declaration -> bindVariableDeclaration(declaration);
            case Statement.ConstantDeclaration declaration -> bindConstantDeclaration(declaration);
            case Statement.Assignment assignment -> assignments.bind(assignment);
            case Statement.IfStatement ifStatement -> bindIfStatement(ifStatement.ifExpression());
            case Statement.MatchStatement matchStatement ->
                expressions.matches().bindStatement(matchStatement.match());
            case Statement.WhileStatement whileStatement -> bindWhile(whileStatement);
            case Statement.ForStatement forStatement -> bindFor(forStatement);
            case Statement.WaitStatement _, Statement.WaitUntilStatement _ -> bindWaitUntil(statement);
            case Statement.BlockStatement block -> new BoundStatement.BlockStatement(bindStatementBlock(block.block()));
            case Statement.BreakStatement _, Statement.ContinueStatement _, Statement.ReturnStatement _ ->
                bindJump(statement);
        };
    }

    /// Binds `statement`, a `wait until` (milestone 10 design 2.3), where it stands; the other forms of `wait`
    /// bind into a block ([#bindInto]).
    private BoundStatement bindWaitUntil(Statement statement) {
        if (!(statement instanceof Statement.WaitUntilStatement wait)) {
            throw new IllegalArgumentException("not a wait until: " + statement);
        }
        return expressions.coroutines().bindWaitUntil(wait, inForVar);
    }

    /// Binds the declaration of a constant: a top-level one was bound before any statement.
    private BoundStatement bindConstantDeclaration(Statement.ConstantDeclaration declaration) {
        return context.isAtTopLevel() ? ConstantBinder.noCode(declaration) : constants.bindInBlock(declaration);
    }

    /// Binds `statement`, which discards a value: an expression statement, under the statement rule, or `let _ =
    /// value;` (milestone 4 design 3.3), which discards any value, so that neither E0206 nor E0248 applies to it.
    private BoundStatement bindDiscarding(Statement statement) {
        return switch (statement) {
            case Statement.DiscardStatement discard ->
                new BoundStatement.Discard(expressions.bindValue(discard.value()), discard.span());
            case Statement.ExpressionStatement expressionStatement ->
                bindExpressionStatement(expressionStatement.expression());
            default -> throw new IllegalArgumentException("not a statement that discards a value: " + statement);
        };
    }

    /// Binds the expression body of a lambda without a result (milestone 6 design 1.2 rule 2) as an expression
    /// statement: the lambda's own code, where nothing of the body around it is deferred.
    BoundStatement bindLambdaStatement(Expression body) {
        var enclosingDeferred = deferredUnused;
        var enclosingChain = inTrailingChain;
        deferredUnused = null;
        inTrailingChain = false;
        try {
            return bindExpressionStatement(body);
        } finally {
            deferredUnused = enclosingDeferred;
            inTrailingChain = enclosingChain;
        }
    }

    /// Binds an expression whose value, if any, is discarded: a call, or a block, `if` or `match` bound as a
    /// statement. Any other expression is reported as unused (design 5.5), and a call of a `Result` as discarding
    /// it ([StatementRule]).
    BoundStatement bindExpressionStatement(Expression expression) {
        var inner = ExpressionBinder.withoutParentheses(expression);
        if (inner instanceof Expression.BlockExpression block) {
            return new BoundStatement.BlockStatement(bindStatementBlock(block.block()));
        }
        if (inner instanceof Expression.IfExpression ifExpression) {
            return bindIfStatement(ifExpression);
        }
        if (inner instanceof Expression.MatchExpression match) {
            return expressions.matches().bindStatement(match);
        }
        var bound = expressions.bind(expression);
        if (JavaConversionForm.argumentFormOf(bound) != null) {
            // An argument form gives a value only to Java (milestone 3 design 4.5): discarding it is misplacing it.
            bound = context.requireValue(bound);
        }
        var deferred = deferredUnused;
        var violation = StatementRule.check(bound);
        if (violation != null && inTrailingChain && deferred != null) {
            deferred.add(violation);
        } else if (violation != null) {
            violation.report(context);
        }
        return new BoundStatement.ExpressionStatement(bound, expression.span());
    }

    /// Binds a block used as a statement: its trailing expression, if any, is bound as an expression statement.
    BoundBlock bindStatementBlock(Block block) {
        return bindBlock(block, false, null);
    }

    /// Binds a block used as a value: its trailing expression, if any, is its value.
    BoundBlock bindValueBlock(Block block) {
        return bindBlock(block, true, null);
    }

    /// Binds a block used as a value where a value of type `expected` is expected, if not `null`: its trailing
    /// expression, if any, is its value, bound with that expected type (milestone 4 design 3.4).
    BoundBlock bindValueBlock(Block block, @Nullable Type expected) {
        return bindBlock(block, true, expected);
    }

    /// Binds the body of a function. For a function that returns a value, the expressions that end the body and would
    /// be unused are returned rather than reported, for [FunctionBinder] to decide. A lambda's block body is one
    /// too, bound inside the body around it, whose state is restored afterwards.
    FunctionBody bindFunctionBody(Block body, boolean returnsValue) {
        var enclosingDeferred = deferredUnused;
        var enclosingChain = inTrailingChain;
        var deferred = new ArrayList<StatementRule.Violation>();
        deferredUnused = returnsValue ? deferred : null;
        inTrailingChain = returnsValue;
        try {
            return new FunctionBody(bindStatementBlock(body), deferred);
        } finally {
            deferredUnused = enclosingDeferred;
            inTrailingChain = enclosingChain;
        }
    }

    private BoundBlock bindBlock(Block block, boolean asValue, @Nullable Type expected) {
        context.enterScope();
        var entryReachable = context.reachable();
        var enclosingChain = inTrailingChain;
        var trailingChain = inTrailingChain && !asValue;
        inTrailingChain = false;
        try {
            var statements = new ArrayList<BoundStatement>();
            var completesNormally = true;
            var unreachableWarning = new UnreachableWarning(context);
            for (var statement : block.statements()) {
                unreachableWarning.check(entryReachable && !completesNormally, statement.span());
                var first = statements.size();
                bindInto(statement, statements);
                for (var index = first; index < statements.size(); index++) {
                    completesNormally &= statements.get(index).completesNormally();
                }
                context.setReachable(entryReachable && completesNormally);
            }
            BoundExpression value = null;
            var trailing = block.trailingExpression();
            if (trailing != null) {
                unreachableWarning.check(entryReachable && !completesNormally, trailing.span());
            }
            if (trailing != null && asValue) {
                value = expressions.bind(trailing, expected);
                completesNormally &= ExpressionCompletion.completesNormally(value);
            } else if (trailing != null) {
                inTrailingChain = trailingChain;
                var bound = bindExpressionStatement(trailing);
                statements.add(bound);
                completesNormally &= bound.completesNormally();
            }
            return new BoundBlock(statements, value, completesNormally, block.span());
        } finally {
            inTrailingChain = enclosingChain;
            context.setReachable(entryReachable);
            context.exitScope();
        }
    }

    /// Binds `let` or `var`: at the top level of a module, the declaration of a module variable; elsewhere, a local
    /// variable, declared after its initialiser is bound, so that `let x = x + 1;` reads an outer `x`.
    private BoundStatement bindVariableDeclaration(Statement.VariableDeclaration declaration) {
        if (context.isAtTopLevel()) {
            return moduleVariables.bind(declaration);
        }
        var initializer = expressions.bindInitializer(declaration.initializer(), declaration.type());
        return declareLocal(declaration, initializer);
    }

    /// Binds `let x = wait f(args);` or its `var` form (milestone 10 design 2.3) into `statements`: the `wait`,
    /// then the declaration of the local, whose initialiser is the result of the child it joined.
    private void bindResultDeclaration(Statement.VariableDeclaration declaration, List<BoundStatement> statements) {
        var wait = requireNonNull(CoroutineBinder.waitIn(declaration.initializer()));
        var join = expressions.coroutines().bindResultWait(wait, inForVar);
        BoundExpression value = join == null ? new BoundExpression.ErrorExpression(wait.span()) : join.result();
        if (join != null) {
            statements.add(join.suspension());
        }
        var annotation = declaration.type();
        var initializer = annotation == null
                ? typedValue(context.requireValue(value))
                : typedValue(context.resolveType(annotation), value);
        statements.add(declareLocal(declaration, initializer));
    }

    private static ExpressionBinder.TypedInitializer typedValue(BoundExpression value) {
        return new ExpressionBinder.TypedInitializer(value.type(), value);
    }

    private ExpressionBinder.TypedInitializer typedValue(Type type, BoundExpression value) {
        return new ExpressionBinder.TypedInitializer(type, context.requireType(value, type));
    }

    /// Declares the local `declaration` declares, of the type of `initializer`, after its initialiser was bound.
    private BoundStatement declareLocal(
            Statement.VariableDeclaration declaration, ExpressionBinder.TypedInitializer initializer) {
        var kind = declaration.mutable() ? LocalKind.VAR : LocalKind.LET;
        var variable = new LocalVariable(declaration.name(), initializer.type(), kind, declaration.nameSpan());
        if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
            context.declare(variable, declaration.nameSpan());
        }
        return new BoundStatement.VariableDeclaration(variable, initializer.value(), declaration.span());
    }

    /// Binds an `if` statement. The blocks after a condition that cannot complete normally are unreachable, so that a
    /// `break` in them does not make its loop complete.
    private BoundStatement bindIfStatement(Expression.IfExpression ifExpression) {
        var reachable = context.reachable();
        try {
            var arms = new ArrayList<BoundIfArm>();
            for (var arm : ifExpression.arms()) {
                var condition = conditions.bind(arm.condition());
                if (!ExpressionCompletion.completesNormally(condition.head())) {
                    context.setReachable(false);
                }
                arms.add(new BoundIfArm(
                        condition, conditions.bindBlock(condition, arm.block(), this::bindStatementBlock)));
            }
            var elseSyntax = ifExpression.elseBlock();
            var elseBlock = elseSyntax == null ? null : bindStatementBlock(elseSyntax);
            var completesNormally = ExpressionCompletion.ifCompletesNormally(arms, elseBlock);
            return new BoundStatement.If(arms, elseBlock, completesNormally, ifExpression.span());
        } finally {
            context.setReachable(reachable);
        }
    }

    private BoundStatement bindWhile(Statement.WhileStatement whileStatement) {
        var condition = context.requireType(expressions.bindValue(whileStatement.condition()), BuiltinType.BOOL);
        // Folding a condition reports nothing: a condition that cannot be folded is simply not constant (design 3.2).
        var constantTrue = context.folder().fold(condition) instanceof ConstantFolder.Value(Boolean value) && value;
        var target = new LoopTarget();
        var reachable = context.reachable();
        var conditionCompletes = ExpressionCompletion.completesNormally(condition);
        context.enterLoop(target);
        context.setReachable(reachable && conditionCompletes);
        try {
            var body = bindStatementBlock(whileStatement.body());
            var completesNormally = conditionCompletes && (!constantTrue || target.hasReachableBreak());
            return new BoundStatement.While(
                    target, condition, body, constantTrue, completesNormally, whileStatement.span());
        } finally {
            context.setReachable(reachable);
            context.exitLoop();
        }
    }

    /// Binds a `for` loop over a range or over an array, a list or a map (milestone 5 design 1.5). A loop over any
    /// other value is E0228, and an erroneous statement once its body is bound. A `for var` loop needs its
    /// collection to be a place (E0284, E0216), and its element variable is an alias; `var` before the index is
    /// E0287, and so is a loop over a map without its key variable. The index variable of a map loop is its key.
    /// In a coroutine, the element and key variables of a loop without `var` whose body can suspend own what they
    /// hold (milestone 10 design 4.3), since they live in its frame across suspensions; a `wait` in the body of a
    /// `for var` loop is E0313.
    private BoundStatement bindFor(Statement.ForStatement forStatement) {
        var iterable = forStatement.iterable();
        if (ExpressionBinder.withoutParentheses(iterable) instanceof Expression.RangeExpression range) {
            return bindRangeFor(forStatement, range);
        }
        var indexName = forStatement.index();
        rejectAliasIndex(indexName);
        var collection = expressions.bindValue(iterable);
        var collectionType = iteratedType(collection);
        var aliasing = forStatement.element().alias();
        var place = collectionType != null && aliasing
                ? expressions.collections().placeOf(collection, iterable, CollectionBinder.Change.forVar())
                : null;
        var elementType = collectionType == null ? BuiltinType.ERROR : collectionType.elementType();
        var mapWithoutKey = rejectMapWithoutKey(collectionType, forStatement);
        var elementKind = elementKindOf(forStatement);
        var index = indexVariable(indexName, collectionType, elementKind);
        var element = loopVariable(forStatement.element(), elementType, elementKind);
        bindAlias(element, place);
        var target = new LoopTarget();
        var headCompletes = ExpressionCompletion.completesNormally(collection);
        var body = bindCollectionLoopBody(forStatement, target, headCompletes, declared(index, element));
        var span = forStatement.span();
        if (collectionType == null || mapWithoutKey || (aliasing && place == null)) {
            return new BoundStatement.ExpressionStatement(new BoundExpression.ErrorExpression(span), span);
        }
        if (place == null) {
            LoopConflicts.report(collection, body, context);
        } else {
            LoopConflicts.reportForVar(place, element, body, context);
        }
        return new BoundStatement.CollectionFor(target, index, element, collection, place, body, span);
    }

    /// Returns the kind of the element variable of `forStatement`, a loop over a collection: an alias for a `for
    /// var` loop; in a coroutine, a variable that owns what it holds when the body can suspend (milestone 10 design
    /// 4.3), since it lives in the frame across suspensions; a plain loop variable otherwise.
    private LocalKind elementKindOf(Statement.ForStatement forStatement) {
        if (forStatement.element().alias()) {
            return LocalKind.ALIAS;
        }
        return expressions.coroutines().suspends(forStatement.body())
                ? LocalKind.HELD_LOOP_VARIABLE
                : LocalKind.LOOP_VARIABLE;
    }

    /// Returns the index variable named `indexName` of a loop over a collection of type `collectionType`, whose
    /// element variable is of the kind `elementKind`: a map's key, which is held as its element is.
    private static @Nullable LocalVariable indexVariable(
            Statement.@Nullable LoopName indexName, @Nullable CollectionType collectionType, LocalKind elementKind) {
        var type = collectionType == null ? BuiltinType.I32 : CollectionBinder.indexTypeOf(collectionType);
        var kind = collectionType instanceof MapType && elementKind == LocalKind.HELD_LOOP_VARIABLE
                ? LocalKind.HELD_LOOP_VARIABLE
                : LocalKind.LOOP_VARIABLE;
        return loopVariable(indexName, type, kind);
    }

    /// Binds the body of `forStatement`, a loop over a collection, whose variables are `declared`: in the body of
    /// a `for var` loop, a `wait` is E0313 (milestone 10 design 2.4).
    private BoundBlock bindCollectionLoopBody(
            Statement.ForStatement forStatement,
            LoopTarget target,
            boolean headCompletes,
            List<LocalVariable> declared) {
        var enclosingForVar = inForVar;
        inForVar = enclosingForVar || forStatement.element().alias();
        try {
            return bindLoopBody(forStatement, target, headCompletes, declared);
        } finally {
            inForVar = enclosingForVar;
        }
    }

    /// Records `element`, if it is the alias of a `for var` loop over `place`, so that the conflicts of the
    /// bodies of the loops nested in that loop are checked against the whole path of their aliases (E0289).
    private void bindAlias(@Nullable LocalVariable element, @Nullable ElementPlace place) {
        if (element != null && place != null) {
            context.bindAlias(element, place);
        }
    }

    /// Reports E0287 if `forStatement` iterates a map, of type `collectionType`, without a key variable, and returns
    /// whether it did.
    private boolean rejectMapWithoutKey(@Nullable CollectionType collectionType, Statement.ForStatement forStatement) {
        if (!(collectionType instanceof MapType) || forStatement.index() != null) {
            return false;
        }
        context.report(
                DiagnosticCode.WRONG_LOOP_VARIABLES,
                forStatement.element().span(),
                "a map is iterated with two variables: 'for key, value in map'");
        return true;
    }

    /// Reports E0287 if `index`, the index variable of a loop over a collection, is written with `var`.
    private void rejectAliasIndex(Statement.@Nullable LoopName index) {
        if (index != null && index.alias()) {
            context.report(
                    DiagnosticCode.WRONG_LOOP_VARIABLES,
                    index.span(),
                    "'var' applies to the element: write 'for i, var e in c'");
        }
    }

    /// Returns the type of `collection` if a loop can iterate it, an array, a list or a map; otherwise `null`, after
    /// reporting E0228 unless its type is erroneous.
    private @Nullable CollectionType iteratedType(BoundExpression collection) {
        if (collection.type() instanceof CollectionType type) {
            return type;
        }
        if (!collection.type().isError()) {
            context.report(
                    DiagnosticCode.NOT_ITERABLE,
                    collection.span(),
                    collection.type().displayName());
        }
        return null;
    }

    /// Binds `for i in a..b` or `a..=b`, whose bounds are `i32`s; a range has one loop variable (E0287), which `_`
    /// leaves hidden.
    private BoundStatement bindRangeFor(Statement.ForStatement forStatement, Expression.RangeExpression range) {
        var start = context.requireType(expressions.bindValue(range.start()), BuiltinType.I32);
        var end = context.requireType(expressions.bindValue(range.end()), BuiltinType.I32);
        var element = forStatement.element();
        var index = forStatement.index();
        if (index != null) {
            context.report(
                    DiagnosticCode.WRONG_LOOP_VARIABLES,
                    index.span().to(element.span()),
                    "a range has one loop variable");
        }
        if (element.alias()) {
            context.report(DiagnosticCode.WRONG_LOOP_VARIABLES, element.span(), "a range's variable cannot be 'var'");
        }
        var variable = loopVariable(element, BuiltinType.I32, LocalKind.LOOP_VARIABLE);
        var counter = variable == null
                ? new LocalVariable(HIDDEN_COUNTER_NAME, BuiltinType.I32, LocalKind.HIDDEN, element.span())
                : variable;
        var target = new LoopTarget();
        var boundsComplete =
                ExpressionCompletion.completesNormally(start) && ExpressionCompletion.completesNormally(end);
        var body = bindLoopBody(forStatement, target, boundsComplete, declared(variable, null));
        return new BoundStatement.For(target, counter, start, end, range.inclusive(), body, forStatement.span());
    }

    /// Binds the body of `forStatement`, a loop targeted by `target` that declares `variables`, reachable when the
    /// loop is and its head completes normally.
    private BoundBlock bindLoopBody(
            Statement.ForStatement forStatement,
            LoopTarget target,
            boolean headCompletes,
            List<LocalVariable> variables) {
        var reachable = context.reachable();
        context.enterScope();
        context.enterLoop(target);
        context.setReachable(reachable && headCompletes);
        try {
            for (var variable : variables) {
                if (context.checkDeclarable(variable.name(), variable.declarationSpan())) {
                    context.declare(variable, variable.declarationSpan());
                }
            }
            return bindStatementBlock(forStatement.body());
        } finally {
            context.setReachable(reachable);
            context.exitLoop();
            context.exitScope();
        }
    }

    /// Returns the loop variable of `kind` that `name` declares, of type `type`, or `null` for `_` or no name.
    private static @Nullable LocalVariable loopVariable(Statement.@Nullable LoopName name, Type type, LocalKind kind) {
        if (name == null) {
            return null;
        }
        var text = name.name();
        return text == null ? null : new LocalVariable(text, type, kind, name.span());
    }

    /// Returns those of `first` and `second` that are not `null`, in order.
    private static List<LocalVariable> declared(@Nullable LocalVariable first, @Nullable LocalVariable second) {
        var variables = new ArrayList<LocalVariable>();
        if (first != null) {
            variables.add(first);
        }
        if (second != null) {
            variables.add(second);
        }
        return variables;
    }

    /// Binds `return` ([#bindReturn(Statement.ReturnStatement)]), or `break` or `continue`: it targets the innermost
    /// loop, which it may not reach by leaving a block or `if` used as a value (design 5.4). A rejected jump is an
    /// erroneous statement, which makes its value block erroneous (`ExpressionBinder.valueType`); a rejected
    /// `break` still counts as a way out of its loop, so that the code after the loop is not reported unreachable
    /// as well.
    private BoundStatement bindJump(Statement jump) {
        if (jump instanceof Statement.ReturnStatement returnStatement) {
            return bindReturn(returnStatement);
        }
        var isBreak = jump instanceof Statement.BreakStatement;
        var keyword = isBreak ? "break" : "continue";
        var loop = context.innermostLoop();
        if (loop == null || context.jumpLeavesValue(loop)) {
            var code = loop == null ? DiagnosticCode.NOT_IN_LOOP : DiagnosticCode.JUMP_LEAVES_VALUE;
            context.report(code, jump.span(), keyword);
            if (loop != null && isBreak && context.reachable()) {
                loop.target().noteReachableBreak();
            }
            return new BoundStatement.ExpressionStatement(
                    new BoundExpression.ErrorExpression(jump.span()), jump.span());
        }
        var target = loop.target();
        if (isBreak) {
            if (context.reachable()) {
                target.noteReachableBreak();
            }
            return new BoundStatement.Break(target, jump.span());
        }
        if (context.reachable()) {
            target.noteReachableContinue();
        }
        return new BoundStatement.Continue(target, jump.span());
    }

    /// Binds `return`: only inside a function or a lambda, which it returns from, with a value exactly when that
    /// returns one (design 4, milestone 6 design 1.2 rule 3), which is expected to be of its return type
    /// (milestone 4 design 3.4).
    private BoundStatement bindReturn(Statement.ReturnStatement returnStatement) {
        var valueSyntax = returnStatement.value();
        var function = context.returnTarget();
        var expected = function == null ? null : function.returnType();
        var value = valueSyntax == null ? null : expressions.bindValue(valueSyntax, expected);
        if (function == null) {
            context.report(DiagnosticCode.RETURN_OUTSIDE_FUNCTION, returnStatement.span());
            return new BoundStatement.ExpressionStatement(
                    new BoundExpression.ErrorExpression(returnStatement.span()), returnStatement.span());
        }
        return new BoundStatement.Return(checkReturnValue(function, value, returnStatement), returnStatement.span());
    }

    private @Nullable BoundExpression checkReturnValue(
            FunctionSymbol function, @Nullable BoundExpression value, Statement.ReturnStatement returnStatement) {
        var returnType = function.returnType();
        if (returnType.isError()) {
            return value;
        }
        if (returnType == BuiltinType.UNIT) {
            if (value != null) {
                context.report(DiagnosticCode.RETURN_WITH_VALUE, value.span(), function.name());
            }
            return null;
        }
        if (value == null) {
            context.report(
                    DiagnosticCode.RETURN_WITHOUT_VALUE,
                    returnStatement.span(),
                    function.name(),
                    returnType.displayName());
            return new BoundExpression.ErrorExpression(returnStatement.span());
        }
        return context.requireType(value, returnType);
    }

    /// The bound body of a function, and the breaches of the statement rule by the expressions ending it (see
    /// [#bindFunctionBody(Block, boolean)]).
    record FunctionBody(BoundBlock block, List<StatementRule.Violation> unusedAtEnd) {}
}
