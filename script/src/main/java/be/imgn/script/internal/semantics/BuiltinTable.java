package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.CompilerRuntime;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The built-in members (design 6.3, 6.4): the constants of the built-in types, and the methods and properties of
/// their values.
public final class BuiltinTable {

    /// The canonical NaN, `0x7fc00000`.
    private static final float CANONICAL_NAN = Float.intBitsToFloat(0x7fc0_0000);

    /// The constants of each built-in type and namespace, by its name and the member name: `Integer`, `Long` and
    /// `Float` values.
    private static final Map<String, Map<String, Object>> CONSTANTS = Map.of(
            "math",
            Map.of("pi", (float) Math.PI, "tau", (float) (2 * Math.PI)),
            "i32",
            Map.of("min", Integer.MIN_VALUE, "max", Integer.MAX_VALUE),
            "i64",
            Map.of("min", Long.MIN_VALUE, "max", Long.MAX_VALUE),
            "f32",
            Map.of(
                    "nan",
                    CANONICAL_NAN,
                    "infinity",
                    Float.POSITIVE_INFINITY,
                    "max",
                    Float.MAX_VALUE,
                    "min",
                    -Float.MAX_VALUE,
                    "minPositive",
                    Float.MIN_NORMAL,
                    "epsilon",
                    Math.ulp(1.0f)));

    /// `i32.wrap(x)`: the low 32 bits of an `i64`, as Java's `(int)` keeps them.
    private static final BuiltinFunction I32_WRAP = new BuiltinFunction(
            "wrap", null, List.of(BuiltinType.I64), BuiltinType.I32, false, BuiltinFunction.Inline.LONG_LOW_BITS);

    /// `math.wrappingAdd`, `wrappingSub`, `wrappingMul` and `wrappingNeg`, an `i32` and an `i64` form of each, which
    /// never trap: each compiles to the JVM's instruction, which keeps the low bits of the exact result.
    private static final List<BuiltinFunction> WRAPPING_FUNCTIONS = List.of(
            wrapping("wrappingAdd", BuiltinType.I32, 2, BuiltinFunction.Inline.INT_WRAPPING_ADD),
            wrapping("wrappingSub", BuiltinType.I32, 2, BuiltinFunction.Inline.INT_WRAPPING_SUBTRACT),
            wrapping("wrappingMul", BuiltinType.I32, 2, BuiltinFunction.Inline.INT_WRAPPING_MULTIPLY),
            wrapping("wrappingNeg", BuiltinType.I32, 1, BuiltinFunction.Inline.INT_WRAPPING_NEGATE),
            wrapping("wrappingAdd", BuiltinType.I64, 2, BuiltinFunction.Inline.LONG_WRAPPING_ADD),
            wrapping("wrappingSub", BuiltinType.I64, 2, BuiltinFunction.Inline.LONG_WRAPPING_SUBTRACT),
            wrapping("wrappingMul", BuiltinType.I64, 2, BuiltinFunction.Inline.LONG_WRAPPING_MULTIPLY),
            wrapping("wrappingNeg", BuiltinType.I64, 1, BuiltinFunction.Inline.LONG_WRAPPING_NEGATE));

    /// The functions of each namespace, and the conversion forms and `parse` of `i32`, `i64` and `f32` with
    /// `i32.wrap`, by its name and the function name: every form of each function.
    private static final Map<String, Map<String, List<BuiltinFunction>>> NAMESPACE_FUNCTIONS = Map.of(
            "math",
            mathFunctions(),
            "random",
            randomFunctions(),
            "i32",
            functionsOf(BuiltinType.I32, CompilerRuntime.NUMBERS_PARSE_I32, I32_WRAP),
            "i64",
            functionsOf(BuiltinType.I64, CompilerRuntime.NUMBERS_PARSE_I64),
            "f32",
            functionsOf(BuiltinType.F32, CompilerRuntime.NUMBERS_PARSE_F32));

    /// The helpers that join two, three and four strings without an array.
    private static final List<CompilerRuntime.RuntimeMember> INTERPOLATE_BY_ARITY = List.of(
            CompilerRuntime.STRINGS_INTERPOLATE_2,
            CompilerRuntime.STRINGS_INTERPOLATE_3,
            CompilerRuntime.STRINGS_INTERPOLATE_4);

