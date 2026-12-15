package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// The binding of saved function values to the current code through `vm.restore` (milestone 7 design 7.2): named
/// functions by name (B1), the lambdas of each enclosing function and the declared handlers of each event as one
/// assignment (B2, R2-S4, R2-m11), path values (B3), captures (B4), the resolutions of a missing function (B6)
/// and the rule that a value is never bound to a function of another type (B7). Each restored VM is checked by
/// calling its function values, by its invariants, and by a save that restores again into the same bytes.
@ParameterizedClass
@EnumSource(Metering.class)
class FunctionBindingTest {

    private final Engine engine;

    private final List<String> printed = new ArrayList<>();

    FunctionBindingTest(Metering metering) {
        engine = metering.builder().declareEvent("tick", ScriptType.I32).build();
    }

    private static List<Source> sources(String... modules) {
        var sources = new ArrayList<Source>();
        for (var module : modules) {
            var colon = module.indexOf(':');
            sources.add(Source.of(module.substring(0, colon).strip() + ".script", module.substring(colon + 1)));
        }
        return sources;
    }

    /// Returns the save of a VM with `module` loaded, after calling each of its exported functions `calls`.
    private byte[] save(String module, String... calls) {
        var vm = engine.newVm(_ -> {});
        vm.loadAll(sources(module));
        for (var call : calls) {
            vm.call("m", call);
        }
        return vm.save();
    }

    /// Restores `bytes` into a new VM with `modules` under `migration`; checks its invariants, and that its save
    /// restores again, without any mismatch, into a VM that saves the same bytes.
    private Restored restore(byte[] bytes, Migration migration, String... modules) {
        var vm = engine.newVm(printed::add);
        var report = vm.restore(SavedVm.parse(bytes), engine.compileAll(sources(modules), vm.definitions()), migration);
        VmInvariants.check(vm);
        var saved = vm.save();
        var again = engine.newVm(_ -> {});
        assertThat(again.restore(
                        SavedVm.parse(saved),
                        engine.compileAll(sources(modules), again.definitions()),
                        _ -> Resolution.fail()))
                .isEmpty();
        VmInvariants.check(again);
        assertThat(again.save()).as("the save of the VM restored again").isEqualTo(saved);
        return new Restored(vm, report);
    }

