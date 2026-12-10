package be.imgn.script.internal.lowering;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// The ownership pass of lowering (milestone 5 design 2.3, 2.6, 5.4): the runtime calls each row of 2.6 that a
/// collection value reaches lowers to, and programs that keep exact counts at each host call, through returns from
/// inside an argument, traps in nested frames, and traps a host catches between two script frames.
class OwnershipTest {

    private static final String MAKE = "fn make() -> List<i32> { return [1, 2]; }\n";

    @Test
    void aBorrowedParameterReadIsNeitherRetainedNorReleased() {
        assertThat(runtimeCallsOf("fn f(xs: List<i32>) -> i32 { return xs[0] + xs.length; }"))
                .doesNotContain("retain", "release");
    }

    @Test
    void aCopyIntoALetRetainsAndItsLastMentionReleases() {
        assertThat(runtimeCallsOf("fn f(xs: List<i32>) -> i32 { let ys = xs; return ys.length; }"))
                .containsSubsequence("retain", "release");
    }

    @Test
    void aCallsValueIsOwnedAndMovedWithoutARetain() {
        var calls = runtimeCallsOf(MAKE + "fn f() -> i32 { let ys = make(); let n = ys.length; return n; }");

        assertThat(calls).doesNotContain("retain").contains("release");
    }

    @Test
    void aDiscardedCollectionIsReleased() {
        assertThat(runtimeCallsOf(MAKE + "fn f() { make(); }")).containsExactly("release");
    }

    @Test
    void anAssignmentReleasesTheOldValueAfterRetainingTheNewOne() {
        assertThat(runtimeCallsOf("fn f(xs: List<i32>) { var ys = [1]; ys = xs; ys.add(2); }"))
                .containsSubsequence("retain", "release");
    }

    @Test
    void anArgumentReadFromAModuleVariableIsProtectedWhileLaterArgumentsRunScriptCode() {
        var calls = runtimeCallsOf("""
                var log = [1];
                fn push() -> i32 { log.add(2); return 0; }
                fn show(xs: List<i32>, n: i32) -> i32 { return xs.length + n; }
                fn f() -> i32 { return show(log, push()); }
                """);

        assertThat(calls).containsSubsequence("depth", "protect", "unwindTo");
    }

    @Test
    void anArgumentReadFromAParameterNeedsNoProtection() {
        var calls = runtimeCallsOf("fn show(xs: List<i32>, n: i32) -> i32 { return xs.length + n; }\n"
                + "fn f(xs: List<i32>, n: i32) -> i32 { return show(xs, n + 1); }");

        assertThat(calls).doesNotContain("protect", "retain", "release");
    }

    @Test
    void aReturnInACountingBodyReleasesWhatItLeaves() {
        var statements = statementsOf("fn f(n: i32) -> i32 { var xs = [n]; if n > 0 { return 1; } return xs.length; }");

        assertThat(statements).anyMatch(BoundStatement.ExitCleanup.class::isInstance);
    }

    @Test
    void aBreakInACountingLoopReleasesWhatItLeaves() {
        var statements =
                statementsOf("fn f(n: i32) { var i = 0; while i < n { var xs = [i]; if i > 2 { break; } i += 1; } }");

        assertThat(statements)
                .filteredOn(BoundStatement.ExitCleanup.class::isInstance)
                .extracting(statement -> ((BoundStatement.ExitCleanup) statement).target())
                .doesNotContainNull();
    }

    @Test
    void aModuleVariableAssignmentReleasesTheOldValue() {
        assertThat(runtimeCallsOf("var xs = [1];\nfn f(ys: List<i32>) { xs = ys; }"))
                .containsSubsequence("retain", "release");
    }

    @Test
    void aReturnFromInsideAnArgumentKeepsTheCountsExact() {
        var vm = vmWith("""
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                export fn early(n: i32) -> i32 {
                    let fresh = [9, n];
                    return show(log, { if n > 0 { return fresh.length; } 1 });
                }
                """);
        var early = vm.function("ownership", "early", IntUnaryOperator.class);

        assertThat(early.applyAsInt(1)).isEqualTo(2);
        VmInvariants.check(vm);
        assertThat(early.applyAsInt(0)).isEqualTo(3);
        VmInvariants.check(vm);
    }

    @Test
    void aTrapInNestedFramesKeepsTheCountsExact() {
        var vm = vmWith("""
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                fn inner(rows: List<List<i32>>, n: i32) -> i32 {
                    var local = rows;
                    local[0].add(n);
                    return show(log, 10 / n);
                }
                export fn outer(n: i32) -> i32 {
                    let rows = [[1], [n]];
                    var kept = rows[1];
                    kept.add(n);
                    return inner(rows, n) + kept.length;
                }
                """);
        var outer = vm.function("ownership", "outer", IntUnaryOperator.class);

        assertThatThrownBy(() -> outer.applyAsInt(0)).isInstanceOf(ScriptTrap.class);
        VmInvariants.check(vm);
        assertThat(VmInvariants.countsDirty(vm)).isFalse();
        assertThat(outer.applyAsInt(2)).isEqualTo(9);
        VmInvariants.check(vm);
    }

    @Test
    void aTrapCaughtByAHostBetweenScriptFramesKeepsTheCountsExact() {
        var engine = Engine.create();
        var vm = engine.newVm(_ -> {});
        vm.defineFunction("host.attempt", IntUnaryOperator.class, n -> {
            try {
                return (Integer) requireNonNull(vm.call("ownership", "inner", n));
            } catch (ScriptTrap trap) {
                return -1;
            }
        });
        vm.load(Source.of("ownership.script", """
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                export fn inner(n: i32) -> i32 {
                    var local = [n];
                    local.add(n);
                    return show(log, 10 / n);
                }
                export fn outer(n: i32) -> i32 {
                    var held = [n, n];
                    return show(log, host.attempt(n)) + held.length;
                }
                """));
        var outer = vm.function("ownership", "outer", IntUnaryOperator.class);

        assertThat(outer.applyAsInt(0)).isEqualTo(3);
        VmInvariants.check(vm);
        assertThat(outer.applyAsInt(5)).isEqualTo(8);
        VmInvariants.check(vm);
    }

    private static Vm vmWith(String text) {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("ownership.script", text));
        return vm;
    }

    /// Returns the names of the runtime calls in the lowered body of the last function of `text`, in tree order.
    private static List<String> runtimeCallsOf(String text) {
        var names = new ArrayList<String>();
        walkLastFunction(text, _ -> {}, expression -> {
            if (expression instanceof BoundExpression.RuntimeCall call) {
                names.add(call.member().name());
            }
        });
        return names;
    }

    /// Returns every lowered statement of the last function of `text`, in tree order.
    private static List<BoundStatement> statementsOf(String text) {
        var statements = new ArrayList<BoundStatement>();
        walkLastFunction(text, statements::add, _ -> {});
        return statements;
    }

    private static void walkLastFunction(
            String text, Consumer<BoundStatement> onStatement, Consumer<BoundExpression> onExpression) {
        var walker = new BoundTreeWalker(onStatement, onExpression);
        for (var statement : lower(text).functions().getLast().body().statements()) {
            walker.walk(statement);
        }
    }

    private static BoundModule lower(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module =
                Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", GlobalScope.EMPTY, bag);
        assertThat(bag.hasErrors()).as("%s", bag).isFalse();
        return Lowerer.lower(module, GlobalScope.EMPTY.javaClasses().structRecords(), CompilerSettings.PRODUCTION);
    }
}
