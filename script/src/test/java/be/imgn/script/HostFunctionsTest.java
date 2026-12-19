package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.testsuite.fixtures.Position;
import be.imgn.script.testsuite.fixtures.Stats;
import java.io.Serial;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntBinaryOperator;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Host functions and the engine's definitions (milestone 2 design 1.3, 3.3, 4.1 and 9): both forms of
/// `defineFunction`, the type and interface rules, redefinition, traps, and calls back into the VM.
class HostFunctionsTest {

    /// The end of the message that refuses a type when the engine builder has no lookup (design 5.15).
    private static final String NO_LOOKUP =
            ", and the engine builder has no lookup that could open it to scripts (Engine.Builder.lookup)";

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.create();
    private final Vm vm = engine.newVm(printed::add);

    @Test
    void aFunctionDefinedByAMethodHandleIsCalledWithExactTypes() {
        vm.defineFunction("multiply", handle("multiply", MethodType.methodType(int.class, int.class, int.class)));
        vm.defineFunction(
                "text.describe",
                handle(
                        "describe",
                        MethodType.methodType(String.class, int.class, float.class, boolean.class, String.class)));

        vm.load(Source.of("game.script", "print(multiply(6, 7));\nprint(text.describe(1, 0.5, true, \"x\"));"));

        assertThat(printed).containsExactly("42", "1 0.5 true x");
    }

    @Test
    void aFunctionDefinedByAHostInterfaceIsCalledWithExactTypes() {
        vm.defineFunction("scale", Scale.class, (value, factor) -> value * factor);
        vm.defineFunction("add", IntBinaryOperator.class, Integer::sum);
        var calls = new AtomicInteger();
        vm.defineFunction("tick", Runnable.class, calls::incrementAndGet);

        vm.load(Source.of("game.script", "print(scale(1.5, 2.0));\nprint(add(2, 3));\ntick();\ntick();"));

        assertThat(printed).containsExactly("3.0", "5");
        assertThat(calls).hasValue(2);
    }

    @Test
    void anInterfaceWhoseOtherAbstractMethodsMatchObjectMethodsIsAccepted() {
        vm.defineFunction("bonus", BonusWithEquals.class, () -> 3);
        vm.defineFunction("malus", MalusWithDefault.class, () -> 1);

        vm.load(Source.of("game.script", "print(bonus() - malus());"));

        assertThat(printed).containsExactly("2");
    }

    /// An interface whose method it inherits from a non-public interface, out of the engine's reach, is a host
    /// interface: a host function implemented through it, on the VM or on the engine, is called; an exported
    /// function is called through it.
    @Test
    void anInterfaceInheritingItsMethodFromANonPublicOneIsAHostInterface() {
        var noticing = Engine.builder()
                .defineFunction("log.engine", CallbackFixtures.Notice.class, text -> printed.add("engine " + text))
                .build()
                .newVm(printed::add);
        noticing.defineFunction("log.vm", CallbackFixtures.Notice.class, text -> printed.add("vm " + text));
        noticing.load(Source.of("game.script", """
                log.engine("a");
                log.vm("b");
                export fn shout(text: string) { print("${text}!"); }
                """));

        noticing.function("game", "shout", CallbackFixtures.Notice.class).notice("c");

        assertThat(printed).containsExactly("engine a", "vm b", "c!");
    }

