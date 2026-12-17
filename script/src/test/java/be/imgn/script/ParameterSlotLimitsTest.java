package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CallbackFixtures.Spot;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/// The parameter slots of the functions the host calls and of the functions that cross to Java (plan amendment
/// 105): each limit is the most that every path through the JDK's method handles takes, so that a function the
/// compiler accepts never fails with `bad parameter count` when it is installed, called or converted. The host
/// interfaces of these sizes are generated, since nobody would write them.
class ParameterSlotLimitsTest {

    private static final int EXPORTED_LIMIT = 251;

    private static final int CALLBACK_LIMIT = 243;

    /// The type of the constructor of [Spot].
    private static final MethodTypeDesc SPOT_CONSTRUCTOR = MethodTypeDesc.of(
            ConstantDescs.CD_void, ConstantDescs.CD_float, ConstantDescs.CD_float, ConstantDescs.CD_float);

    private final List<String> printed = new ArrayList<>();

    /// An exported function with a result and 251 parameter slots is called by the host both ways: boxed, and
    /// through a typed interface.
    @Test
    void anExportedFunctionAtTheLimitIsCalledByTheHost() throws ReflectiveOperationException {
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of(
                "wide.script",
                "export fn wide(" + parameters(EXPORTED_LIMIT, "i32") + ") -> i32 { return p0 + p250; }"));
        var wide = generated(EXPORTED_LIMIT, ConstantDescs.CD_int, ConstantDescs.CD_int);
        var arguments = IntStream.range(0, EXPORTED_LIMIT)
                .mapToObj(i -> (Object) (i + 1))
                .toArray();

        var typed = vm.function("wide", "wide", wide.functionalInterface());

