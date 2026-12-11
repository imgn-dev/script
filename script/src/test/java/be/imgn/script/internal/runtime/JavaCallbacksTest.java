package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Functions passed to Java as host functional interfaces (milestone 6 design 5): the proxy cache of installation
/// constants, the frozen copies of capturing lambdas, the memoised freezing of shared data, the proxies of a failed
/// installation, nested entries, and exceptions of record accessors in adapters.
class JavaCallbacksTest {

    private final List<String> printed = new ArrayList<>();
    private final CallbackFixtures.Keeper keeper = new CallbackFixtures.Keeper();
    private final Vm vm = newVm();

    /// A named function, and a capture-free lambda, converted again to the same interface give the same proxy,
    /// cached in their installation constant (design 5.2 step 3); the proxy calls the function.
    @Test
    void aFunctionWithoutCapturesConvertedTwiceGivesTheSameProxy() {
        vm.load(Source.of("cached.script", """
                fn ping() { print("ping"); }
                host.keeper.keep(ping);
                host.keeper.keep(ping);
                export fn keepLambda() { host.keeper.keep(fn() => print("pong")); }
                """));
        var keepLambda = vm.function("cached", "keepLambda", Runnable.class);
        keepLambda.run();
        keepLambda.run();

        assertThat(keeper.at(1)).isSameAs(keeper.at(0));
        assertThat(keeper.at(3)).isSameAs(keeper.at(2));
        ((CallbackFixtures.Callback) keeper.at(0)).run();
        ((CallbackFixtures.Callback) keeper.at(3)).run();
        assertThat(printed).containsExactly("ping", "pong");
        VmInvariants.check(vm);
    }

    /// A function taken through a published path is the VM's value of the path (design 1.4, 7.2): converted twice
    /// to the same interface, from two modules, it gives the same proxy, cached in that value; the proxy calls
    /// what the path names at each call, a replacement included.
    @Test
    void aPublishedPathConvertedTwiceGivesTheSameProxyThatFollowsTheReplacement() {
        vm.load(Source.of("checks.script", "export global fn isSmall(n: i32) -> bool { return n < 3; }"));
        vm.load(Source.of("first.script", "host.keeper.keepCheck(isSmall);"));
        vm.load(Source.of("second.script", "host.keeper.keepCheck(isSmall);"));
        var check = (CallbackFixtures.IntCheck) keeper.at(0);

        assertThat(keeper.at(1)).isSameAs(check);
        assertThat(check.test(2)).isTrue();
        vm.permitReplacement("isSmall", "strict");
        vm.load(Source.of("strict.script", "export global fn isSmall(n: i32) -> bool { return n < 1; }"));
        assertThat(check.test(2)).isFalse();
        VmInvariants.check(vm);
    }

