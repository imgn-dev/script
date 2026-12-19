package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// The function at fault and the entry point a trap names (`ScriptTrap.function()`, `ScriptTrap.entryPoint()`): the
/// innermost script function, and the function the VM ran for the host, a dispatch or a tick, for every way the VM
/// runs script code; and the entry point as a map key.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TrapEntryPointTest {

    private final CallbackFixtures.Keeper keeper = new CallbackFixtures.Keeper();

    private final Engine engine = Engine.builder()
            .declareEvent("hit", ScriptType.I32)
            .declareClass(CallbackFixtures.Callback.class)
            .declareClass(CallbackFixtures.Keeper.class)
            .build();

    private final Vm vm = engine.newVm(_ -> {});

    TrapEntryPointTest() {
        vm.defineReadOnlyVariable("host.keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
    }

    @Test
    void aCallNamesTheFunctionCalledAndTheFunctionThatTrapped() {
        vm.load(Source.of("combat.script", """
                fn split(total: i32, parts: i32) -> i32 { return total / parts; }
                export fn share(parts: i32) -> i32 { return split(12, parts); }
                """));

        var trap = trapOf(() -> vm.call("combat", "share", 0));

        assertThat(trap.function()).contains(function(ScriptFunction.Kind.FUNCTION, "combat", "split"));
        assertThat(trap.entryPoint()).contains(function(ScriptFunction.Kind.FUNCTION, "combat", "share"));
        assertThat(trap.entryPoint().orElseThrow()).hasToString("combat.share");
    }

    @Test
    void aHostRaiseNamesTheHandlerThatTrapped() {
        vm.load(Source.of("combat.script", """
                fn split(parts: i32) -> i32 { return 12 / parts; }
                on hit(damage) { print(split(damage)); }
                """));

        var trap = trapOf(() -> vm.raise("hit", 0));

        assertThat(trap.function()).contains(function(ScriptFunction.Kind.FUNCTION, "combat", "split"));
        assertThat(trap.entryPoint()).contains(function(ScriptFunction.Kind.HANDLER, "combat", "on hit"));
    }

    @Test
    void aSubscribedLambdaIsTheEntryPointOfItsTrap() {
        vm.load(Source.of("combat.script", """
                export fn listen() {
                    let handle = events.hit.subscribe(fn(damage) => print(12 / damage));
                }
                """));
        vm.call("combat", "listen");

        var trap = trapOf(() -> vm.raise("hit", 0));

        assertThat(trap.entryPoint()).contains(function(ScriptFunction.Kind.LAMBDA, "combat", "listen.<lambda>"));
        assertThat(trap.function()).isEqualTo(trap.entryPoint());
    }

    @Test
    void aHandlerThatTrapsInAScriptsRaiseIsTheEntryPointRatherThanTheFunctionCalled() {
        vm.load(Source.of("combat.script", """
                on hit(damage) { print(12 / damage); }
                export fn strike() { events.hit.raise(0); }
                """));

        var trap = trapOf(() -> vm.call("combat", "strike"));

        assertThat(trap.entryPoint()).contains(function(ScriptFunction.Kind.HANDLER, "combat", "on hit"));
    }

    @Test
    void aTickNamesTheCoroutineThatTrapped() {
        vm.load(Source.of("patrols.script", """
                fn rations(guards: i32) -> i32 { return 12 / guards; }
                coroutine fn patrol(guards: i32) {
                    wait next;
                    print(rations(guards));
                }
                start patrol(0);
                """));

        var trap = trapOf(() -> vm.advance(1));

        assertThat(trap.function()).contains(function(ScriptFunction.Kind.FUNCTION, "patrols", "rations"));
        assertThat(trap.entryPoint()).contains(function(ScriptFunction.Kind.COROUTINE, "patrols", "patrol"));
    }

    @Test
    void anInstallationNamesTheModuleInitialiser() {
        var trap = trapOf(() -> vm.load(Source.of("setup.script", """
                fn half(n: i32) -> i32 { return n / 0; }
                var ready = half(4);
                """)));

        assertThat(trap.function()).contains(function(ScriptFunction.Kind.FUNCTION, "setup", "half"));
        assertThat(trap.entryPoint())
                .contains(function(ScriptFunction.Kind.INITIALIZER, "setup", "<module initialiser>"));
    }

    @Test
    void aSnippetNamesItself() {
        var trap = trapOf(() -> vm.evaluate("12 / (1 - 1)"));

        var snippet = function(ScriptFunction.Kind.SNIPPET, "<snippet>", "<snippet>");
        assertThat(trap.function()).contains(snippet);
        assertThat(trap.entryPoint()).contains(snippet);
    }

    @Test
    void aCallbackFromJavaNamesItsFunction() {
        vm.load(Source.of("ui.script", """
                fn onClick() { print(12 / 0); }
                export fn bind() { host.keeper.keep(onClick); }
                """));
        vm.call("ui", "bind");

        var trap = trapOf(() -> ((CallbackFixtures.Callback) keeper.at(0)).run());

        assertThat(trap.entryPoint()).contains(function(ScriptFunction.Kind.FUNCTION, "ui", "onClick"));
    }

    /// A recursion too deep for the thread's stack keeps only the innermost frames of the JVM's stack trace, but
    /// the trap still names the function the host called.
    @Test
    void aStackOverflowNamesTheFunctionTheHostCalled() {
        vm.load(Source.of("deep.script", """
                fn down(n: i32) -> i32 { return down(n + 1) + 1; }
                export fn dive() -> i32 { return down(0); }
                """));

        var trap = trapOf(() -> vm.call("deep", "dive"));

        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        assertThat(trap.function()).contains(function(ScriptFunction.Kind.FUNCTION, "deep", "down"));
        assertThat(trap.entryPoint()).contains(function(ScriptFunction.Kind.FUNCTION, "deep", "dive"));
    }

    @Test
    void theTrapsOfOneEntryPointCountUnderOneKey() {
        vm.load(Source.of("combat.script", """
                export fn share(parts: i32) -> i32 { return 12 / parts; }
                export fn pick(index: i32) -> string { return "abc".substring(index, index + 1); }
                """));
        var faults = new HashMap<ScriptFunction, Integer>();

        for (var attempt = 0; attempt < 3; attempt++) {
            faults.merge(
                    trapOf(() -> vm.call("combat", "share", 0)).entryPoint().orElseThrow(), 1, Integer::sum);
        }
        faults.merge(trapOf(() -> vm.call("combat", "pick", 5)).entryPoint().orElseThrow(), 1, Integer::sum);

        assertThat(faults)
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        function(ScriptFunction.Kind.FUNCTION, "combat", "share"), 3,
                        function(ScriptFunction.Kind.FUNCTION, "combat", "pick"), 1));
    }

    @Test
    void aTrapWithoutScriptFrameNamesNoFunction() {
        var trap = new ScriptTrap(TrapKind.JAVA_EXCEPTION, new IllegalStateException("no script"), _ -> null);

        assertThat(trap.function()).isEqualTo(Optional.empty());
        assertThat(trap.entryPoint()).isEqualTo(Optional.empty());
    }

    /// Java serialization keeps neither the stack trace's script frames nor the functions found in them.
    @Test
    void aSerializedTrapForgetsItsFunctions() throws IOException, ClassNotFoundException {
        vm.load(Source.of("combat.script", "export fn share(parts: i32) -> i32 { return 12 / parts; }"));
        var trap = trapOf(() -> vm.call("combat", "share", 0));
        var bytes = new ByteArrayOutputStream();
        try (var output = new ObjectOutputStream(bytes)) {
            output.writeObject(trap);
        }

        ScriptTrap copy;
        try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy = (ScriptTrap) input.readObject();
        }

        assertThat(trap.entryPoint()).isPresent();
        assertThat(copy.function()).isEmpty();
        assertThat(copy.entryPoint()).isEmpty();
        assertThat(copy.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
    }

    private static ScriptFunction function(ScriptFunction.Kind kind, String module, String name) {
        return new ScriptFunction(kind, module, name);
    }

    private static ScriptTrap trapOf(Runnable action) {
        return catchThrowableOfType(ScriptTrap.class, action::run);
    }
}