        assertThat(vm.call("wide", "wide", arguments)).isEqualTo(252);
        assertThat(wide.functionalInterface().getMethods()[0].invoke(typed, arguments))
                .isEqualTo(252);
    }

    /// A published function is exported: at the limit, the host calls it, and so does another module by its path.
    @Test
    void aPublishedFunctionAtTheLimitIsCalledByTheHostAndByItsPath() {
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of(
                "wide.script",
                "export global fn wide(" + parameters(EXPORTED_LIMIT, "i32") + ") -> i32 { return p0 + p250; }"));
        var arguments = IntStream.range(0, EXPORTED_LIMIT)
                .mapToObj(i -> (Object) (i + 1))
                .toArray();
        var written = IntStream.range(0, EXPORTED_LIMIT).mapToObj(i -> Integer.toString(i + 1));

        vm.load(Source.of("caller.script", "print(wide(" + written.collect(Collectors.joining(", ")) + "));"));

        assertThat(printed).containsExactly("252");
        assertThat(vm.call("wide", "wide", arguments)).isEqualTo(252);
    }

    /// One slot more is E0234, for an exported and for a published function alike.
    @Test
    void anExportedFunctionOverTheLimitIsAnError() {
        var vm = Engine.create().newVm(printed::add);
        var over = parameters(EXPORTED_LIMIT + 1, "i32");

        assertThatThrownBy(() -> vm.load(Source.of("wide.script", "export fn wide(" + over + ") { }")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining(
                        "E0234: function 'wide' needs 252 parameter slots, the limit is 251 for an exported function");
        assertThatThrownBy(() -> vm.load(Source.of("wide.script", "export global fn wide(" + over + ") { }")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0234: function 'wide' needs 252 parameter slots, the limit is 251");
    }

    /// An `i64` parameter takes two slots: 125 of them and an `i32` reach the limit, and the host calls the
    /// function both ways; 126 of them are one slot over it. An `i64` result takes two slots too, so a function
    /// returning one reaches the limit a slot earlier: 124 `i64`s and two `i32`s.
    @Test
    void anExportedFunctionCountsTwoSlotsForEachI64() throws ReflectiveOperationException {
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of(
                "wide.script",
                "export fn wide(" + parameters(125, "i64") + ", n: i32) -> i32 { return i32(p0 + p124) + n; }\n"
                        + "export fn total(" + parameters(124, "i64") + ", n: i32, m: i32) -> i64 {"
                        + " return p0 + p123 + i64(n + m); }"));
        var wide = generated(withInts(Collections.nCopies(125, ConstantDescs.CD_long), 1), ConstantDescs.CD_int);
        var total = generated(withInts(Collections.nCopies(124, ConstantDescs.CD_long), 2), ConstantDescs.CD_long);
        var arguments = new ArrayList<Object>();
        LongStream.rangeClosed(1, 125).forEach(arguments::add);
        arguments.add(1000);
        var totalArguments = new ArrayList<Object>(arguments.subList(0, 124));
        totalArguments.addAll(List.of(1000, 2000));

        var typed = vm.function("wide", "wide", wide.functionalInterface());
        var typedTotal = vm.function("wide", "total", total.functionalInterface());

        assertThat(vm.call("wide", "wide", arguments.toArray())).isEqualTo(1126);
        assertThat(wide.functionalInterface().getMethods()[0].invoke(typed, arguments.toArray()))
                .isEqualTo(1126);
        assertThat(vm.call("wide", "total", totalArguments.toArray())).isEqualTo(3125L);
        assertThat(total.functionalInterface().getMethods()[0].invoke(typedTotal, totalArguments.toArray()))
                .isEqualTo(3125L);
        assertThatThrownBy(
                        () -> vm.load(Source.of("over.script", "export fn wide(" + parameters(126, "i64") + ") { }")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining(
                        "E0234: function 'wide' needs 252 parameter slots, the limit is 251 for an exported function");
        assertThatThrownBy(() -> vm.load(Source.of(
                        "over.script", "export fn wide(" + parameters(125, "i64") + ", n: i32) -> i64 { return p0; }")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0234: function 'wide' needs 251 parameter slots, the limit is 250 for an "
                        + "exported function returning an i64");
    }

    /// A host interface whose method takes 243 parameters, references checked for `null` on the way, is
    /// implemented by a lambda, which Java calls.
    @Test
    void aCallbackInterfaceAtTheLimitIsImplementedByAScriptFunction() {
        var wide = generated(CALLBACK_LIMIT, ConstantDescs.CD_String, ConstantDescs.CD_int);
        var vm = Engine.builder()
                .declareClass(wide.functionalInterface())
                .declareClass(wide.caller())
                .build()
                .newVm(printed::add);

        vm.load(Source.of(
                "callback.script",
                "print(" + wide.caller().getSimpleName() + ".call(fn(" + parameters(CALLBACK_LIMIT, "string")
                        + ") -> i32 => p0.length + p242.length));"));

        assertThat(printed).containsExactly("6");
    }

    /// One parameter more, and the interface does not map (E0292): its engine still builds, and a script that
    /// passes nothing to it still loads.
    @Test
    void aCallbackInterfaceOverTheLimitIsRefused() {
        var wide = generated(CALLBACK_LIMIT + 1, ConstantDescs.CD_int, ConstantDescs.CD_void);
        var vm = Engine.builder()
                .declareClass(wide.functionalInterface())
                .declareClass(wide.caller())
                .build()
                .newVm(printed::add);
        var caller = wide.caller().getSimpleName();
        var interfaceName = wide.functionalInterface().getSimpleName();

        vm.load(Source.of("unrelated.script", "print(1);"));

        assertThat(printed).containsExactly("1");
        assertThatThrownBy(() -> vm.load(Source.of(
                        "callback.script",
                        caller + ".call(fn(" + parameters(CALLBACK_LIMIT + 1, "i32") + ") => print(p0));")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0292: a function of type 'fn(i32, i32, ")
                .hasMessageContaining("cannot be passed as '" + interfaceName
                        + "': its method's parameters take 244 slots, the limit is 243");
    }

    /// A `long` parameter of a host interface takes two slots: 121 of them and an `int` reach the limit, and a
    /// lambda implements the interface, its `long` result taking no slot of the limit; 122 of them are one slot
    /// over it, and the interface does not map.
    @Test
    void aCallbackInterfaceCountsTwoSlotsForEachLong() {
        var fitting = generated(withInts(Collections.nCopies(121, ConstantDescs.CD_long), 1), ConstantDescs.CD_long);
        var over = generated(Collections.nCopies(122, ConstantDescs.CD_long), ConstantDescs.CD_void);
        var vm = Engine.builder()
                .declareClass(fitting.functionalInterface())
                .declareClass(fitting.caller())
                .declareClass(over.functionalInterface())
                .declareClass(over.caller())
                .build()
                .newVm(printed::add);

        vm.load(Source.of(
                "fitting.script",
                "print(" + fitting.caller().getSimpleName() + ".call(fn(" + parameters(121, "i64")
                        + ", n: i32) -> i64 => p0 + p120 + i64(n)));"));

        assertThat(printed).containsExactly("244");
        assertThatThrownBy(() -> vm.load(Source.of(
                        "over.script",
                        over.caller().getSimpleName() + ".call(fn(" + parameters(122, "i64") + ") => print(p0));")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("its method's parameters take 244 slots, the limit is 243");
    }

    /// A host interface whose method takes records maps to a function type of their scalars, which a function
    /// value passes, at most 253 slots: 84 `vec3`s and an `i32` map, and a function of that type is passed; with
    /// a second `i32` the interface does not map, so that its engine still builds, and no function of the type
    /// exists to pass (E0258).
    @Test
    void aCallbackInterfaceWhoseRecordsNeedMoreThan253SlotsIsRefused() {
        var spot = ClassDesc.of(Spot.class.getName());
        var fitting = generated(withInts(Collections.nCopies(84, spot), 1), ConstantDescs.CD_void);
        var over = generated(withInts(Collections.nCopies(84, spot), 2), ConstantDescs.CD_void);
        var vm = Engine.builder()
                .mapRecord(Spot.class, "vec3")
                .declareClass(fitting.functionalInterface())
                .declareClass(fitting.caller())
                .declareClass(over.functionalInterface())
                .declareClass(over.caller())
                .build()
                .newVm(printed::add);
        var vectors = String.join(", ", Collections.nCopies(84, "vec3"));

        vm.load(Source.of(
                "fitting.script",
                "fn take(" + parameters(84, "vec3") + ", n: i32) { }\n"
                        + fitting.caller().getSimpleName() + ".call(take);"));

        assertThatThrownBy(() -> vm.load(Source.of(
                        "over.script",
                        "fn take(" + parameters(84, "vec3") + ", n: i32, m: i32) { }\n"
                                + over.caller().getSimpleName() + ".call(take);")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining(
                        "E0258: 'fn(" + vectors + ", i32, i32)' has too many parameter slots: 254, the limit is 253");
    }

    /// Returns `count` parameters `p0: type`, `p1: type`, and so on.
    private static String parameters(int count, String type) {
        return IntStream.range(0, count).mapToObj(i -> "p" + i + ": " + type).collect(Collectors.joining(", "));
    }

    private static List<ClassDesc> withInts(List<ClassDesc> parameters, int ints) {
        var all = new ArrayList<>(parameters);
        all.addAll(Collections.nCopies(ints, ConstantDescs.CD_int));
        return all;
    }

    private static Generated generated(int count, ClassDesc parameter, ClassDesc result) {
        return generated(Collections.nCopies(count, parameter), result);
    }

    /// Generates, in a loader of its own, a public functional interface `WideN` whose method `call` takes
    /// `parameters` and returns `result`, and a public class `CallerN` whose static method `call` takes a `WideN`,
    /// calls it with `i + 1` for each `int` or `long` and `"s" + i` for each `String` and a new [Spot] for each
    /// other class, and returns its `int` result, a `long` one cast, or 0.
    private static Generated generated(List<ClassDesc> parameters, ClassDesc result) {
        var suffix =
                parameters.size() + "" + parameters.getFirst().displayName().replace("$", "") + result.displayName();
        var interfaceName = "generated.Wide" + suffix;
        var callerName = "generated.Caller" + suffix;
        var interfaceDesc = ClassDesc.of(interfaceName);
        var callerDesc = ClassDesc.of(callerName);
        var methodType = MethodTypeDesc.of(result, parameters);
        var interfaceBytes = ClassFile.of()
                .build(
                        interfaceDesc,
                        type -> type.withFlags(AccessFlag.PUBLIC, AccessFlag.INTERFACE, AccessFlag.ABSTRACT)
                                .withMethod(
                                        "call", methodType, ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, _ -> {}));
        var callerBytes = ClassFile.of()
                .build(
                        callerDesc,
                        type -> type.withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL)
                                .withMethod(
                                        "call",
                                        MethodTypeDesc.of(ConstantDescs.CD_int, interfaceDesc),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        method -> method.withCode(code -> emitCall(code, interfaceDesc, methodType))));
        var loader = new GeneratedLoader();
        return new Generated(
                loader.define(interfaceName, interfaceDesc, interfaceBytes),
                loader.define(callerName, callerDesc, callerBytes));
    }

    private static void emitCall(CodeBuilder code, ClassDesc interfaceDesc, MethodTypeDesc methodType) {
        code.aload(0);
        for (var index = 0; index < methodType.parameterCount(); index++) {
            var parameter = methodType.parameterType(index);
            if (parameter.equals(ConstantDescs.CD_int)) {
                code.loadConstant(index + 1);
            } else if (parameter.equals(ConstantDescs.CD_long)) {
                code.loadConstant((long) index + 1);
            } else if (parameter.equals(ConstantDescs.CD_String)) {
                code.loadConstant("s" + index);
            } else {
                code.new_(parameter).dup().fconst_0().fconst_0().fconst_0();
                code.invokespecial(parameter, "<init>", SPOT_CONSTRUCTOR);
            }
        }
        code.invokeinterface(interfaceDesc, "call", methodType);
        if (methodType.returnType().equals(ConstantDescs.CD_long)) {
            code.l2i();
        }
        if (methodType.returnType().equals(ConstantDescs.CD_void)) {
            code.iconst_0();
        }
        code.ireturn();
    }

    /// A generated interface and the class that calls it.
    private record Generated(Class<?> functionalInterface, Class<?> caller) {}

    /// The loader of the generated classes: their package is in its unnamed module, which exports it.
    private static final class GeneratedLoader extends ClassLoader {

        GeneratedLoader() {
            super(ParameterSlotLimitsTest.class.getClassLoader());
        }

        Class<?> define(String name, ClassDesc desc, byte[] bytes) {
            var defined = defineClass(name, bytes, 0, bytes.length);
            assertThat(defined.describeConstable()).contains(desc);
            return defined;
        }
    }
}
