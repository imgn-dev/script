package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntBinaryOperator;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Host calls into scripts (milestone 2 design 5): typed entry points through `vm.function`, boxed calls through
/// `vm.call`, what is callable, and the host entry around each call.
@ParameterizedClass
@EnumSource(Metering.class)
class HostCallsTest {

    /// The end of the message that refuses a type when the engine builder has no lookup (design 5.15).
    private static final String NO_LOOKUP =
            ", and the engine builder has no lookup that could open it to scripts (Engine.Builder.lookup)";

    /// What the refusal of a function the host cannot call points to (milestone 9 design 2.4).
    private static final String HINT = "; call it with Vm.console(), or see the VM's state with Vm.inspect()";

    private final Metering metering;

    private final List<String> printed = new ArrayList<>();
    private final Vm vm;

    HostCallsTest(Metering metering) {
        this.metering = metering;
        vm = metering.builder().build().newVm(printed::add);
    }

    @Test
    void anExportedFunctionCanBeCalled() {
        load("export fn add(a: i32, b: i32) -> i32 { return a + b; }");

        var add = vm.function("game", "add", IntBinaryOperator.class);

        assertThat(add.applyAsInt(2, 3)).isEqualTo(5);
    }

    @Test
    void everyScriptTypeIsPassedAndReturnedUnboxed() {
        load("""
                export fn describe(n: i32, x: f32, flag: bool, text: string) -> string {
                    return "${n} ${x} ${flag} ${text}";
                }
                export fn half(x: f32) -> f32 { return x / 2.0; }
                export fn isEven(n: i32) -> bool { return n % 2 == 0; }
                """);

        assertThat(vm.function("game", "describe", Describe.class).describe(1, 0.5f, true, "x"))
                .isEqualTo("1 0.5 true x");
        assertThat(vm.function("game", "half", Half.class).half(3f)).isEqualTo(1.5f);
        assertThat(vm.function("game", "isEven", IsEven.class).isEven(4)).isTrue();
    }

    @Test
    void aVoidMethodDiscardsTheResult() {
        load("export fn record(n: i32) -> i32 { print(n); return n * 2; }");

        vm.function("game", "record", IntConsumer.class).accept(7);

        assertThat(printed).containsExactly("7");
    }

