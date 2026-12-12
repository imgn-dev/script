package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The interim binding of function values through `vm.restore` (plan amendment 21): a saved function binds to the
/// current function of its identity and exact type, a lambda to the lambda of its identity with the same captures
/// by name (B4); anything else is a `FunctionMissing`, which only `fail` resolves, and a capture whose type changed
/// is a `FieldTypeChanged`.
class FunctionBindingTest {

    private static final Engine ENGINE =
            Engine.builder().declareEvent("tick", ScriptType.I32).build();

    private static final String SAVED = """
            m: fn triple(n: i32) -> i32 { return n * 3; }
            fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
            var named: fn(i32) -> i32 = triple;
            var lambda: fn(i32) -> i32 = triple;
            var sub = events.tick.subscribe(fn(n: i32) => print("tick ${n}"));
            export fn prepare() { lambda = adder(10); }
            export fn run() -> string { return "${named(2)} ${lambda(2)}"; }
            """;

    private final List<String> printed = new ArrayList<>();

    private static byte[] saveOf(String... sources) {
        var vm = ENGINE.newVm(_ -> {});
        for (var source : sources) {
            vm.load(sourceOf(source));
        }
        vm.call("m", "prepare");
        return vm.save();
    }

    private static Source sourceOf(String text) {
        var colon = text.indexOf(':');
        return Source.of(text.substring(0, colon) + ".script", text.substring(colon + 1));
    }

    private Vm restore(byte[] bytes, Migration migration, String... sources) {
        var vm = ENGINE.newVm(printed::add);
        var modules = new ArrayList<Source>();
        for (var source : sources) {
            modules.add(sourceOf(source));
        }
        vm.restore(SavedVm.parse(bytes), ENGINE.compileAll(modules, vm.definitions()), migration);
        VmInvariants.check(vm);
        return vm;
    }

    @Test
    void namedFunctionsAndLambdasBindToTheCurrentCode() {
        var bytes = saveOf(SAVED);
        var vm = restore(bytes, Migration.DEFAULT, """
                m: fn triple(n: i32) -> i32 { return n * 30; }
                fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
                var named: fn(i32) -> i32 = triple;
                var lambda: fn(i32) -> i32 = triple;
                var sub = events.tick.subscribe(fn(n: i32) => print("tick ${n}"));
                export fn prepare() { lambda = adder(10); }
                export fn run() -> string { return "${named(2)} ${lambda(2)}"; }
                """);
        assertThat(vm.call("m", "run")).isEqualTo("60 12");
        vm.raise("tick", 4);
        assertThat(printed).containsExactly("tick 4");
    }

    @Test
    void aRemovedFunctionIsAFunctionMissingThatOnlyFailResolves() {
        var bytes = saveOf(SAVED);
        var current = """
                m: fn quadruple(n: i32) -> i32 { return n * 4; }
                fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
                var named: fn(i32) -> i32 = quadruple;
                var lambda: fn(i32) -> i32 = quadruple;
                var sub = events.tick.subscribe(fn(n: i32) => print("tick ${n}"));
                export fn run() -> string { return "${named(2)} ${lambda(2)}"; }
                """;
        var asked = new ArrayList<Mismatch>();
        assertThatThrownBy(() -> restore(
                        bytes,
                        mismatch -> {
                            asked.add(mismatch);
                            return Resolution.rename("quadruple");
                        },
                        current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageContaining("function 'm.triple' of type 'fn(i32) -> i32' is not in the current code");
        assertThat(asked).singleElement().isInstanceOf(Mismatch.FunctionMissing.class);
    }

    /// B4: a lambda binds only when its captures are the same names.
    @Test
    void aLambdaWhoseCapturesDifferIsMissing() {
        var bytes = saveOf(SAVED);
        assertThatThrownBy(() -> restore(bytes, Migration.DEFAULT, """
                        m: fn triple(n: i32) -> i32 { return n * 3; }
                        fn adder(k: i32) -> fn(i32) -> i32 { let j = k; return fn(x: i32) => x + j; }
                        var named: fn(i32) -> i32 = triple;
                        var lambda: fn(i32) -> i32 = triple;
                        var sub = events.tick.subscribe(fn(n: i32) => print("tick ${n}"));
                        export fn run() -> string { return "${named(2)} ${lambda(2)}"; }
                        """))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageContaining("m.adder.<lambda>");
    }

    /// A lambda is known by its fingerprint: one whose body changed is no longer the saved lambda, and `reset`
    /// is no answer to it (amendment 21). Capture type changes behind a copied fingerprint are
    /// `CaptureCheckTest`'s.
    @Test
    void aLambdaWhoseBodyChangedIsMissing() {
        var bytes = saveOf(SAVED);
        var current = """
                m: fn triple(n: i32) -> i32 { return n * 3; }
                fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x - k; }
                var named: fn(i32) -> i32 = triple;
                var lambda: fn(i32) -> i32 = triple;
                var sub = events.tick.subscribe(fn(n: i32) => print("tick ${n}"));
                export fn run() -> string { return "${named(2)} ${lambda(2)}"; }
                """;
        assertThatThrownBy(() -> restore(bytes, _ -> Resolution.reset(), current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageContaining("function 'm.adder.<lambda>' of type 'fn(i32) -> i32' is not in the current code")
                .hasMessageContaining("reset() is no answer to it");
    }
}