    private static final Map<MemberKey, BuiltinFunction> MEMBERS = members(List.of(
            new BuiltinFunction(
                    "isNaN", BuiltinType.F32, List.of(), BuiltinType.BOOL, false, BuiltinFunction.Inline.IS_NAN),
            new BuiltinFunction(
                    "isFinite",
                    BuiltinType.F32,
                    List.of(),
                    BuiltinType.BOOL,
                    false,
                    new BuiltinFunction.Helper(CompilerRuntime.MATH_IS_FINITE)),
            stringMember("length", List.of(), BuiltinType.I32, true, CompilerRuntime.STRING_LENGTH),
            stringMember(
                    "substring",
                    List.of(BuiltinType.I32, BuiltinType.I32),
                    BuiltinType.STRING,
                    false,
                    CompilerRuntime.STRINGS_SUBSTRING),
            stringMember(
                    "contains", List.of(BuiltinType.STRING), BuiltinType.BOOL, false, CompilerRuntime.STRINGS_CONTAINS),
            stringMember(
                    "startsWith",
                    List.of(BuiltinType.STRING),
                    BuiltinType.BOOL,
                    false,
                    CompilerRuntime.STRING_STARTS_WITH),
            stringMember(
                    "endsWith", List.of(BuiltinType.STRING), BuiltinType.BOOL, false, CompilerRuntime.STRING_ENDS_WITH),
            stringMember("trim", List.of(), BuiltinType.STRING, false, CompilerRuntime.STRINGS_TRIM),
            stringMember(
                    "indexOf",
                    List.of(BuiltinType.STRING),
                    new OptionType(BuiltinType.I32),
                    false,
                    CompilerRuntime.STRING_INDEX_OF)));

    private BuiltinTable() {}

    /// Returns the helper that joins `textCount` strings, at least two, for an interpolation (design 6.5).
    public static BuiltinFunction interpolation(int textCount) {
        var fixedArity = textCount - 2;
        BuiltinFunction.Compilation compilation = fixedArity < INTERPOLATE_BY_ARITY.size()
                ? new BuiltinFunction.Helper(INTERPOLATE_BY_ARITY.get(fixedArity))
                : new BuiltinFunction.ArrayHelper(CompilerRuntime.STRINGS_INTERPOLATE_ARRAY);
        return new BuiltinFunction(
                "interpolate",
                null,
                Collections.nCopies(textCount, BuiltinType.STRING),
                BuiltinType.STRING,
                false,
                compilation);
    }

    /// Returns the value of the constant `member` of the built-in type or namespace `owner`, or `null` if it has none.
    static @Nullable Object constant(String owner, String member) {
        var constants = CONSTANTS.get(owner);
        return constants == null ? null : constants.get(member);
    }

    /// Returns the type of a constant whose value is `value`, as [#constant(String, String)] returns it.
    static Type constantType(@Nullable Object value) {
        return switch (value) {
            case Integer _ -> BuiltinType.I32;
            case Long _ -> BuiltinType.I64;
            case null, default -> BuiltinType.F32;
        };
    }

    /// Returns the method or property `name` of values of type `receiverType`, or `null` if they have none.
    static @Nullable BuiltinFunction member(Type receiverType, String name) {
        return MEMBERS.get(new MemberKey(receiverType, name));
    }

    private static BuiltinFunction stringMember(
            String name,
            List<Type> parameterTypes,
            Type resultType,
            boolean property,
            CompilerRuntime.RuntimeMember member) {
        return new BuiltinFunction(
                name, BuiltinType.STRING, parameterTypes, resultType, property, new BuiltinFunction.Helper(member));
    }

    /// Returns every form of the function `name` of the namespace `namespace`, or an empty list if it has none.
    static List<BuiltinFunction> namespaceFunction(String namespace, String name) {
        var functions = NAMESPACE_FUNCTIONS.get(namespace);
        var forms = functions == null ? null : functions.get(name);
        return forms == null ? List.of() : forms;
    }

    /// Returns the methods and properties of values of type `receiverType`, sorted by name.
    static List<BuiltinFunction> membersOf(Type receiverType) {
        var members = new ArrayList<BuiltinFunction>();
        for (var member : MEMBERS.values()) {
            if (receiverType.equals(member.receiverType())) {
                members.add(member);
            }
        }
        members.sort(Comparator.comparing(BuiltinFunction::name));
        return members;
    }

    /// Returns the names of the constants of the built-in type or namespace `owner`, sorted.
    static List<String> constantNamesOf(String owner) {
        return CONSTANTS.getOrDefault(owner, Map.of()).keySet().stream()
                .sorted()
                .toList();
    }

    /// Returns the names of the functions of the namespace `namespace`, sorted.
    static List<String> namespaceFunctionNamesOf(String namespace) {
        return NAMESPACE_FUNCTIONS.getOrDefault(namespace, Map.of()).keySet().stream()
                .sorted()
                .toList();
    }

    /// Returns the `i32` form of the wrapping function `name` of `math` (`wrappingAdd`, `wrappingSub`,
    /// `wrappingMul`, `wrappingNeg`). The lowering uses it for the `i32` arithmetic it generates whose result
    /// cannot overflow, such as the step of a range loop, so that it compiles to the plain instruction.
    public static BuiltinFunction wrappingI32(String name) {
        for (var function : WRAPPING_FUNCTIONS) {
            if (function.name().equals(name) && function.resultType() == BuiltinType.I32) {
                return function;
            }
        }
        throw new IllegalArgumentException("not a wrapping function: " + name);
    }

    private static BuiltinFunction wrapping(
            String name, BuiltinType type, int arity, BuiltinFunction.Inline instruction) {
        return new BuiltinFunction(name, null, Collections.nCopies(arity, type), type, false, instruction);
    }