    @Test
    void onlyExportedFunctionsOfInstalledModulesAreFound() {
        load("fn hidden() { }\nexport fn shown(x: f32) -> f32 { hidden(); return x; }");

        assertThatThrownBy(() -> vm.function("game", "hidden", Runnable.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'game' has no exported function 'hidden'");
        assertThatThrownBy(() -> vm.function("game", "missing", Runnable.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'game' has no exported function 'missing'");
        assertThatThrownBy(() -> vm.function("other", "shown", Half.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'other' is installed");
        assertThatThrownBy(() -> vm.call("game", "hidden"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'game' has no exported function 'hidden'");
        assertThatThrownBy(() -> vm.call("other", "shown", 1f))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'other' is installed");
    }

    /// An exported function taking a struct stays callable from scripts, but the host cannot pass a struct
    /// (milestone 4 design 8.3): both ways of calling it name the function and the type.
    @Test
    void aFunctionTakingAStructCannotBeCalledFromTheHost() {
        load("""
                export struct Point { x: i32, y: i32 }
                export fn sum(scale: i32, p: Point) -> i32 { return (p.x + p.y) * scale; }
                print(sum(2, Point { x: 1, y: 2 }));
                """);

        assertThat(printed).containsExactly("6");
        var message = "function 'sum' cannot be called from the host: its type 'Point' has no record" + HINT;
        assertThatThrownBy(() -> vm.function("game", "sum", IntBinaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> vm.call("game", "sum", 1, 2))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    /// An exported function taking a sum type is rejected by the host the same way, by its layout.
    @Test
    void aFunctionTakingASumTypeCannotBeCalledFromTheHost() {
        load("""
                export enum Outcome { Hit(i32), Miss }
                export fn damage(scale: i32, outcome: Outcome) -> i32 {
                    if outcome == Outcome.Miss { return 0; }
                    return scale;
                }
                print(damage(2, Outcome.Hit(3)));
                """);

        assertThat(printed).containsExactly("2");
        var message =
                "function 'damage' cannot be called from the host: its type 'Outcome' cannot cross to the host" + HINT;
        assertThatThrownBy(() -> vm.function("game", "damage", IntBinaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> vm.call("game", "damage", 1, 2))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    /// An exported function taking an `Option` takes an [Optional] from the host, converted to the script's value
    /// (design 5.19); a typed host interface must declare an `Optional` where the function takes an `Option`.
    @Test
    void aFunctionTakingAnOptionIsCalledWithAnOptional() {
        load("""
                export fn bonus(scale: i32, extra: Option<i32>) -> i32 {
                    if extra == Some(1) { return scale + 1; }
                    return scale;
                }
                print(bonus(2, Some(1)));
                """);

        assertThat(printed).containsExactly("3");
        assertThat(vm.call("game", "bonus", 2, Optional.of(1))).isEqualTo(3);
        assertThat(vm.call("game", "bonus", 2, Optional.empty())).isEqualTo(2);
        assertThatThrownBy(() -> vm.call("game", "bonus", 1, 2))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("argument 2 ('extra') of function 'bonus' of module 'game' must be an Optional for type "
                        + "'Option<i32>', not java.lang.Integer");
        assertThatThrownBy(() -> vm.function("game", "bonus", IntBinaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot call function 'bonus' of module 'game' through "
                        + "java.util.function.IntBinaryOperator: parameter 2 ('extra'): a value of type 'Option<i32>' "
                        + "cannot cross as int");
    }

    /// An exported function whose signature holds a collection, as a parameter or as its result, takes and returns
    /// it as a copy (design 5.19). One taking a struct that holds a collection is refused: such a struct is the
    /// module's own, with no record (milestone 5 design 9).
    @Test
    void aFunctionWhoseSignatureHoldsACollectionIsCalledWithCopies() {
        load("""
                export struct Bag { count: i32, items: List<i32> }
                export fn count(scale: i32, items: List<i32>) -> i32 { return scale * items.length; }
                export fn same(scale: i32, items: Array<string>) -> Array<string> { return items; }
                export fn total(scale: i32, bag: Bag) -> i32 { return bag.count * scale; }
                print(1);
                """);

        assertThat(printed).containsExactly("1");
        assertThat(vm.call("game", "count", 2, List.of(7, 8))).isEqualTo(4);
        assertThat(vm.call("game", "same", 1, new String[] {"a", "b"})).isEqualTo(List.of("a", "b"));
        assertThatThrownBy(() -> vm.call("game", "count", 1, 2))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("argument 2 ('items') of function 'count' of module 'game' must be a Java array or a "
                        + "Collection for type 'List<i32>', not java.lang.Integer");
        var message = "function 'total' cannot be called from the host: its type 'Bag' has no record" + HINT;
        assertThatThrownBy(() -> vm.function("game", "total", IntBinaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> vm.call("game", "total", 1, 2))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    /// An exported function whose signature holds a function type, as a parameter, as its result or in a
    /// struct, is rejected by `vm.function` and `vm.call` (milestone 6 design 10.1): no Java type stands for
    /// it.
    @Test
    void aFunctionWhoseSignatureHoldsAFunctionTypeCannotBeCalledFromTheHost() {
        load("""
                export struct Rule { scale: i32, apply: fn(i32) -> i32 }
                fn twice(x: i32) -> i32 { return x * 2; }
                export fn apply(scale: i32, f: fn(i32) -> i32) -> i32 { return f(scale); }
                export fn pick(scale: i32, other: i32) -> fn(i32) -> i32 { return twice; }
                export fn run(scale: i32, rule: Rule) -> i32 { return rule.apply(scale); }
                print(apply(2, twice));
                """);

        assertThat(printed).containsExactly("4");
        var refusals = List.of(
                List.of("apply", "fn(i32) -> i32", "cannot cross to the host"),
                List.of("pick", "fn(i32) -> i32", "cannot cross to the host"),
                List.of("run", "Rule", "has no record"));
        for (var refusal : refusals) {
            var function = refusal.getFirst();
            var message = "function '" + function + "' cannot be called from the host: its type '" + refusal.get(1)
                    + "' " + refusal.get(2) + HINT;
            assertThatThrownBy(() -> vm.function("game", function, IntBinaryOperator.class))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
            assertThatThrownBy(() -> vm.call("game", function, 1, 2))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
        }
    }

    /// An exported function whose signature holds a `Subscription`, as a parameter, as its result or in a struct,
    /// is rejected by `vm.function` and `vm.call` (milestone 6 design 9.3): a handle is not returned to the host.
    @Test
    void aFunctionWhoseSignatureHoldsASubscriptionCannotBeCalledFromTheHost() {
        var eventVm =
                metering.builder().declareEvent("tick", ScriptType.F32).build().newVm(printed::add);
        eventVm.load(Source.of("game.script", """
                export struct Held { scale: i32, subscription: Subscription }
                export fn stop(scale: i32, s: Subscription) -> i32 { s.cancel(); return scale; }
                export fn begin(scale: i32, other: i32) -> Subscription {
                    return events.tick.subscribe(fn(dt) => print("tick"));
                }
                export fn keep(scale: i32, held: Held) -> i32 { return held.scale; }
                print(stop(2, begin(1, 1)));
                """));

        assertThat(printed).containsExactly("2");
        var refusals = List.of(
                List.of("stop", "Subscription", "cannot cross to the host"),
                List.of("begin", "Subscription", "cannot cross to the host"),
                List.of("keep", "Held", "has no record"));
        for (var refusal : refusals) {
            var function = refusal.getFirst();
            var message = "function '" + function + "' cannot be called from the host: its type '" + refusal.get(1)
                    + "' " + refusal.get(2) + HINT;
            assertThatThrownBy(() -> eventVm.function("game", function, IntBinaryOperator.class))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
            assertThatThrownBy(() -> eventVm.call("game", function, 1, 2))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
        }
    }

    /// The module class's generated methods (the initialiser, its parts and the variables' initialisers) have names
    /// that are not identifiers: they are rejected before any lookup, so even for a module that does not exist.
    @Test
    void namesThatAreNotIdentifiersAreRejectedBeforeAnyLookup() {
        load("var score = 1;\nexport fn current() -> i32 { return score; }");

        for (var name : List.of("$initialize", "$initialize$part1", "$init$score", "fn", "_", "", "a.b")) {
            var message = "'" + name + "' is not the name of a script function: it must be an identifier and not a "
                    + "keyword";
            assertThatThrownBy(() -> vm.function("game", name, Runnable.class))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
            assertThatThrownBy(() -> vm.function("missing", name, Runnable.class))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
            assertThatThrownBy(() -> vm.call("game", name))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
            assertThatThrownBy(() -> vm.call("missing", name))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
        }
    }

    @Test
    void aSignatureMismatchSaysWhatDiffers() {
        load("export fn shown(x: f32) -> f32 { return x; }\nexport fn tick() { }\n"
                + "export fn add(a: i32, b: i32) -> i32 { return a + b; }");

        assertThatThrownBy(() -> vm.function("game", "shown", IntUnaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot call function 'shown' of module 'game' through java.util.function.IntUnaryOperator:"
                        + " parameter 1 ('x') of type 'f32' must be float, not int");
        assertThatThrownBy(() -> vm.function("game", "tick", IntSupplier.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot call function 'tick' of module 'game' through "
                        + "java.util.function.IntSupplier: its method getAsInt returns a value, and the function none");
        assertThatThrownBy(() -> vm.function("game", "add", IntUnaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith(": its method applyAsInt takes 1 parameter, and the function 2");
        assertThatThrownBy(() -> vm.function("game", "shown", Supplier.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith(": its method get takes 0 parameters, and the function 1");
        assertThatThrownBy(() -> vm.function("game", "add", IntBinaryFloatOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith(": the result of type 'i32' must be int, not float");
    }

    @Test
    void interfacesThatAreNotHostInterfacesAreRejected() {
        load("export fn tick() { }");

        assertThatThrownBy(() -> vm.function("game", "tick", Hidden.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "cannot use " + Hidden.class.getName() + " as a host interface: it is not public" + NO_LOOKUP);
        assertThatThrownBy(() -> vm.function("game", "tick", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot use java.lang.String as a host interface: it is not an interface");
    }

    /// A module is callable once its top-level statements have run (design 5.2): a host function they call cannot
    /// reach the module's functions yet.
    @Test
    void aModuleIsNotCallableWhileItsTopLevelStatementsRun() {
        var failures = new ArrayList<String>();
        vm.defineFunction("tryCalls", Runnable.class, () -> {
            failures.add(catchThrowableOfType(
                            IllegalArgumentException.class, () -> vm.function("game", "answer", IntSupplier.class))
                    .getMessage());
            failures.add(catchThrowableOfType(IllegalArgumentException.class, () -> vm.call("game", "answer"))
                    .getMessage());
        });

        load("export fn answer() -> i32 { return 42; }\ntryCalls();");

        var message = "module 'game' is being installed: its functions can be called once its top-level statements "
                + "have run";
        assertThat(failures).containsExactly(message, message);
        assertThat(vm.function("game", "answer", IntSupplier.class).getAsInt()).isEqualTo(42);
        assertThat(vm.call("game", "answer")).isEqualTo(42);
    }

    /// A host function called by a script may call back into the VM's script functions (design 3.3).
    @Test
    void aHostFunctionCanCallScriptFunctions() {
        load("export fn twice(n: i32) -> i32 { return n * 2; }");
        vm.defineFunction("viaCall", IntUnaryOperator.class, n -> (int) requireNonNull(vm.call("game", "twice", n)));
        var twice = vm.function("game", "twice", IntUnaryOperator.class);
        vm.defineFunction("viaEntryPoint", IntUnaryOperator.class, twice);

        vm.load(Source.of("caller.script", "print(viaCall(3) + viaEntryPoint(4));"));

        assertThat(printed).containsExactly("14");
    }

    @Test
    void aStackOverflowInACallBecomesATrap() {
        load("export fn down(n: i32) -> i32 { return down(n + 1) + 1; }");
        var down = vm.function("game", "down", IntUnaryOperator.class);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> down.applyAsInt(0));
        var boxedTrap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("game", "down", 0));

        for (var each : List.of(trap, boxedTrap)) {
            assertThat(each.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
            if (metering == Metering.METERED) {
                // A metered engine counts the depth, and traps before the stack overflows (milestone 8 design 5).
                assertThat(each.getCause()).isNull();
            } else {
                assertThat(each.getCause()).isInstanceOf(StackOverflowError.class);
            }
            assertThat(each.scriptStackTrace())
                    .isNotEmpty()
                    .allSatisfy(frame -> assertThat(frame.functionName()).isEqualTo("down"));
        }
    }

    @Test
    void aTrapInACallPassesThrough() {
        load("export fn divide(a: i32, b: i32) -> i32 { return a / b; }");

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.function("game", "divide", IntBinaryOperator.class).applyAsInt(1, 0));
        var boxedTrap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("game", "divide", 1, 0));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(boxedTrap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
    }

    @Test
    void callBoxesArgumentsAndResults() {
        load("""
                export fn describe(n: i32, x: f32, flag: bool, text: string) -> string {
                    return "${n} ${x} ${flag} ${text}";
                }
                export fn half(x: f32) -> f32 { return x / 2.0; }
                export fn isEven(n: i32) -> bool { return n % 2 == 0; }
                export fn add(a: i32, b: i32) -> i32 { return a + b; }
                export fn log(text: string) { print(text); }
                """);

        assertThat(vm.call("game", "describe", 1, 0.5f, true, "x")).isEqualTo("1 0.5 true x");
        assertThat(vm.call("game", "half", 3f)).isEqualTo(1.5f);
        assertThat(vm.call("game", "isEven", 4)).isEqualTo(true);
        assertThat(vm.call("game", "add", 2, 3)).isEqualTo(5);
        assertThat(vm.call("game", "log", "hello")).isNull();
        assertThat(printed).containsExactly("hello");
    }

    @Test
    void callChecksItsArguments() {
        load("export fn half(x: f32) -> f32 { return x / 2.0; }\nexport fn tick() { }");

        assertThatThrownBy(() -> vm.call("game", "half"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'half' of module 'game', fn(f32) -> f32, takes 1 argument, not 0");
        assertThatThrownBy(() -> vm.call("game", "tick", 1, 2))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'tick' of module 'game', fn(), takes 0 arguments, not 2");
        assertThatThrownBy(() -> vm.call("game", "half", 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("argument 1 of function 'half' must be a Float for type 'f32', not an java.lang.Integer");
        assertThatThrownBy(() -> vm.call("game", "half", 1.0))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith("not a java.lang.Double");
    }

    /// The signature a message shows has the nullable types as scripts write them.
    @Test
    void aMessageShowsNullableTypes() {
        load("export fn size(text: string?) -> i32 { if let t = text { return t.length; } return 0; }");

        assertThatThrownBy(() -> vm.call("game", "size"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'size' of module 'game', fn(string?) -> i32, takes 1 argument, not 0");
        assertThatThrownBy(() -> vm.function("game", "size", IntUnaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith(": parameter 1 ('text') of type 'string?' must be java.lang.String, not int");
    }

    @SuppressWarnings("NullAway")
    @Test
    void nullArgumentsAreRejected() {
        load("export fn half(x: f32) -> f32 { return x / 2.0; }");

        assertThatThrownBy(() -> vm.function(null, "half", Half.class)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.function("game", null, Half.class)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.function("game", "half", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.call(null, "half", 1f)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.call("game", null, 1f)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.call("game", "half", (Object[]) null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.call("game", "half", (Object) null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1");
    }

    /// The proxy of a typed entry point checks a reference argument for `null` before entering script code, where it
    /// would surface as a raw `NullPointerException` (milestone 3 design 1.3).
    @Test
    void aTypedEntryPointRejectsANullStringArgumentNamingTheParameter() {
        load("export fn size(text: string) -> i32 { return text.length; }");
        var size = vm.function("game", "size", Size.class);

        assertThatThrownBy(() -> size.size(nullString()))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1 ('text') of function 'size' of module 'game' is null, but its type 'string' "
                        + "is not nullable");
    }

    /// A function taking and returning a struct with a primary record is called through its host bridge
    /// (milestone 4 design 8.3); the proxy checks a record argument for `null` before entering script code.
    @Test
    void aTypedEntryPointPassesAndReceivesRecordsAndRejectsANullRecord() {
        var engine = metering.builder()
                .mapRecord(RecordMappingTest.Position.class, "vec3")
                .build();
        var recordVm = engine.newVm(printed::add);
        recordVm.load(Source.of("game.script", "export fn scaled(v: vec3, by: f32) -> vec3 { return v * by; }"));
        var scale = recordVm.function("game", "scaled", Scale.class);

        assertThat(scale.scaled(new RecordMappingTest.Position(1, 2, 3), 2))
                .isEqualTo(new RecordMappingTest.Position(2, 4, 6));
        assertThatThrownBy(() -> scale.scaled(nullPosition(), 2))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1 ('v') of function 'scaled' of module 'game' is null, but its type 'vec3' is "
                        + "not nullable");
    }

    private void load(String text) {
        vm.load(Source.of("game.script", text));
    }

    /// Returns `null` where the host API takes a non-null `String`, as a careless host could pass it.
    @SuppressWarnings("NullAway")
    private static String nullString() {
        return null;
    }

    /// Returns `null` where a host interface takes a non-null record, as a careless host could pass it.
    @SuppressWarnings("NullAway")
    private static RecordMappingTest.Position nullPosition() {
        return null;
    }

    /// A host interface taking and returning the primary record of `vec3`.
    public interface Scale {
        RecordMappingTest.Position scaled(RecordMappingTest.Position v, float by);
    }

    /// A host interface with each script type as a parameter, and a `string` result.
    public interface Describe {
        String describe(int n, float x, boolean flag, String text);
    }

    /// A host interface with an `f32` parameter and result, which no JDK functional interface has.
    public interface Half {
        float half(float x);
    }

    /// A host interface with two `i32` parameters and an `f32` result.
    public interface IntBinaryFloatOperator {
        float apply(int a, int b);
    }

    /// A host interface with a `bool` result and an `i32` parameter.
    public interface IsEven {
        boolean isEven(int n);
    }

    /// A host interface with a `string` parameter and an `i32` result.
    public interface Size {
        int size(String text);
    }

    /// Not a host interface: it is not public.
    interface Hidden {
        void run();
    }
}