    @Test
    void typesWithoutAScriptTypeAreRejected() {
        assertThatThrownBy(() -> vm.defineFunction("f", MethodHandles.identity(double.class)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("host function 'f' cannot take a parameter of the Java type double (parameter 1): only "
                        + "int, long, float, boolean, String, the classes declared on the engine, the records declared "
                        + "or mapped as structs and, as a return type, void map to script types, and as a parameter, "
                        + "arrays and lists of those");
        assertThatThrownBy(() -> vm.defineFunction("f", MethodHandles.identity(Object.class)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("java.lang.Object (parameter 1)");
        assertThatThrownBy(() -> vm.defineFunction("f", MethodHandles.constant(Integer.class, 1)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("host function 'f' cannot return the Java type java.lang.Integer: ");
        assertThatThrownBy(() -> vm.defineFunction("f", MethodHandles.constant(double.class, 1.0)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot return the Java type double");
        assertThatThrownBy(() -> vm.defineFunction("f", MethodHandles.constant(Long.class, 1L)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("host function 'f' cannot return the Java type java.lang.Long: ");
        assertThat(definitions()).isEmpty();
    }

    @Test
    void interfacesThatAreNotHostInterfacesAreRejected() {
        assertThatThrownBy(() -> vm.defineFunction("f", Hidden.class, () -> 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "cannot use " + Hidden.class.getName() + " as a host interface: it is not public" + NO_LOOKUP);
        assertThatThrownBy(() -> vm.defineFunction("f", Closed.class, new ClosedImplementation()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith(": it is sealed");
        assertThatThrownBy(() -> vm.defineFunction("f", TwoMethods.class, new TwoMethodsImplementation()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith(": it has 2 abstract methods, not exactly one");
        assertThatThrownBy(() -> vm.defineFunction("f", String.class, "not an interface"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot use java.lang.String as a host interface: it is not an interface");
        assertThatThrownBy(() -> vm.defineFunction("f", Supplier.class, () -> "erased"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("host function 'f' cannot return the Java type java.lang.Object: only int, long, float, "
                        + "boolean, String, the classes declared on the engine, the records declared or mapped as "
                        + "structs and, as a return type, void map to script types");
        assertThat(definitions()).isEmpty();
    }

    @SuppressWarnings("NullAway")
    @Test
    void argumentsAreChecked() {
        var add = handle("multiply", MethodType.methodType(int.class, int.class, int.class));

        assertThatThrownBy(() -> vm.defineFunction(null, add)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineFunction("f", (MethodHandle) null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineFunction("f", (Class<Runnable>) null, () -> {}))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineFunction("f", Runnable.class, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineFunction("math.twice", add))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'math.twice' is not a valid global name: 'math' is a built-in name");
        assertThatThrownBy(() -> vm.defineFunction("a..b", Runnable.class, () -> {}))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThat(definitions()).isEmpty();
    }

    /// A redefinition with the same signature retargets the function's call site: a module installed before calls
    /// the new implementation, even from a call that is running while the redefinition happens.
    @Test
    void aRedefinitionWithTheSameSignatureRetargetsEveryCall() {
        vm.defineFunction("bonus", IntSupplier.class, () -> 1);
        vm.defineFunction("raise", Runnable.class, () -> vm.defineFunction("bonus", IntSupplier.class, () -> 2));
        vm.load(Source.of(
                "game.script",
                "export fn current() -> i32 { return bonus(); }\nprint(bonus());\nraise();\n" + "print(bonus());"));
        var current = vm.function("game", "current", IntSupplier.class);
        assertThat(current.getAsInt()).isEqualTo(2);

        vm.defineFunction("bonus", IntSupplier.class, () -> 3);

        assertThat(current.getAsInt()).isEqualTo(3);
        assertThat(printed).containsExactly("1", "2");
    }

    @Test
    void anIncompatibleRedefinitionIsRejectedWhileAModuleDependsOnIt() {
        vm.defineFunction("bonus", IntSupplier.class, () -> 1);
        vm.load(Source.of("game.script", "fn show() { print(bonus()); }"));

        assertThatThrownBy(() -> vm.defineFunction("bonus", Scale.class, (value, factor) -> value))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot redefine 'bonus' from 'fn() -> i32' to 'fn(f32, f32) -> f32': module 'game' depends"
                        + " on it");
        assertThatThrownBy(() -> vm.defineVariable("bonus", ScriptType.I32, 1))
                .hasMessage("cannot redefine 'bonus' from 'fn() -> i32' to 'i32': module 'game' depends on it");
        assertThatThrownBy(() -> vm.defineFunction("bonus", Runnable.class, () -> {}))
                .hasMessage("cannot redefine 'bonus' from 'fn() -> i32' to 'fn()': module 'game' depends on it");
    }

    @Test
    void anIncompatibleRedefinitionWithoutDependantsRetiresTheOldDefinition() {
        vm.defineFunction("bonus", IntSupplier.class, () -> 1);
        var compiled = engine.compile(Source.of("game.script", "print(bonus());"), vm.definitions());

        vm.defineFunction("bonus", Scale.class, (value, factor) -> value + factor);

        var exception = catchThrowableOfType(DefinitionsChangedException.class, () -> vm.install(compiled));
        assertThat(exception)
                .hasMessage("global 'bonus' changed from 'fn() -> i32' to 'fn(f32, f32) -> f32' since the module was "
                        + "compiled");
        vm.load(Source.of("other.script", "print(bonus(1.0, 2.0));"));
        assertThat(printed).containsExactly("3.0");
    }

    @Test
    void variableRejectsAFunction() {
        vm.defineFunction("tick", Runnable.class, () -> {});

        assertThatThrownBy(() -> vm.variable("tick"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'tick' is not a global variable: it is a function");
    }

    /// The module registers as a dependant before its initialiser runs, so a host function it calls cannot retire
    /// a definition it is linked to (design 2.5); the rejection reaches the script as a trap.
    @Test
    void aRedefinitionFromInsideAnInitialiserIsRejected() {
        vm.defineVariable("gold", ScriptType.I32, 1);
        vm.defineFunction("mutate", Runnable.class, () -> vm.defineVariable("gold", ScriptType.F32, 1.0f));

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("shop.script", "print(gold);\nmutate();")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap.getCause())
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot redefine 'gold' from 'i32' to 'f32': module 'shop' depends on it");
        assertThat(trap.scriptStackTrace().getFirst().line()).isEqualTo(2);
        vm.defineVariable("gold", ScriptType.F32, 2.0f);
        assertThat(vm.variable("gold").getFloat()).isEqualTo(2.0f);
    }

    @Test
    void aNestedLoadOfTheSameModuleNameIsRejected() {
        vm.defineFunction("reload", Runnable.class, () -> vm.load(Source.of("shop.script", "print(2);")));

        var trap =
                catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("shop.script", "print(1);\nreload();")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap.getCause())
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("a module named 'shop' is being installed");
        assertThat(printed).containsExactly("1");
    }

    /// A trap from a host function takes its own stack trace, not the exception's, which can be empty.
    @Test
    void aJavaExceptionTrapsAtTheCallingLineEvenWithoutAStackTrace() {
        var failure = new StacklessFailure();
        vm.defineFunction("explode", Runnable.class, () -> {
            throw failure;
        });

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(Source.of("rules.script", "fn check() {\n    explode();\n}\ncheck();")));

        assertThat(failure.getStackTrace()).isEmpty();
        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap)
                .hasMessage("java exception: " + StacklessFailure.class.getName() + ": broken")
                .hasCause(failure);
        assertThat(trap.moduleName()).isEqualTo("rules");
        assertThat(trap.scriptStackTrace())
                .containsExactly(
                        new ScriptStackFrame("rules", "rules.script", "check", 2),
                        new ScriptStackFrame("rules", "rules.script", "<module initialiser>", 4));
    }

    @Test
    void aNullStringResultTrapsAtTheCallingLine() {
        vm.defineFunction("name", Name.class, () -> null);

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("hud.script", "print(1);\nprint(name());")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_RETURNED_NULL);
        assertThat(trap).hasMessage("java returned null").hasNoCause();
        assertThat(trap.scriptStackTrace().getFirst())
                .isEqualTo(new ScriptStackFrame("hud", "hud.script", "<module initialiser>", 2));
        assertThat(printed).containsExactly("1");
    }

    /// A host function that calls back into the VM lets a trap of that nested entry through unchanged.
    @Test
    void aTrapThrownByAHostFunctionPassesThrough() {
        vm.defineFunction("loadBroken", Runnable.class, () -> vm.load(Source.of("broken.script", "print(1 / 0);")));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("loader.script", "loadBroken();")));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.moduleName()).isEqualTo("broken");
        assertThat(trap.scriptStackTrace())
                .extracting(ScriptStackFrame::moduleName)
                .containsExactly("broken", "loader");
    }

    /// A JVM error is not a trap: it leaves the installation unchanged, and the module is neither installed nor a
    /// dependant (plan amendment 9).
    @Test
    void aJvmErrorFromAHostFunctionFreesTheNameAndTheDependencies() {
        vm.defineVariable("gold", ScriptType.I32, 1);
        var failing = new AtomicInteger(1);
        vm.defineFunction("check", Runnable.class, () -> {
            if (failing.getAndDecrement() > 0) {
                throw new HostError();
            }
        });
        var source = Source.of("shop.script", "print(gold);\ncheck();\nprint(2);");

        assertThatThrownBy(() -> vm.load(source)).isExactlyInstanceOf(HostError.class);

        vm.defineVariable("gold", ScriptType.F32, 1.5f);
        vm.load(source);
        assertThat(printed).containsExactly("1", "1.5", "2");
    }

    @Test
    void theEnginesDefinitionsAreSharedByItsVmsAndNotRecordedAsDependencies() {
        var calls = new AtomicInteger();
        var shared = Engine.builder()
                .defineConstant("rules.maximum", ScriptType.I32, 5)
                .defineFunction("dice.add", IntBinaryOperator.class, (left, right) -> {
                    calls.incrementAndGet();
                    return left + right;
                })
                .build();
        var first = shared.newVm(printed::add);
        var second = shared.newVm(printed::add);
        var compiled =
                shared.compile(Source.of("game.script", "print(dice.add(rules.maximum, 1));"), first.definitions());

        first.install(compiled);
        second.install(compiled);
        second.load(Source.of("other.script", "print(dice.add(1, 1));"));

        assertThat(compiled.compilationResult().dependencies()).isEmpty();
        assertThat(printed).containsExactly("6", "6", "2");
        assertThat(calls).hasValue(3);
        assertThat(ApiAccess.factory().runtimeOf(first).globals().scope().definitions())
                .extracting(DefinitionRecord::path, DefinitionRecord::engineLevel)
                .containsExactly(tuple("rules.maximum", true), tuple("dice.add", true));
    }

    /// An engine's host function takes and returns records (milestone 4 design 8.2): its one call site serves every
    /// VM, each call building its own argument record and reading the record it gets back.
    @Test
    void anEnginesHostFunctionTakesAndReturnsRecordsForEveryVm() {
        var shared = Engine.builder()
                .mapRecord(Position.class, "vec3")
                .declareStruct(Stats.class)
                .defineFunction(
                        "shift", handle("shift", MethodType.methodType(Position.class, Position.class, Stats.class)))
                .build();
        var first = shared.newVm(printed::add);
        var second = shared.newVm(printed::add);
        var source = """
                fn shifted(by: i32) -> vec3 {
                    return shift(vec3(1.0, 2.0, 3.0), Stats { hp: by, mana: 2 * by });
                }
                """;
        first.load(Source.of("game.script", source + "print(shifted(1));"));
        second.load(Source.of(
                "game.script", source + "print(shifted(10));\nprint(shift(shifted(1), Stats { hp: 0, mana: 0 }).z);"));

        assertThat(printed).containsExactly("vec3(2.0, 4.0, 3.0)", "vec3(11.0, 22.0, 3.0)", "3.0");
    }

    /// A builder maps a host function's types when it is defined: a record declared or mapped only later has no
    /// script type yet.
    @Test
    void aBuildersHostFunctionUsesOnlyTheRecordsDeclaredBeforeIt() {
        var builder = Engine.builder();
        var shift = handle("shift", MethodType.methodType(Position.class, Position.class, Stats.class));

        assertThatThrownBy(() -> builder.defineFunction("shift", shift))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("host function 'shift' cannot take a parameter of the Java type "
                        + Position.class.getName() + " (parameter 1): ");
        builder.mapRecord(Position.class, "vec3");
        assertThatThrownBy(() -> builder.defineFunction("shift", shift))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("host function 'shift' cannot take a parameter of the Java type "
                        + Stats.class.getName() + " (parameter 2): ");
        builder.declareStruct(Stats.class).defineFunction("shift", shift);
        // Each engine the builder builds has struct types of its own, against which the function's signature is mapped.
        for (var built : List.of(builder.build(), builder.build())) {
            built.newVm(printed::add)
                    .load(Source.of("game.script", "print(shift(vec3(0.0, 0.0, 0.0), Stats { hp: 1, mana: 1 }));"));
        }
        assertThat(printed).containsExactly("vec3(1.0, 1.0, 0.0)", "vec3(1.0, 1.0, 0.0)");
    }

    @Test
    void aVmCannotRedefineTheEnginesDefinitions() {
        var configured = Engine.builder()
                .defineConstant("rules.maximum", ScriptType.I32, 5)
                .defineFunction("roll", IntSupplier.class, () -> 4)
                .build();
        var configuredVm = configured.newVm(printed::add);

        assertThatThrownBy(() -> configuredVm.defineConstant("rules.maximum", ScriptType.I32, 5))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'rules.maximum': the engine defines it, and a VM cannot redefine the "
                        + "engine's definitions");
        assertThatThrownBy(() -> configuredVm.defineFunction("roll", IntSupplier.class, () -> 6))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("cannot define 'roll': the engine defines it");
        assertThatThrownBy(() -> configuredVm.defineVariable("rules", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageContaining("namespace");
        assertThatThrownBy(() -> configuredVm.defineVariable("roll.sides", ScriptType.I32, 6))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'roll' is a definition");
        assertThatThrownBy(() -> configuredVm.variable("rules.maximum"))
                .hasMessage("'rules.maximum' is not a global variable: it is a constant");
        assertThatThrownBy(() -> configuredVm.variable("roll"))
                .hasMessage("'roll' is not a global variable: it is a function");
        configuredVm.defineVariable("rules.minimum", ScriptType.I32, 1);
        configuredVm.load(Source.of("game.script", "print(roll() + rules.maximum + rules.minimum);"));
        assertThat(printed).containsExactly("10");
    }

    @Test
    void aBuilderStatesOneConfiguration() {
        var builder = Engine.builder().defineConstant("rules.maximum", ScriptType.I32, 5);

        assertThatThrownBy(() -> builder.defineConstant("rules.maximum", ScriptType.I32, 5))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("'rules.maximum' is already defined by this engine builder");
        assertThatThrownBy(() -> builder.defineFunction("rules.maximum", Runnable.class, () -> {}))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.defineConstant("rules", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageContaining("namespace");
        assertThatThrownBy(() -> builder.defineFunction("rules.maximum.twice", Runnable.class, () -> {}))
                .isExactlyInstanceOf(IllegalStateException.class);
    }

    @Test
    void aBuilderChecksItsArguments() {
        var builder = Engine.builder();

        assertThatThrownBy(() -> builder.defineConstant("if", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'if' is not a valid global name: 'if' is a keyword");
        assertThatThrownBy(() -> builder.defineConstant("x", ScriptType.VOID, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.defineConstant("x", ScriptType.F32, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.defineFunction("x", MethodHandles.identity(double.class)))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.defineFunction("x", Hidden.class, () -> 1))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThat(builder.build().newVm(printed::add).definitions()).hasToString("VmDefinitions[definitions=0]");
    }

    @Test
    void anEngineKeepsTheDefinitionsItsBuilderHadWhenItWasBuilt() {
        var builder = Engine.builder().defineConstant("early", ScriptType.I32, 1);
        var before = builder.build();

        builder.defineConstant("late", ScriptType.I32, 2);
        var after = builder.build();

        assertThatThrownBy(() -> before.newVm(printed::add).load(Source.of("game.script", "print(late);")))
                .isInstanceOf(CompilationException.class);
        after.newVm(printed::add).load(Source.of("game.script", "print(early + late);"));
        assertThat(printed).containsExactly("3");
    }

    private List<DefinitionRecord> definitions() {
        return ApiAccess.factory().runtimeOf(vm).globals().scope().definitions();
    }

    private static MethodHandle handle(String name, MethodType type) {
        try {
            return MethodHandles.lookup().findStatic(HostFunctionsTest.class, name, type);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static int multiply(int left, int right) {
        return left * right;
    }

    /// Returns `position` moved by `stats.hp` along x and `stats.mana` along y.
    static Position shift(Position position, Stats stats) {
        return new Position(position.x() + stats.hp(), position.y() + stats.mana(), position.z());
    }

    static String describe(int level, float ratio, boolean ready, String name) {
        return level + " " + ratio + " " + ready + " " + name;
    }

    /// A host interface with `f32` parameters, which no JDK functional interface has.
    public interface Scale {
        float scale(float value, float factor);
    }

    /// A host interface whose `string` result needs an interface of its own.
    public interface Name {
        @Nullable
        String name();
    }

    /// A host interface that redeclares `equals`, which does not count as an abstract method (JLS 9.8).
    public interface BonusWithEquals {
        int bonus();

        @Override
        boolean equals(Object other);
    }

    /// A host interface with a default method besides its abstract one.
    public interface MalusWithDefault {
        int malus();

        default int doubled() {
            return 2 * malus();
        }
    }

    interface Hidden {
        int value();
    }

    public sealed interface Closed permits ClosedImplementation {
        int value();
    }

    static final class ClosedImplementation implements Closed {
        @Override
        public int value() {
            return 1;
        }
    }

    public interface TwoMethods {
        int first();

        int second();
    }

    static final class TwoMethodsImplementation implements TwoMethods {
        @Override
        public int first() {
            return 1;
        }

        @Override
        public int second() {
            return 2;
        }
    }

    /// A JVM error that a host function throws, which is not a trap.
    static final class HostError extends Error {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    /// An exception without a stack trace, as the JVM can throw for exceptions it preallocates.
    static final class StacklessFailure extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        StacklessFailure() {
            super("broken", null, false, false);
        }
    }
}