    /// Returns the functions of `math` by name: the helpers of the deterministic math, and the wrapping forms.
    private static Map<String, List<BuiltinFunction>> mathFunctions() {
        var byName = new HashMap<String, List<BuiltinFunction>>(formsByName(CompilerRuntime.MATH_FUNCTIONS));
        for (var function : WRAPPING_FUNCTIONS) {
            var forms = new ArrayList<>(byName.getOrDefault(function.name(), List.of()));
            forms.add(function);
            byName.put(function.name(), List.copyOf(forms));
        }
        return Map.copyOf(byName);
    }

    /// Groups the forms of the functions of a namespace, static helpers on `int` and `float`, by name.
    private static Map<String, List<BuiltinFunction>> formsByName(List<CompilerRuntime.RuntimeMember> helpers) {
        var byName = new HashMap<String, List<BuiltinFunction>>();
        for (var helper : helpers) {
            var parameterTypes = new ArrayList<Type>();
            for (var parameter : helper.type().parameterList()) {
                parameterTypes.add(scriptTypeOf(parameter));
            }
            var function = new BuiltinFunction(
                    helper.name(),
                    null,
                    parameterTypes,
                    scriptTypeOf(helper.type().returnType()),
                    false,
                    new BuiltinFunction.Helper(helper));
            byName.computeIfAbsent(helper.name(), _ -> new ArrayList<>()).add(function);
        }
        var copy = new HashMap<String, List<BuiltinFunction>>();
        byName.forEach((name, forms) -> copy.put(name, List.copyOf(forms)));
        return Map.copyOf(copy);
    }

    /// Returns the functions of the built-in type `type` by name, one form each: its conversion forms (milestone 3
    /// design 4.5), `parse`, a call of the support method `parse` that returns an `Option` of `type` (milestone 4
    /// design 3.6), and `others`.
    private static Map<String, List<BuiltinFunction>> functionsOf(
            BuiltinType type, CompilerRuntime.RuntimeMember parse, BuiltinFunction... others) {
        var byName = new HashMap<String, List<BuiltinFunction>>();
        for (var function : JavaConversionForm.functionsOf(type)) {
            byName.put(function.name(), List.of(function));
        }
        for (var function : others) {
            byName.put(function.name(), List.of(function));
        }
        var parseFunction = new BuiltinFunction(
                "parse",
                null,
                List.of(BuiltinType.STRING),
                new OptionType(type),
                false,
                new BuiltinFunction.CompoundHelper(parse));
        byName.put(parseFunction.name(), List.of(parseFunction));
        return Map.copyOf(byName);
    }

    /// Returns the functions of `random` (milestone 2 design 8.1) by name: `range` has an `i32`, an `i64` and an
    /// `f32` form, chosen by the argument types as for `math`.
    private static Map<String, List<BuiltinFunction>> randomFunctions() {
        return Map.of(
                "nextI32",
                List.of(generatorFunction("nextI32", CompilerRuntime.RANDOM_NEXT_I32)),
                "nextI64",
                List.of(generatorFunction("nextI64", CompilerRuntime.RANDOM_NEXT_I64)),
                "nextF32",
                List.of(generatorFunction("nextF32", CompilerRuntime.RANDOM_NEXT_F32)),
                "range",
                List.of(
                        generatorFunction("range", CompilerRuntime.RANDOM_RANGE_I32),
                        generatorFunction("range", CompilerRuntime.RANDOM_RANGE_I64),
                        generatorFunction("range", CompilerRuntime.RANDOM_RANGE_F32)));
    }

    /// Returns the function `name` of `random`, a call of the generator's method `method`, whose parameters and
    /// result are `int` (`i32`), `long` (`i64`) or `float` (`f32`).
    private static BuiltinFunction generatorFunction(String name, CompilerRuntime.RuntimeMember method) {
        var parameterTypes = new ArrayList<Type>();
        for (var parameter : method.type().parameterList()) {
            parameterTypes.add(scriptTypeOf(parameter));
        }
        return new BuiltinFunction(
                name,
                null,
                parameterTypes,
                scriptTypeOf(method.type().returnType()),
                false,
                new BuiltinFunction.GeneratorMethod(method));
    }

    /// Returns the script type of a parameter or result of a helper of `math` or `random`: `int`, `long` or `float`.
    private static Type scriptTypeOf(ClassDesc type) {
        if (type.equals(ConstantDescs.CD_int)) {
            return BuiltinType.I32;
        }
        return type.equals(ConstantDescs.CD_long) ? BuiltinType.I64 : BuiltinType.F32;
    }

    private static Map<MemberKey, BuiltinFunction> members(List<BuiltinFunction> functions) {
        var byKey = new HashMap<MemberKey, BuiltinFunction>();
        for (var function : functions) {
            byKey.put(new MemberKey(requireNonNull(function.receiverType()), function.name()), function);
        }
        return Map.copyOf(byKey);
    }

    private record MemberKey(Type receiverType, String name) {}
}