    /// A snippet that passes a published function to Java gives the proxy of the VM's value of the path, which
    /// no part of the snippet's unit holds: once the snippet cache evicts the snippet, its class loader is
    /// collected, and the proxy still calls the function (design 13).
    @Test
    void aProxyAnEvictedSnippetGaveOutlivesTheSnippet() throws InterruptedException {
        var small = Engine.builder()
                .snippetCacheCapacity(1)
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(CallbackFixtures.Keeper.class)
                .build()
                .newVm(printed::add);
        small.defineReadOnlyVariable("host.keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
        small.load(Source.of("checks.script", "export global fn isSmall(n: i32) -> bool { return n < 3; }"));
        var snippets = ApiAccess.factory().runtimeOf(small).snippets();
        small.evaluate("host.keeper.keepCheck(isSmall);");
        var evicted = new WeakReference<>(snippets.cachedLoaders().getFirst());

        small.evaluate("1 + 1");

        assertThat(SnippetUnloadingTest.collectUntil(() -> evicted.get() == null))
                .as("the evicted snippet's class loader should be collected: the proxy holds the path's value only")
                .isTrue();
        var check = (CallbackFixtures.IntCheck) keeper.at(0);
        assertThat(check.test(2)).isTrue();
        assertThat(check.test(5)).isFalse();
        VmInvariants.check(small);
    }

    /// A capturing lambda is frozen when converted (design 5.2 step 1): the proxy calls a copy whose captured list
    /// a later change of the module variable it was read from does not reach; each conversion is a new proxy.
    @Test
    void aCapturingLambdaGivesAFrozenCopyThatLaterChangesDoNotReach() {
        vm.load(Source.of("frozen.script", """
                var items = [1, 2];
                export fn give() {
                    let seen = items;
                    host.keeper.keepCheck(fn(n) => n < seen.length);
                }
                export fn grow() { items.add(3); }
                """));
        var give = vm.function("frozen", "give", Runnable.class);
        give.run();
        give.run();
        vm.function("frozen", "grow", Runnable.class).run();
        var check = (CallbackFixtures.IntCheck) keeper.at(0);

        assertThat(keeper.at(1)).isNotSameAs(check);
        assertThat(check.test(1)).isTrue();
        assertThat(check.test(2)).isFalse();
        VmInvariants.check(vm);
    }

    /// Freezing is identity-memoised (design 5.2 step 1): a list holding each of 40 rows twice freezes the function
    /// value, the list and each row once, 42 objects, not one per reference.
    @Test
    void sharedDataIsFrozenOnce() {
        vm.load(Source.of("shared.script", """
                export fn give() {
                    var rows: List<List<i32>> = [];
                    for i in 0..40 {
                        let row = [i];
                        rows.add(row);
                        rows.add(row);
                    }
                    let all = rows;
                    host.keeper.keepCheck(fn(n) => n < all.length + all[79][0]);
                }
                """));
        var give = vm.function("shared", "give", Runnable.class);
        var frozen = new int[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.FREEZE)) {
                frozen[0]++;
            }
        });
        try {
            give.run();
        } finally {
            RuntimeHooks.remove();
        }

        assertThat(frozen[0]).isEqualTo(42);
        var check = (CallbackFixtures.IntCheck) keeper.at(0);
        assertThat(check.test(118)).isTrue();
        assertThat(check.test(119)).isFalse();
        VmInvariants.check(vm);
    }

    /// The installation of a module that gave Java a function and then trapped fails, which retires the
    /// function's slot (design 2.5): its proxy traps with `function unavailable`, naming the failed module,
    /// created where it is called, so that its innermost script frame is the caller's, and none when Java calls
    /// it directly.
    @Test
    void aProxyOfAFailedInstallationTrapsWithFunctionUnavailable() {
        var failure = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("failing.script", """
                        fn zero() -> i32 { return 0; }
                        host.keeper.keep(fn() => print("never"));
                        print(1 / zero());
                        """)));
        assertThat(failure.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        vm.load(Source.of("caller.script", """
                export fn call() {
                    host.keeper.runFirst();
                }
                """));
        var callback = (CallbackFixtures.Callback) keeper.at(0);

        var direct = catchThrowableOfType(ScriptTrap.class, callback::run);
        var fromScript = catchThrowableOfType(ScriptTrap.class, vm.function("caller", "call", Runnable.class)::run);

        assertThat(direct.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE);
        assertThat(direct.moduleName()).isEqualTo("failing");
        assertThat(direct.scriptStackTrace()).isEmpty();
        assertThat(fromScript.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE);
        assertThat(fromScript.moduleName()).isEqualTo("failing");
        var innermost = fromScript.scriptStackTrace().getFirst();
        assertThat(List.of(innermost.moduleName(), innermost.functionName(), innermost.line()))
                .containsExactly("caller", "call", 2);
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    /// A proxy is a host entry into its VM (design 5.3): called by Java code that a script called, it is a nested
    /// entry; called by the host, an outermost one.
    @Test
    void aProxyCalledWhileAScriptRunsIsANestedEntry() {
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var nestings = new ArrayList<Integer>();
        vm.defineFunction(
                "probe.nesting",
                Runnable.class,
                () -> nestings.add(runtime.entryState().nesting()));
        vm.load(Source.of("nested.script", """
                host.keeper.keep(fn() => probe.nesting());
                export fn callFromScript() { host.keeper.runFirst(); }
                """));

        ((CallbackFixtures.Callback) keeper.at(0)).run();
        vm.function("nested", "callFromScript", Runnable.class).run();

        assertThat(nestings).containsExactly(1, 2);
        VmInvariants.check(vm);
    }

    /// An exception that a record's accessor throws while the adapter reads an argument reaches the Java caller as
    /// it is, not as a trap (design 5.2 step 2): no script code has run; the VM goes on.
    @Test
    void anExceptionOfARecordAccessorReachesJavaUnchanged() {
        vm.load(Source.of("brittle.script", "host.keeper.keepBrittleCheck(fn(b) => b.value > 0);\n"));
        var check = (CallbackFixtures.BrittleCheck) keeper.at(0);

        assertThatThrownBy(() -> check.test(new CallbackFixtures.Brittle(-1)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("a brittle record refused its value");
        assertThat(check.test(new CallbackFixtures.Brittle(1))).isTrue();
        VmInvariants.check(vm);
    }

    /// An interface whose method it inherits from a non-public interface, out of the engine's reach, maps as
    /// any other (design 5.1): the engine that declares it builds, warming its proxy up through the public
    /// interface; a named function and a lambda convert to it; the null check of an argument names the public
    /// interface.
    @SuppressWarnings("NullAway")
    @Test
    void anInterfaceInheritingItsMethodFromANonPublicOneConverts() {
        var engine = Engine.builder()
                .declareClass(CallbackFixtures.Notice.class)
                .declareClass(CallbackFixtures.Keeper.class)
                .build();
        var noticing = engine.newVm(printed::add);
        noticing.defineReadOnlyVariable("host.keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
        noticing.load(Source.of("notices.script", """
                fn shout(text: string) { print("${text}!"); }
                host.keeper.keepNotice(shout);
                host.keeper.keepNotice(fn(text) => print("${text}?"));
                """));
        var shout = (CallbackFixtures.Notice) keeper.at(0);
        var ask = (CallbackFixtures.Notice) keeper.at(1);

        shout.notice("hey");
        ask.notice("you");

        assertThat(printed).containsExactly("hey!", "you?");
        assertThatThrownBy(() -> ask.notice(null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1 of " + CallbackFixtures.Notice.class.getName() + ".notice is null, but the "
                        + "script function it calls takes a 'string', which is not nullable");
        VmInvariants.check(noticing);
    }

    private Vm newVm() {
        var engine = Engine.builder()
                .declareStruct(CallbackFixtures.Brittle.class)
                .declareClass(CallbackFixtures.Callback.class)
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(CallbackFixtures.BrittleCheck.class)
                .declareClass(CallbackFixtures.Keeper.class)
                .build();
        var newVm = engine.newVm(printed::add);
        newVm.defineReadOnlyVariable("host.keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
        return newVm;
    }
}
