package be.imgn.script.internal.lowering;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.ExpressionCompletion;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.semantics.Operands;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Walks lowered trees for the invariant stated by [Completion]: in a block, nothing follows a statement that cannot
/// complete normally; and an expression that cannot complete normally is a block or an `if` at the top of an
/// expression tree (a statement's expression, a stored or returned value, a block's value), never an operand, an
/// argument or a condition. Completion is judged by the checker's full analysis ([ExpressionCompletion]), not by the
/// shallow [Completion#completes] that relies on the invariant. A [StackDepthWalker] checks that no needy node runs
/// on a stack that may not be empty (milestone 4 design 7.5, rule 8).
class LoweringInvariantTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "fn add(a: i32, b: i32) -> i32 { return a + b; } fn f() -> i32 { return add(1, { return 7; 2 }); }",
                "fn f() -> i32 { return { return 1; 2 }; }",
                "fn f() -> i32 { return -{ return 1; 2 } * 3; }",
                "fn f(c: bool) -> bool { return !{ return c; true }; }",
                "fn f() -> i32 { print(\"a${1}b${{ return 4; 2 }}c\"); return 0; }",
                "fn f() -> i32 { print(f32({ return 1; 2 })); return 0; }",
                "fn f() -> i32 { let s = \" a \"; print(s.substring(0, { return 1; 1 })); return 0; }",
                "fn f(c: bool) -> i32 { let r = c && { return 5; true }; print(r); return 6; }",
                "fn f(c: bool) -> i32 { let r = { return 5; true } || c; print(r); return 6; }",
                "fn f(c: bool) -> i32 { let r = c || { return 5; true } && c; print(r); return 6; }",
                "fn f() -> i32 { let x = 1 < { return 1; 2 } && true; print(x); return 0; }",
                "fn f(c: bool) -> bool { return c == { return true; false }; }",
                "fn f() -> i32 { while ({ return 1; true }) { print(1); } }",
                "fn f() -> i32 { for i in 0..({ return 2; 3 }) { print(i); } return 0; }",
                "fn f() -> i32 { for i in ({ return 2; 0 })..=3 { print(i); } return 0; }",
                "fn f() -> i32 { var n = 1; n += { return 3; 1 }; return n; }",
                "fn f(c: bool) -> i32 { if c { return 0; } else if ({ return 2; c }) { print(1); } else { } }",
                "fn f(c: bool) -> i32 { if ({ return 1; c }) { print(1); } }",
                "fn f(c: bool) -> i32 { print(if c { return 1; 0 } else { return 2; 0 }); return 3; }",
                "fn f(c: bool) -> i32 { let v = if c { 1 } else if ({ return 2; c }) { 3 } else { 4 }; return v; }",
                "fn f(c: bool) -> i32 { let v = if c { return 1; 0 } else { 2 }; return v; }",
                "fn f() -> i32 { let v = { let w = { return 1; 2 }; w }; return v; }",
                "fn f() -> i32 { while true { let v = { return 8; 1 }; break; } }",
                "fn f() { var s = \"\"; s = string({ return; 1 }); print(s); }",
                "fn f() { let v = 1 + { return; 2 }; let w = { let z = v; z }; print(w); }",
                "fn f() -> i32 { print({ while true { } 1 } + 2); }",
                "fn f() -> i32 { let v = { { return 1; } 2 }; return v; }",
                "fn f() -> i32 { let v = { while true { if 1 > 2 { break; } } 1 }; return v + { while true { } 2 }; }",
                "fn f(c: bool) -> i32 { let v = if c { 1 } else { while true { } 2 }; return v; }",
                "print(1); print(1 + { while true { } 2 }); print(3);",
                "if ({ while true { } true }) { print(1); } print(2);",
                "{ let v = { while true { } \"a\" }.length; print(v); }",
                "fn f(s: string?) -> i32 { if let t = ({ return 1; s }) { print(t); } return 2; }",
                "fn f(c: bool, s: string?) -> i32 { if c { return 0; } else if let _ = ({ return 1; s }) { } }",
                "fn f(s: string?) -> i32 { let v = if let t = ({ return 1; s }) { 2 } else { 3 }; return v; }",
                "fn f(s: string?) -> i32 { print(1 + if let t = s { return t.length; 0 } else { 2 }); return 3; }",
                "fn f(s: string?) -> i32 { if let t = s { return 1; } else { return 2; } }",
                "fn f(c: bool) -> i32 { let v = if c { 1 } else { return 2; }; return v; }",
                "fn f(c: bool) -> i32 { let v: i32 = { return 1; }; }",
                "fn f(c: bool) -> i32 { print(1 + if c { return 1; } else { 2 }); return 3; }",
                "struct P { x: i32, y: f32 } fn f(c: bool) -> P { let p = if c { P { x: 1, y: 2.0 } } else {"
                        + " return P { x: 0, y: 0.0 }; }; return p; }",
                "struct P { x: i32 } fn f(c: bool) -> P { let p: P = { return P { x: 1 }; }; }",
                "fn f(c: bool) -> i32 { let o = if c { Some(1) } else { return 0; };"
                        + " let w = Some({ return 2; }); return 3; }",
                "fn f(x: i32) -> i32 { return match ({ return 1; x }) { _ => 2 }; }",
                "fn f(x: i32) -> i32 { return match x { _ if { return 1; true } => 2, _ => 3 }; }",
                "fn f(x: i32) -> i32 { let v = match x { 0 => { return 1; } _ => 2 }; return v; }",
                "fn f(x: i32) -> i32 { match x { 0 => { return 1; } _ => { return 2; } } }",
                "fn f(x: i32) -> i32 { print(1 + match x { 0 => { return 1; } _ => 2 }); return 3; }",
                "fn f(x: i32) -> i32 { while true { match x { _ => { return 1; } 0 => { break; } } } return 2; }",
                "fn f(x: i32) -> i32 { match x { 1 if x > 0 => print(1), _ if { return 2; true } => print(3),"
                        + " _ => print(4) }"
                        + " return 4; }",
                "fn f(o: Option<i32>) -> i32 { let v = if let Some(n) = ({ return 1; o }) { n } else { 2 };"
                        + " return v; }",
                "struct P { x: i32, y: i32 } fn f(x: i32) -> P { let p = match x { 0 => P { x: 0, y: 0 },"
                        + " _ => { return P { x: 1, y: 1 }; } }; return p; }",
                "fn f(c: bool, o: Option<i32>) -> i32 { if c { return 0; } else if let Some(n) = o { return n; }"
                        + " else { return 2; } }",
                "struct M { c: i32 operator +(self, o: M) -> M { return o; } operator <(self, o: M) -> bool {"
                        + " return true; } operator -(self) -> M { return self; } } fn f(m: M) -> i32 {"
                        + " let a = m + { return 1; m }; let b = { return 2; m } > m; let c = m <= { return 3; m };"
                        + " let d = -{ return 4; m }; return 5; }",
                "struct M { c: i32 operator <(self, o: f32) -> bool { return true; } } fn f(m: M) -> i32 {"
                        + " print({ return 1; 2.0 } > m); print(2.0 <= { return 2; m }); print(m >= { return 3; 2.0 });"
                        + " return 4; }"
            })
    void nothingFollowsWhatCannotCompleteNormally(String text) {
        var walker = new InvariantWalker();
        var module = lower(text);

        for (var function : module.functions()) {
            walker.block(function.body());
        }
        walker.statements(module.statements());

        assertThat(walker.violations).isEmpty();
        assertThat(walker.statementsThatCannotComplete).isPositive();
        assertThat(stackViolations(module)).isEmpty();
    }

    /// Stores in Java fields (milestone 3 design 4.1) whose value cannot complete normally, plain and compound, of
    /// instance and static fields, through a receiver that compound assignment keeps in a hidden variable.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "fn f(box: Box) -> i32 { box.size = { return 3; 1 }; return 0; }",
                "fn f(box: Box) -> i32 { box.size += { return 3; 1 }; return 0; }",
                "fn f() -> i32 { Box.count *= { return 3; 1 }; return 0; }",
                "fn f(crate: Crate) -> i32 { crate.contents.size -= { return 3; 1 }; return 0; }"
            })
    void nothingFollowsAJavaFieldStoreThatCannotCompleteNormally(String text) {
        var walker = new InvariantWalker();
        var module = lower(text, MemberFixtures.scope());

        for (var function : module.functions()) {
            walker.block(function.body());
        }

        assertThat(walker.violations).isEmpty();
        assertThat(walker.statementsThatCannotComplete).isPositive();
        assertThat(stackViolations(module)).isEmpty();
    }

    /// Struct values (milestone 4 design 7.5) whose parts cannot complete normally: in constructions in and out of
    /// layout order, field reads, equalities, arguments, whole-value assignments and field stores, `if` and block
    /// values none of whose branches completes, returns, arguments of struct-returning calls, and the
    /// operations and text form of the built-in structs.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "fn f() -> i32 { let p = Point { x: { return 1; 2 }, y: 3 }; return p.x; }",
                "fn g() -> i32 { return 1; } fn f() -> i32 { let p = Point { y: g(), x: { return 1; 2 } }; return 0; }",
                "fn f(p: Point) -> bool { return p == Point { x: { return true; 1 }, y: 2 }; }",
                "fn f() -> i32 { print(Point { x: 1, y: { return 2; 3 } }.x); return 0; }",
                "fn take(p: Point) { } fn f() -> i32 { take(Point { x: { return 1; 2 }, y: 3 }); return 0; }",
                "fn f() -> i32 { var p = Point { x: 1, y: 2 }; p = Point { x: { return 1; 2 }, y: 3 }; return 0; }",
                "fn f() -> i32 { var p = Point { x: 1, y: 2 }; p.x = { return 1; 2 }; return 0; }",
                "fn f(c: bool, q: Point) -> i32 { let p = if c { return 1; q } else { return 2; q }; return p.x; }",
                "fn f(c: bool) -> i32 { let p = { if c { return 1; } return 2; Point { x: 1, y: 2 } }; return p.x; }",
                "fn f() -> Point { return Point { x: { return Point { x: 1, y: 2 }; 3 }, y: 4 }; }",
                "fn make(n: i32) -> Point { return Point { x: n, y: n }; }\n"
                        + "fn f() -> i32 { print(make({ return 1; 2 }).x); }",
                "fn f(v: vec2) -> i32 { let w = v + vec2({ return 1; 2.0 }, 3.0); return 0; }",
                "fn f(v: vec2) -> i32 { let w = v * { return 1; 2.0 }; return 0; }",
                "fn f(v: vec2) -> i32 { let w = { return 1; 2.0 } * v; return 0; }",
                "fn f() -> i32 { let w = -vec4(1.0, { return 1; 2.0 }, 3.0, 4.0); return 0; }",
                "fn f() -> i32 { print(vec2(1.0, { return 1; 2.0 })); return 0; }",
                "fn f(v: vec3) -> i32 { var w = v; w += vec3({ return 1; 2.0 }, 0.0, 0.0); return 0; }",
                "fn f(v: vec3) -> i32 { let d = v.dot(vec3({ return 1; 2.0 }, 0.0, 0.0)); return 0; }",
                "fn f(v: vec2) -> i32 { let n = vec2({ return 1; 2.0 }, 0.0).normalized(); return 0; }",
                "fn f(q: quat) -> i32 { let s = q.slerp(q, { return 1; 2.0 }); return 0; }",
                "fn f(q: quat) -> i32 { let r = q.rotate(vec3(0.0, { return 1; 2.0 }, 0.0)); return 0; }",
                "fn f() -> i32 { let q = quat.fromAxisAngle(vec3(0.0, 0.0, 1.0), { return 1; 2.0 }); return 0; }"
            })
    void nothingFollowsAStructValueThatCannotCompleteNormally(String text) {
        var walker = new InvariantWalker();
        var module = lower("struct Point { x: i32, y: i32 }\n" + text);

        for (var function : module.functions()) {
            walker.block(function.body());
        }

        assertThat(walker.violations).isEmpty();
        assertThat(walker.statementsThatCannotComplete).isPositive();
        assertThat(stackViolations(module)).isEmpty();
    }

    /// `if let` over calls that map exceptions to results (milestone 3 design 6.3) and loops, nested where something
    /// would be pending on the operand stack: once lowered, none of them runs on a stack that may not be empty
    /// (milestone 4 design 7.5, rule 8), and nothing follows what cannot complete normally.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "fn f(l: Lookup) -> i32 { return 1 + if let Ok(n) = l.parse(\"1\") { n } else { 0 }; }",
                "fn f(l: Lookup) { print(if let Err(e) = l.parse(\"x\") { e } else { \"\" }); }",
                "fn f(l: Lookup) -> bool { return 1 > 0 && if let Ok(_) = l.find(1) { true } else { false }; }",
                "fn f(l: Lookup, box: Box) { box.size = if let Ok(n) = l.parse(\"2\") { n } else { 0 }; }",
                "fn f(l: Lookup) -> i32 { var n = 0; while n < (if let Ok(v) = l.parse(\"3\") { v } else { 0 }) {"
                        + " n += 1; if n == 1 { continue; } } return n; }",
                "fn f(l: Lookup) -> i32 { return 1 + { var i = 0; while i < 2 { i += 1; } i }; }",
                "fn f(l: Lookup, x: i32) -> i32 { if x > 0 { return 1; } else if 2 > (if let Ok(n) = l.parse(\"1\")"
                        + " { n } else { 0 }) { return 2; } return 3; }",
                "fn f(l: Lookup, x: i32) -> i32 { return match x { n if n > (if let Ok(m) = l.parse(\"1\") { m }"
                        + " else { 0 }) => 1, _ => 2 }; }",
                "fn f(l: Lookup) -> i32 { return 1 + if let Ok(n) = l.parse(\"1\") { return n; } else { 2 }; }",
                "var total = 0; fn add(l: Lookup) { total = total + if let Ok(n) = l.parse(\"1\") { n } else { 0 }; }"
            })
    void noMappedCallNorLoopRunsOnAPendingOperand(String text) {
        var module = lower(text, MemberFixtures.mappingScope());
        var stack = new StackDepthWalker();
        var walker = new InvariantWalker();

        stack.module(module);
        for (var function : module.functions()) {
            walker.block(function.body());
        }
        walker.statements(module.statements());

        assertThat(stack.violations()).isEmpty();
        assertThat(stack.needyNodes()).isPositive();
        assertThat(walker.violations).isEmpty();
    }

    /// Returns where a needy node of the lowered `module` may run on a stack that is not empty.
    private static List<String> stackViolations(BoundModule module) {
        var walker = new StackDepthWalker();
        walker.module(module);
        return walker.violations();
    }

    private static BoundModule lower(String text) {
        return lower(text, GlobalScope.EMPTY);
    }

    private static BoundModule lower(String text, GlobalScope globals) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", globals, bag);
        // Every case has unreachable code, a warning.
        assertThat(bag.hasErrors()).as(bag.diagnostics().toString()).isFalse();
        return Lowerer.lower(module, globals.javaClasses().structRecords(), CompilerSettings.PRODUCTION);
    }

    /// Collects the places where a lowered tree breaks the invariant.
    private static final class InvariantWalker {

        private final List<String> violations = new ArrayList<>();
        private int statementsThatCannotComplete;

        void block(BoundBlock block) {
            statements(block.statements());
            var value = block.value();
            if (value == null) {
                return;
            }
            if (!block.statements().stream().allMatch(BoundStatement::completesNormally)) {
                violations.add("a value after a statement that cannot complete: " + value);
            }
            top(value);
        }

        void statements(List<BoundStatement> statements) {
            for (var index = 0; index < statements.size(); index++) {
                var statement = statements.get(index);
                statement(statement);
                if (!statement.completesNormally()) {
                    statementsThatCannotComplete++;
                    if (index < statements.size() - 1) {
                        violations.add("a statement after one that cannot complete: " + statement);
                    }
                }
            }
        }

        private void statement(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.ExpressionStatement expression -> top(expression.expression());
                case BoundStatement.CompoundAssignment _,
                        BoundStatement.ModuleVariableCompoundAssignment _,
                        BoundStatement.GlobalVariableCompoundAssignment _,
                        BoundStatement.JavaFieldCompoundAssignment _ -> violations.add("not lowered: " + statement);
                case BoundStatement.Store store -> top(store.value());
                case BoundStatement.Lowered lowered -> lowered(lowered);
                case BoundStatement.ModuleVariableStore _,
                        BoundStatement.GlobalVariableStore _,
                        BoundStatement.JavaFieldAssignment _ -> storeOutsideLocals(statement);
                case BoundStatement.Return returned -> optionalTop(returned.value());
                case BoundStatement.BlockStatement block -> block(block.block());
                case BoundStatement.If ifStatement -> arms(ifStatement.arms(), ifStatement.elseBlock());
                case BoundStatement.Loop _, BoundStatement.CollectionLoop _ -> loop((BoundStatement.Looping) statement);
                case BoundStatement.Break _, BoundStatement.Continue _ -> {
                    // No expression.
                }
                case BoundStatement.While _,
                        BoundStatement.For _,
                        BoundStatement.CollectionFor _,
                        BoundStatement.FieldStore _,
                        BoundStatement.ElementStore _,
                        BoundStatement.Discard _,
                        BoundStatement.MatchStatement _,
                        BoundStatement.Wait _ -> violations.add("not lowered: " + statement);
            }
        }

        /// A lowered store in a module or global variable, or in a Java field, whose receiver is an operand.
        private void storeOutsideLocals(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.ModuleVariableStore store -> top(store.value());
                case BoundStatement.GlobalVariableStore store -> top(store.value());
                case BoundStatement.JavaFieldAssignment store -> {
                    optionalOperand(store.receiver());
                    top(store.value());
                }
                default -> throw new IllegalArgumentException("not a store outside locals: " + statement);
            }
        }

        private void loop(BoundStatement.Looping looping) {
            if (looping instanceof BoundStatement.CollectionLoop collectionLoop) {
                block(collectionLoop.body());
                return;
            }
            var loop = (BoundStatement.Loop) looping;
            var condition = loop.condition();
            if (condition != null) {
                operand(condition);
            }
            block(loop.body());
            statements(loop.step());
        }

        private void lowered(BoundStatement.Lowered lowered) {
            if (lowered instanceof BoundStatement.LoweredMatch match) {
                match(match);
            } else {
                Operands.of(lowered).forEach(this::operand);
            }
        }

        /// A lowered `match`: its scrutinee is in locals already, its guards are tops, its bodies are blocks.
        private void match(BoundStatement.LoweredMatch match) {
            for (var arm : match.arms()) {
                optionalTop(arm.guard());
                var body = arm.body();
                if (body != null) {
                    block(body);
                }
            }
            var otherwise = match.otherwise();
            if (otherwise != null) {
                block(otherwise);
            }
        }

        private void arms(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock) {
            for (var arm : arms) {
                operand(arm.condition().head());
                block(arm.block());
            }
            if (elseBlock != null) {
                block(elseBlock);
            }
        }

        private void optionalOperand(@Nullable BoundExpression expression) {
            if (expression != null) {
                operand(expression);
            }
        }

        private void optionalTop(@Nullable BoundExpression expression) {
            if (expression != null) {
                top(expression);
            }
        }

        /// An expression at the top of an expression tree: it may not complete only if it is a block or an `if`.
        private void top(BoundExpression expression) {
            if (!ExpressionCompletion.completesNormally(expression)
                    && !(expression instanceof BoundExpression.BlockValue)
                    && !(expression instanceof BoundExpression.IfValue)) {
                violations.add("an expression that cannot complete and is neither a block nor an if: " + expression);
            }
            children(expression);
        }

        /// An operand, an argument or a condition: it must complete.
        private void operand(BoundExpression expression) {
            if (!ExpressionCompletion.completesNormally(expression)) {
                violations.add("an operand that cannot complete: " + expression);
            }
            children(expression);
        }

        /// An invocation: its operands; a call of an operator definition is lowered to a plain call.
        private void invocation(BoundExpression.Invocation invocation) {
            if (invocation instanceof BoundExpression.OperatorCall
                    || invocation instanceof BoundExpression.UnaryOperatorCall) {
                violations.add("not lowered: " + invocation);
            }
            Operands.of(invocation).forEach(this::operand);
        }

        private void operation(BoundExpression.Operation operation) {
            switch (operation) {
                case BoundExpression.Unary unary -> operand(unary.operand());
                case BoundExpression.Binary binary -> {
                    operand(binary.left());
                    operand(binary.right());
                }
                case BoundExpression.Conversion conversion -> operand(conversion.operand());
                case BoundExpression.JavaWidening widening -> operand(widening.operand());
                case BoundExpression.JavaCallback callback -> operand(callback.function());
                case BoundExpression.Interpolation _ -> violations.add("not lowered: " + operation);
            }
        }

        private void children(BoundExpression expression) {
            switch (expression) {
                case BoundExpression.Operation operation -> operation(operation);
                case BoundExpression.Invocation invocation -> invocation(invocation);
                case BoundExpression.JavaFieldRead read -> Operands.of(read).forEach(this::operand);
                case BoundExpression.BlockValue block -> block(block.block());
                case BoundExpression.IfValue ifValue -> arms(ifValue.arms(), ifValue.elseBlock());
                case BoundExpression.Lowered lowered -> Operands.of(lowered).forEach(this::operand);
                case BoundExpression.Compound _,
                        BoundExpression.MatchValue _,
                        BoundExpression.CollectionExpression _,
                        BoundExpression.Lambda _ -> violations.add("not lowered: " + expression);
                case BoundExpression.Literal _,
                        BoundExpression.LocalRead _,
                        BoundExpression.ModuleVariableRead _,
                        BoundExpression.GlobalVariableRead _,
                        BoundExpression.HostArrayRead _,
                        BoundExpression.ErrorExpression _ -> {
                    // A leaf.
                }
            }
        }
    }
}