    /// Checks that restoring `bytes` with `module` under `migration` fails with the unresolved mismatches `lines`,
    /// in order, the VM unchanged and usable.
    private void assertUnresolved(byte[] bytes, Migration migration, String module, String... lines) {
        var vm = engine.newVm(printed::add);
        var compiled = engine.compileAll(sources(module), vm.definitions());
        var expected = new StringBuilder("the save does not match the current code (")
                .append(lines.length)
                .append(" unresolved):");
        for (var line : lines) {
            expected.append("\n  - ").append(line);
        }
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), compiled, migration))
                .isInstanceOf(StateMismatchException.class)
                .hasMessage(expected.toString());
        VmInvariants.check(vm);
        assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
    }

    private static void assertUnavailable(Restored restored, String function) {
        assertThatThrownBy(() -> restored.call("m", function)).isInstanceOfSatisfying(ScriptTrap.class, trap -> {
            assertThat(trap.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE);
            assertThat(trap.kind().description()).isEqualTo("function unavailable");
        });
    }

    // B1: named functions.

    @Test
    void namedFunctionsAndLambdasBindToTheCurrentCode() {
        var bytes = save("""
                m: fn triple(n: i32) -> i32 { return n * 3; }
                fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
                var named: fn(i32) -> i32 = triple;
                var lambda = adder(10);
                var sub = events.tick.subscribe(fn(n: i32) => print("tick ${n}"));
                """);
        var restored = restore(bytes, Migration.DEFAULT, """
                m: fn triple(n: i32) -> i32 { return n * 30; }
                fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
                var named: fn(i32) -> i32 = triple;
                var lambda = adder(0);
                var sub = events.tick.subscribe(fn(n: i32) => print("tick ${n}"));
                export fn run() -> string { return "${named(2)} ${lambda(2)}"; }
                """);

        assertThat(restored.call("m", "run")).isEqualTo("60 12");
        restored.vm().raise("tick", 4);
        assertThat(printed).containsExactly("tick 4");
        assertThat(restored.report()).isEmpty();
    }

    /// Design 7.3: the value of a function the current code never takes as a value is linked from the module's
    /// function table.
    @Test
    void aFunctionTheCurrentCodeNeverTakesAsAValueIsLinkedFromItsTable() {
        var bytes = save("m: fn triple(n: i32) -> i32 { return n * 3; }\nvar f: fn(i32) -> i32 = triple;");
        var restored = restore(bytes, Migration.DEFAULT, """
                m: fn triple(n: i32) -> i32 { return n * 3; }
                export fn half(n: i32) -> i32 { return n / 2; }
                var f: fn(i32) -> i32 = half;
                export fn call() -> i32 { return f(2); }
                """);

        assertThat(restored.call("m", "call")).isEqualTo(6);
    }

    @Test
    void aRemovedFunctionFailsByDefaultAndARenameToAFunctionOfItsTypeBindsIt() {
        var bytes = save("m: fn triple(n: i32) -> i32 { return n * 3; }\nvar f: fn(i32) -> i32 = triple;");
        var current = """
                m: fn thrice(n: i32) -> i32 { return n * 3; }
                fn half(n: f32) -> f32 { return n / 2.0; }
                var f: fn(i32) -> i32 = thrice;
                export fn call() -> i32 { return f(2); }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "function 'm.triple' of type 'fn(i32) -> i32' is not in the current code, held at 'm.f'");
        assertUnresolved(
                bytes,
                _ -> Resolution.rename("half"),
                current,
                "function 'm.triple' of type 'fn(i32) -> i32' is not in the current code, held at 'm.f' (not"
                        + " accepted: rename(\"half\") names a function of another type)");
        assertUnresolved(
                bytes,
                _ -> Resolution.rename("<module initialiser>"),
                current,
                "function 'm.triple' of type 'fn(i32) -> i32' is not in the current code, held at 'm.f' (not"
                        + " accepted: rename(\"<module initialiser>\") names the module initialiser)");

        var renamed = restore(bytes, _ -> Resolution.rename("thrice"), current);

        assertThat(renamed.call("m", "call")).isEqualTo(6);
        assertThat(renamed.report())
                .containsExactly(new Mismatch.FunctionMissing(
                        "m.triple", "fn(i32) -> i32", "is not in the current code", "m.f"));
    }

    // B2: lambdas, as one assignment per enclosing function.

    /// An ordinal shifts when a lambda is inserted before others: each saved value binds to its own lambda by
    /// fingerprint, never to its neighbour.
    @Test
    void aLambdaInsertedBeforeTwoOfOneTypeLeavesEachValueBoundToItsOwn() {
        var bytes = save("""
                m: var a: fn(i32) -> i32 = fn(x: i32) => x + 1;
                var b: fn(i32) -> i32 = fn(x: i32) => x * 2;
                """);
        var restored = restore(bytes, Migration.DEFAULT, """
                m: var c: fn(i32) -> i32 = fn(x: i32) => x - 1;
                var a: fn(i32) -> i32 = fn(x: i32) => x + 1;
                var b: fn(i32) -> i32 = fn(x: i32) => x * 2;
                export fn run() -> string { return "${a(10)} ${b(10)} ${c(10)}"; }
                """);

        assertThat(restored.call("m", "run")).isEqualTo("11 20 9");
        assertThat(restored.report()).isEmpty();
    }

    /// Lambdas of equal fingerprints are identical code: they pair by rank, harmlessly, even when the ranks of the
    /// saved ones differ from the saved VM's (R2-m11).
    @Test
    void lambdasOfEqualFingerprintsPairByRank() {
        var saved = """
                m: fn make(k: i32, first: bool) -> fn(i32) -> i32 {
                    if first { return fn(x: i32) => x + k; }
                    return fn(x: i32) => x + k;
                }
                var second = make(5, false);
                """;
        var restored = restore(save(saved), Migration.DEFAULT, """
                m: fn make(k: i32, first: bool) -> fn(i32) -> i32 {
                    if k > 100 { return fn(x: i32) => x + k; }
                    if first { return fn(x: i32) => x + k; }
                    return fn(x: i32) => x + k;
                }
                var second = make(0, false);
                export fn call() -> i32 { return second(1); }
                """);

        assertThat(restored.call("m", "call")).isEqualTo(6);
        assertThat(restored.report()).isEmpty();
    }

    /// A value never pairs by rank with a twin of identical code that has no value form: here the lambda inlined
    /// into `any`, written before the one the value holds.
    @Test
    void aValueNeverPairsWithAnIdenticalLambdaWithoutAValueForm() {
        var module = """
                m: fn pick() -> fn(i32) -> bool {
                    let found = [1].any(fn(x: i32) => x > 0);
                    return fn(x: i32) => x > 0;
                }
                var p = pick();
                export fn call() -> bool { return p(3); }
                """;
        var restored = restore(save(module), Migration.DEFAULT, module);

        assertThat(restored.call("m", "call")).isEqualTo(true);
        assertThat(restored.report()).isEmpty();
    }

    /// The saved functions that values hold pair before those that only enclose saved lambdas: here the
    /// enclosing-only lambda inlined into `any` would otherwise take the twin, written first, that the value
    /// holds, and leave it only the inlined literal, which has no value form.
    @Test
    void aValueTakesItsTwinBeforeALambdaThatOnlyEnclosesValues() {
        var module = """
                m: var kept: List<fn() -> i32> = [];
                fn pick() -> fn(i32) -> bool {
                    let f = fn(v: i32) => { kept.add(fn() => v * 10); v > 0 };
                    let found = [3].any(fn(v: i32) => { kept.add(fn() => v * 10); v > 0 });
                    return f;
                }
                var p = pick();
                var called = p(1);
                export fn call() -> bool { return p(2); }
                export fn sum() -> i32 { var total = 0; for var k in kept { total += k(); } return total; }
                """;
        var restored = restore(save(module), Migration.DEFAULT, module);

        assertThat(restored.call("m", "sum")).isEqualTo(40);
        assertThat(restored.call("m", "call")).isEqualTo(true);
        assertThat(restored.report()).isEmpty();
    }

    /// An enclosing function no value holds may mention a type no saved value holds: its type is compared by
    /// name without asking about that type, and the lambda inside binds.
    @Test
    void anEnclosingFunctionMentioningATypeNoValueHoldsBindsWithoutAskingAboutIt() {
        var module = """
                m: struct P { x: i32 }
                fn make(p: P) -> fn() -> i32 { let x = p.x; return fn() => x * 2; }
                var f = make(P { x: 4 });
                export fn call() -> i32 { return f(); }
                """;
        var restored = restore(save(module), _ -> Resolution.fail(), module);

        assertThat(restored.call("m", "call")).isEqualTo(8);
        assertThat(restored.report()).isEmpty();
    }

    /// A lambda whose body changed is the only candidate of its type and captures: a unique substitution, which
    /// `DEFAULT` accepts and the report lists; the migration may make it unavailable instead.
    @Test
    void anEditedLambdaIsAUniqueSubstitutionThatDefaultAccepts() {
        var bytes = save("m: fn make(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }\nvar f = make(1);");
        var current = """
                m: fn make(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k * 100; }
                var f = make(0);
                export fn call() -> i32 { return f(1); }
                """;
        var substitution = new Mismatch.LambdaSubstituted("m.make.<lambda>#1", "m.make.<lambda>#1", true);

        var accepted = restore(bytes, Migration.DEFAULT, current);
        var unavailable = restore(bytes, _ -> Resolution.unavailable(), current);

        assertThat(accepted.call("m", "call")).isEqualTo(101);
        assertThat(accepted.report()).containsExactly(substitution);
        assertUnavailable(unavailable, "call");
        assertThat(unavailable.report()).containsExactly(substitution);
        assertUnresolved(
                bytes,
                _ -> Resolution.fail(),
                current,
                "lambda 'm.make.<lambda>#1' is bound to the edited lambda 'm.make.<lambda>#1'");
    }

    /// Two edited lambdas of one signature: ambiguous substitutions, which `DEFAULT` refuses and a migration may
    /// accept, pairing them by source order.
    @Test
    void twoEditedLambdasAreAmbiguousSubstitutionsPairedBySourceOrder() {
        var bytes = save("""
                m: var a: fn(i32) -> i32 = fn(x: i32) => x + 1;
                var b: fn(i32) -> i32 = fn(x: i32) => x * 2;
                """);
        var current = """
                m: var a: fn(i32) -> i32 = fn(x: i32) => x + 3;
                var b: fn(i32) -> i32 = fn(x: i32) => x * 4;
                export fn run() -> string { return "${a(10)} ${b(10)}"; }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "lambda 'm.<module initialiser>.<lambda>#1' is bound to the edited lambda"
                        + " 'm.<module initialiser>.<lambda>#1' (ambiguous)",
                "lambda 'm.<module initialiser>.<lambda>#2' is bound to the edited lambda"
                        + " 'm.<module initialiser>.<lambda>#2' (ambiguous)");

        var accepted = restore(bytes, _ -> Resolution.accept(), current);

        assertThat(accepted.call("m", "run")).isEqualTo("13 40");
        assertThat(accepted.report())
                .hasSize(2)
                .allSatisfy(mismatch -> assertThat(mismatch)
                        .isInstanceOfSatisfying(
                                Mismatch.LambdaSubstituted.class,
                                substituted -> assertThat(substituted.unique()).isFalse()));
    }

    /// Two saved lambdas claiming the only candidate: neither is unique (R2-m11); the first in source order takes
    /// it, and the second is missing.
    @Test
    void twoSavedLambdasClaimingOneCandidateAreAmbiguous() {
        var bytes = save("""
                m: var a: fn(i32) -> i32 = fn(x: i32) => x + 1;
                var b: fn(i32) -> i32 = fn(x: i32) => x * 2;
                """);
        var current = """
                m: fn same(x: i32) -> i32 { return x; }
                var a: fn(i32) -> i32 = fn(x: i32) => x + 5;
                var b: fn(i32) -> i32 = same;
                export fn first() -> i32 { return a(1); }
                export fn second() -> i32 { return b(1); }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "lambda 'm.<module initialiser>.<lambda>#1' is bound to the edited lambda"
                        + " 'm.<module initialiser>.<lambda>#1' (ambiguous)",
                "function 'm.<module initialiser>.<lambda>' of type 'fn(i32) -> i32' is not in the current code,"
                        + " held at 'm.b'");

        var restored = restore(
                bytes,
                mismatch ->
                        mismatch instanceof Mismatch.LambdaSubstituted ? Resolution.accept() : Resolution.unavailable(),
                current);

        assertThat(restored.call("m", "first")).isEqualTo(6);
        assertUnavailable(restored, "second");
    }

    /// Declared handlers of one event are matched as lambdas are: an `on` handler inserted before another leaves
    /// the lambdas inside the saved one bound to it, by its body fingerprint.
    @Test
    void anOnHandlerInsertedBeforeAnotherKeepsTheLambdasInsideBound() {
        var saved = """
                m: var kept: List<fn() -> i32> = [];
                on tick(n: i32) { kept.add(fn() => n * 2); }
                export fn first() -> i32 { let f = kept[0]; return f(); }
                """;
        var vm = engine.newVm(_ -> {});
        vm.loadAll(sources(saved));
        vm.raise("tick", 5);
        var bytes = vm.save();
        var current = """
                m: var kept: List<fn() -> i32> = [];
                on tick(n: i32) { print("new ${n}"); }
                on tick(n: i32) { kept.add(fn() => n * 2); }
                export fn first() -> i32 { let f = kept[0]; return f(); }
                """;

        var restored = restore(bytes, Migration.DEFAULT, current);

        assertThat(restored.call("m", "first")).isEqualTo(10);
        assertThat(restored.report()).isEmpty();
        restored.vm().raise("tick", 1);
        assertThat(printed).containsExactly("new 1");
    }

    /// R2-S4: lambdas inside a lambda with no saved value, and inside an inlined lambda, bind with identical code.
    @Test
    void aCurriedFactoryAndAValueLambdaInsideAnInlinedLambdaBindWithIdenticalCode() {
        var module = """
                m: fn curry(a: i32) -> fn(i32) -> fn(i32) -> i32 { return fn(b: i32) => fn(c: i32) => a + b + c; }
                var f = curry(1)(2);
                var kept: List<fn() -> i32> = [];
                export fn fill() { let found = [3].any(fn(v: i32) => { kept.add(fn() => v * 10); false }); }
                export fn run() -> string { let k = kept[0]; return "${f(3)} ${k()}"; }
                """;
        var restored = restore(save(module, "fill"), Migration.DEFAULT, module);

        assertThat(restored.call("m", "run")).isEqualTo("6 30");
        assertThat(restored.report()).isEmpty();
    }

    // R2-S5: renames of enclosing functions and types.

    /// A named function renamed with closures inside it: asked as the enclosing function the saved lambda needs;
    /// renamed, its lambdas follow.
    @Test
    void aFunctionRenamedWithClosuresInsideTakesItsLambdasAlong() {
        var bytes = save("m: fn make(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }\nvar f = make(5);");
        var current = """
                m: fn build(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
                var f = build(0);
                export fn call() -> i32 { return f(1); }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "function 'm.make' of type 'fn(i32) -> fn(i32) -> i32' is not in the current code, held at 'm.f'",
                "function 'm.make.<lambda>' of type 'fn(i32) -> i32' is not in the current code, held at 'm.f'");

        var renamed = restore(bytes, _ -> Resolution.rename("build"), current);

        assertThat(renamed.call("m", "call")).isEqualTo(6);
        assertThat(renamed.report())
                .containsExactly(new Mismatch.FunctionMissing(
                        "m.make", "fn(i32) -> fn(i32) -> i32", "is not in the current code", "m.f"));
    }

    /// A type renamed: its methods and operators are renamed with it (9.4), so the lambdas written in them
    /// follow; the lambda that captures `self` is edited by the rename, a unique substitution.
    @Test
    void aTypeRenamedRenamesItsMethodsAndOperatorsWithTheLambdasInside() {
        var bytes = save("""
                m: struct Meters {
                    value: f32
                    fn adder(self) -> fn(f32) -> f32 { return fn(x: f32) => x + self.value; }
                    operator -(self) -> fn() -> f32 { let v = self.value; return fn() => 0.0 - v; }
                }
                var m = Meters { value: 2.0 };
                var add = m.adder();
                var negate = -m;
                """);
        var current = """
                m: struct Length {
                    value: f32
                    fn adder(self) -> fn(f32) -> f32 { return fn(x: f32) => x + self.value; }
                    operator -(self) -> fn() -> f32 { let v = self.value; return fn() => 0.0 - v; }
                }
                var m = Length { value: 0.0 };
                var add = m.adder();
                var negate = -m;
                export fn run() -> string { return "${add(1.0)} ${negate()}"; }
                """;

        var restored = restore(
                bytes,
                mismatch -> mismatch instanceof Mismatch.TypeMissing
                        ? Resolution.rename("m.Length")
                        : Migration.DEFAULT.resolve(mismatch),
                current);

        assertThat(restored.call("m", "run")).isEqualTo("3.0 -2.0");
        assertThat(restored.report())
                .containsExactly(
                        new Mismatch.TypeMissing("m.Meters"),
                        new Mismatch.LambdaSubstituted("m.Meters.adder.<lambda>#1", "m.Length.adder.<lambda>#1", true));
    }

    // B3: path values.

    @Test
    void aPathValueBindsToThePathOfItsTypeAndIsMissingWhenThePathChanged() {
        var saved = List.of(
                "p: export global fn bonus(n: i32) -> i32 { return n + 100; }",
                "q: import p;\nvar f: fn(i32) -> i32 = bonus;");
        var vm = engine.newVm(_ -> {});
        vm.loadAll(sources(saved.toArray(String[]::new)));
        var bytes = vm.save();
        var q = "q: fn own(n: i32) -> i32 { return n; }\nvar f: fn(i32) -> i32 = own;\n"
                + "export fn call() -> i32 { return f(1); }";

        var bound = restoreModules(
                bytes, Migration.DEFAULT, "p: export global fn bonus(n: i32) -> i32 { return n + 200; }", q);
        assertThat(bound.vm().call("q", "call")).isEqualTo(201);
        assertThat(bound.report()).isEmpty();

        var changed = "p: export global fn bonus(n: f32) -> f32 { return n; }";
        var other = engine.newVm(_ -> {});
        assertThatThrownBy(() -> other.restore(
                        SavedVm.parse(bytes), engine.compileAll(sources(changed, q), other.definitions())))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageEndingWith("function 'bonus' of type 'fn(i32) -> i32' has another type, held at 'q.f'");
        var rebound = restoreModules(bytes, _ -> Resolution.rebind("q", "own"), changed, q);
        assertThat(rebound.vm().call("q", "call")).isEqualTo(1);
    }

    private Restored restoreModules(byte[] bytes, Migration migration, String... modules) {
        var vm = engine.newVm(printed::add);
        var report = vm.restore(SavedVm.parse(bytes), engine.compileAll(sources(modules), vm.definitions()), migration);
        VmInvariants.check(vm);
        var again = engine.newVm(_ -> {});
        var saved = vm.save();
        again.restore(
                SavedVm.parse(saved), engine.compileAll(sources(modules), again.definitions()), _ -> Resolution.fail());
        assertThat(again.save()).isEqualTo(saved);
        return new Restored(vm, report);
    }

    // B6: resolutions of a missing function.

    @Test
    void aRebindBindsTheValuesToANamedFunctionOfTheSameTypeDroppingCaptures() {
        var bytes = save("""
                m: fn triple(n: i32) -> i32 { return n * 3; }
                fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
                var named: fn(i32) -> i32 = triple;
                var lambda = adder(10);
                """);
        var current = """
                m: fn quadruple(n: i32) -> i32 { return n * 4; }
                var named: fn(i32) -> i32 = quadruple;
                var lambda: fn(i32) -> i32 = quadruple;
                export fn run() -> string { return "${named(2)} ${lambda(2)}"; }
                """;

        var restored = restore(bytes, _ -> Resolution.rebind("m", "quadruple"), current);

        assertThat(restored.call("m", "run")).isEqualTo("8 8");
        assertThat(restored.report())
                .containsExactly(
                        new Mismatch.FunctionMissing(
                                "m.triple", "fn(i32) -> i32", "is not in the current code", "m.named"),
                        new Mismatch.FunctionMissing(
                                "m.adder", "fn(i32) -> fn(i32) -> i32", "is not in the current code", "m.lambda"),
                        new Mismatch.FunctionMissing(
                                "m.adder.<lambda>", "fn(i32) -> i32", "is not in the current code", "m.lambda"));
    }

    /// B7: no resolution binds a value to a function of another type; each attempt is refused and reported.
    @Test
    void noResolutionBindsAValueToAFunctionOfAnotherType() {
        var bytes = save("m: fn triple(n: i32) -> i32 { return n * 3; }\nvar f: fn(i32) -> i32 = triple;");
        var current = """
                m: fn wide(n: i32) -> f32 { return 1.5; }
                fn narrow(n: f32) -> i32 { return 1; }
                fn none(n: i32) { }
                var f: fn(i32) -> i32 = fn(n: i32) => n;
                """;
        var line = "function 'm.triple' of type 'fn(i32) -> i32' is not in the current code, held at 'm.f'"
                + " (not accepted: ";
        for (var name : List.of("wide", "narrow", "none")) {
            assertUnresolved(
                    bytes,
                    _ -> Resolution.rebind("m", name),
                    current,
                    line + "rebind(\"m\", \"" + name + "\") names a function of another type)");
            assertUnresolved(
                    bytes,
                    _ -> Resolution.rename(name),
                    current,
                    line + "rename(\"" + name + "\") names a function of another type)");
        }
        assertUnresolved(
                bytes,
                _ -> Resolution.rebind("m", "<module initialiser>"),
                current,
                line + "rebind(\"m\", \"<module initialiser>\") names the module initialiser)");
        assertUnresolved(
                bytes,
                _ -> Resolution.rebind("gone", "triple"),
                current,
                line + "rebind(\"gone\", \"triple\") names no module of the current code)");
        assertUnresolved(bytes, _ -> Resolution.accept(), current, line + "accept() is no answer to it)");
    }

    /// A lambda of another type or other captures is never a candidate of a substitution: with only such lambdas
    /// in its enclosing function, a saved lambda is missing; with one of its type and captures besides, it is
    /// bound to that one alone.
    @Test
    void aLambdaIsNeverSubstitutedByOneOfAnotherTypeOrOtherCaptures() {
        var bytes = save("m: fn make(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }\nvar f = make(1);");
        var others = """
                m: fn make(k: i32) -> fn(i32) -> i32 {
                    let g = fn(x: f32) => x;
                    let h = fn(x: i32) => x * 2;
                    let j = 7;
                    return fn(x: i32) => x + j;
                }
                var f = make(0);
                """;
        assertUnresolved(
                bytes,
                _ -> Resolution.accept(),
                others,
                "function 'm.make.<lambda>' of type 'fn(i32) -> i32' is not in the current code, held at 'm.f'"
                        + " (not accepted: accept() is no answer to it)");

        var restored = restore(bytes, Migration.DEFAULT, """
                m: fn make(k: i32) -> fn(i32) -> i32 {
                    let g = fn(x: f32) => x;
                    let h = fn(x: i32) => x * 2;
                    return fn(x: i32) => x - k;
                }
                var f = make(0);
                export fn call() -> i32 { return f(10); }
                """);

        assertThat(restored.call("m", "call")).isEqualTo(9);
        assertThat(restored.report())
                .containsExactly(new Mismatch.LambdaSubstituted("m.make.<lambda>#1", "m.make.<lambda>#3", true));
    }

    @Test
    void unavailableMakesTheValuesTrapWhenCalled() {
        var bytes = save("m: fn triple(n: i32) -> i32 { return n * 3; }\nvar f: fn(i32) -> i32 = triple;");
        var current = "m: var f: fn(i32) -> i32 = fn(n: i32) => n;\nexport fn call() -> i32 { return f(2); }";

        var restored = restore(bytes, _ -> Resolution.unavailable(), current);

        assertUnavailable(restored, "call");
        assertThat(restored.report())
                .containsExactly(new Mismatch.FunctionMissing(
                        "m.triple", "fn(i32) -> i32", "is not in the current code", "m.f"));
    }

    /// `cancel` of a handler: the subscriptions whose handler it is load cancelled; its other values are
    /// unavailable.
    @Test
    void cancelCancelsTheSubscriptionsOfAHandlerAndMakesItsOtherValuesUnavailable() {
        var bytes = save("""
                m: fn onTick(n: i32) { print("tick ${n}"); }
                var s = events.tick.subscribe(onTick);
                var keep: fn(i32) = onTick;
                var other = events.tick.subscribe(fn(n: i32) => print("other ${n}"));
                """);
        var current = """
                m: var s = events.tick.subscribe(fn(n: i32) => print("new ${n}"));
                var keep: fn(i32) = fn(n: i32) => print("keep");
                var other = events.tick.subscribe(fn(n: i32) => print("other ${n}"));
                export fn call() { keep(1); }
                export fn cancelBoth() { s.cancel(); other.cancel(); }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "function 'm.onTick' of type 'fn(i32)' is not in the current code, held at 'm.s.handler'");

        var restored = restore(bytes, _ -> Resolution.cancel(), current);

        restored.vm().raise("tick", 3);
        assertThat(printed).containsExactly("other 3");
        assertUnavailable(restored, "call");
        restored.call("m", "cancelBoth");
        restored.vm().raise("tick", 4);
        assertThat(printed).containsExactly("other 3");
    }

    /// A restored VM, and the report of its restore.
    ///
    /// @param vm the VM
    /// @param report the mismatches resolved otherwise than by `fail`
    private record Restored(Vm vm, List<Mismatch> report) {

        @Nullable
        Object call(String module, String function) {
            return vm.call(module, function);
        }
    }
}
