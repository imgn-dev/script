package be.imgn.script.internal.runtime;

import static java.lang.constant.ConstantDescs.CD_CallSite;
import static java.lang.constant.ConstantDescs.CD_Class;
import static java.lang.constant.ConstantDescs.CD_MethodHandles_Lookup;
import static java.lang.constant.ConstantDescs.CD_MethodType;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_void;

import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.Linkage;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.VmServices;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// The allowlist of what generated code may reference besides the classes declared on the engine (DESIGN.md 5.4).
///
/// It is the single source of truth for three users: the code generator emits only these references, the script class
/// loader resolves only these classes, and the sandbox audit rejects any other reference in a generated class. The
/// list is member-level: allowing a whole JDK class would allow `Object.getClass()` too.
public final class CompilerRuntime {

    public static final ClassDesc LINKAGE = describe(Linkage.class);
    public static final ClassDesc VM_SERVICES = describe(VmServices.class);
    public static final ClassDesc TEXT_FORMS = describe(TextForms.class);
    public static final ClassDesc INTEGER_ARITHMETIC = describe(IntegerArithmetic.class);
    public static final ClassDesc STRINGS = describe(Strings.class);
    public static final ClassDesc DETERMINISTIC_MATH = describe(DeterministicMath.class);
    public static final ClassDesc DETERMINISTIC_RANDOM = describe(DeterministicRandom.class);
    public static final ClassDesc I32_CELL = describe(I32Cell.class);
    public static final ClassDesc F32_CELL = describe(F32Cell.class);
    public static final ClassDesc BOOL_CELL = describe(BoolCell.class);
    public static final ClassDesc STRING_CELL = describe(StringCell.class);

    /// The bootstrap of the dynamic constants that load linkage entries; only valid as a bootstrap method.
    public static final RuntimeMember LINKAGE_ENTRY = new RuntimeMember(
            LINKAGE,
            "entry",
            MethodTypeDesc.of(CD_Object, CD_MethodHandles_Lookup, CD_String, CD_Class, CD_int),
            MemberKind.BOOTSTRAP_METHOD);

    /// The bootstrap of the `invokedynamic` instructions that call host functions; only valid as a bootstrap method.
    public static final RuntimeMember LINKAGE_CALL_SITE = new RuntimeMember(
            LINKAGE,
            "callSite",
            MethodTypeDesc.of(CD_CallSite, CD_MethodHandles_Lookup, CD_String, CD_MethodType, CD_int),
            MemberKind.BOOTSTRAP_METHOD);

    public static final RuntimeMember VM_SERVICES_PRINT =
            new RuntimeMember(VM_SERVICES, "print", MethodTypeDesc.of(CD_void, CD_String), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember TEXT_FORM_OF_I32 =
            new RuntimeMember(TEXT_FORMS, "of", MethodTypeDesc.of(CD_String, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember TEXT_FORM_OF_F32 =
            new RuntimeMember(TEXT_FORMS, "of", MethodTypeDesc.of(CD_String, CD_float), MemberKind.STATIC_METHOD);

    public static final RuntimeMember TEXT_FORM_OF_BOOL =
            new RuntimeMember(TEXT_FORMS, "of", MethodTypeDesc.of(CD_String, CD_boolean), MemberKind.STATIC_METHOD);

    public static final RuntimeMember INTEGER_DIVIDE = new RuntimeMember(
            INTEGER_ARITHMETIC, "divide", MethodTypeDesc.of(CD_int, CD_int, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember INTEGER_REMAINDER = new RuntimeMember(
            INTEGER_ARITHMETIC, "remainder", MethodTypeDesc.of(CD_int, CD_int, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_CONCAT = new RuntimeMember(
            STRINGS, "concat", MethodTypeDesc.of(CD_String, CD_String, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRING_EQUALS = new RuntimeMember(
            CD_String, "equals", MethodTypeDesc.of(CD_boolean, CD_Object), MemberKind.INSTANCE_METHOD);

    /// Orders strings by UTF-16 code unit (design 6.1).
    public static final RuntimeMember STRING_COMPARE_TO =
            new RuntimeMember(CD_String, "compareTo", MethodTypeDesc.of(CD_int, CD_String), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRING_LENGTH =
            new RuntimeMember(CD_String, "length", MethodTypeDesc.of(CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRING_STARTS_WITH = new RuntimeMember(
            CD_String, "startsWith", MethodTypeDesc.of(CD_boolean, CD_String), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRING_ENDS_WITH = new RuntimeMember(
            CD_String, "endsWith", MethodTypeDesc.of(CD_boolean, CD_String), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRINGS_SUBSTRING = new RuntimeMember(
            STRINGS, "substring", MethodTypeDesc.of(CD_String, CD_String, CD_int, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_CONTAINS = new RuntimeMember(
            STRINGS, "contains", MethodTypeDesc.of(CD_boolean, CD_String, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_TRIM =
            new RuntimeMember(STRINGS, "trim", MethodTypeDesc.of(CD_String, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_INTERPOLATE_2 = new RuntimeMember(
            STRINGS, "interpolate", MethodTypeDesc.of(CD_String, CD_String, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_INTERPOLATE_3 = new RuntimeMember(
            STRINGS,
            "interpolate",
            MethodTypeDesc.of(CD_String, CD_String, CD_String, CD_String),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_INTERPOLATE_4 = new RuntimeMember(
            STRINGS,
            "interpolate",
            MethodTypeDesc.of(CD_String, CD_String, CD_String, CD_String, CD_String),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_INTERPOLATE_ARRAY = new RuntimeMember(
            STRINGS, "interpolate", MethodTypeDesc.of(CD_String, CD_String.arrayType()), MemberKind.STATIC_METHOD);

    public static final RuntimeMember MATH_IS_FINITE = new RuntimeMember(
            DETERMINISTIC_MATH, "isFinite", MethodTypeDesc.of(CD_boolean, CD_float), MemberKind.STATIC_METHOD);

    /// The accessors of the cells of module variables (design 2.3), one pair per cell class.
    public static final RuntimeMember I32_CELL_GET = cellGet(I32_CELL, CD_int);

    public static final RuntimeMember I32_CELL_SET = cellSet(I32_CELL, CD_int);

    public static final RuntimeMember F32_CELL_GET = cellGet(F32_CELL, CD_float);

    public static final RuntimeMember F32_CELL_SET = cellSet(F32_CELL, CD_float);

    public static final RuntimeMember BOOL_CELL_GET = cellGet(BOOL_CELL, CD_boolean);

    public static final RuntimeMember BOOL_CELL_SET = cellSet(BOOL_CELL, CD_boolean);

    public static final RuntimeMember STRING_CELL_GET = cellGet(STRING_CELL, CD_String);

    public static final RuntimeMember STRING_CELL_SET = cellSet(STRING_CELL, CD_String);

    /// The methods of the VM's random generator behind the namespace `random` (milestone 2 design 8.1), called on
    /// the generator, a linkage entry. Its `seed` method is not listed: scripts cannot seed the generator.
    public static final RuntimeMember RANDOM_NEXT_I32 = new RuntimeMember(
            DETERMINISTIC_RANDOM, "nextI32", MethodTypeDesc.of(CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_NEXT_F32 =
            new RuntimeMember(DETERMINISTIC_RANDOM, "nextF32", MethodTypeDesc.of(CD_float), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_RANGE_I32 = new RuntimeMember(
            DETERMINISTIC_RANDOM, "rangeI32", MethodTypeDesc.of(CD_int, CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_RANGE_F32 = new RuntimeMember(
            DETERMINISTIC_RANDOM,
            "rangeF32",
            MethodTypeDesc.of(CD_float, CD_float, CD_float),
            MemberKind.INSTANCE_METHOD);

    /// The functions of the namespace `math` (design 7), every form of each: static methods of `DeterministicMath`
    /// whose parameters and results are `int` (`i32`) or `float` (`f32`).
    public static final List<RuntimeMember> MATH_FUNCTIONS = List.of(
            math("abs", CD_int, CD_int),
            math("abs", CD_float, CD_float),
            math("min", CD_int, CD_int, CD_int),
            math("min", CD_float, CD_float, CD_float),
            math("max", CD_int, CD_int, CD_int),
            math("max", CD_float, CD_float, CD_float),
            math("clamp", CD_int, CD_int, CD_int, CD_int),
            math("clamp", CD_float, CD_float, CD_float, CD_float),
            math("sign", CD_int, CD_int),
            math("sign", CD_float, CD_float),
            math("floor", CD_float, CD_float),
            math("ceil", CD_float, CD_float),
            math("trunc", CD_float, CD_float),
            math("round", CD_float, CD_float),
            math("sqrt", CD_float, CD_float),
            math("pow", CD_float, CD_float, CD_float),
            math("exp", CD_float, CD_float),
            math("log", CD_float, CD_float),
            math("sin", CD_float, CD_float),
            math("cos", CD_float, CD_float),
            math("tan", CD_float, CD_float),
            math("asin", CD_float, CD_float),
            math("acos", CD_float, CD_float),
            math("atan", CD_float, CD_float),
            math("atan2", CD_float, CD_float, CD_float),
            math("hypot", CD_float, CD_float, CD_float),
            math("lerp", CD_float, CD_float, CD_float, CD_float));

    private static final List<RuntimeMember> MEMBERS = Stream.concat(
                    Stream.of(
                            LINKAGE_ENTRY,
                            LINKAGE_CALL_SITE,
                            VM_SERVICES_PRINT,
                            TEXT_FORM_OF_I32,
                            TEXT_FORM_OF_F32,
                            TEXT_FORM_OF_BOOL,
                            INTEGER_DIVIDE,
                            INTEGER_REMAINDER,
                            STRINGS_CONCAT,
                            STRING_EQUALS,
                            STRING_COMPARE_TO,
                            STRING_LENGTH,
                            STRING_STARTS_WITH,
                            STRING_ENDS_WITH,
                            STRINGS_SUBSTRING,
                            STRINGS_CONTAINS,
                            STRINGS_TRIM,
                            STRINGS_INTERPOLATE_2,
                            STRINGS_INTERPOLATE_3,
                            STRINGS_INTERPOLATE_4,
                            STRINGS_INTERPOLATE_ARRAY,
                            MATH_IS_FINITE,
                            I32_CELL_GET,
                            I32_CELL_SET,
                            F32_CELL_GET,
                            F32_CELL_SET,
                            BOOL_CELL_GET,
                            BOOL_CELL_SET,
                            STRING_CELL_GET,
                            STRING_CELL_SET,
                            RANDOM_NEXT_I32,
                            RANDOM_NEXT_F32,
                            RANDOM_RANGE_I32,
                            RANDOM_RANGE_F32),
                    MATH_FUNCTIONS.stream())
            .toList();

    /// Classes generated code may use as types: in class entries and in any descriptor.
    private static final List<Class<?>> OPERAND_CLASSES = List.of(
            Object.class,
            String.class,
            VmServices.class,
            Linkage.class,
            TextForms.class,
            IntegerArithmetic.class,
            Strings.class,
            DeterministicMath.class,
            DeterministicRandom.class,
            I32Cell.class,
            F32Cell.class,
            BoolCell.class,
            StringCell.class);

    /// Classes that may appear only in the descriptor of a listed bootstrap method, never in generated code itself.
    private static final List<Class<?>> BOOTSTRAP_ONLY_CLASSES =
            List.of(MethodHandles.Lookup.class, Class.class, MethodType.class, CallSite.class);

    private static final Set<ClassDesc> OPERAND_TYPES =
            OPERAND_CLASSES.stream().map(CompilerRuntime::describe).collect(Collectors.toUnmodifiableSet());

    private static final Map<String, Class<?>> LOADABLE_CLASSES_BY_NAME = Stream.concat(
                    OPERAND_CLASSES.stream(), BOOTSTRAP_ONLY_CLASSES.stream())
            .collect(Collectors.toUnmodifiableMap(Class::getName, Function.identity()));

    private CompilerRuntime() {}

    /// Returns the `DeterministicMath` method `name`, of this result and these parameter types.
    private static RuntimeMember math(String name, ClassDesc result, ClassDesc... parameters) {
        return new RuntimeMember(
                DETERMINISTIC_MATH, name, MethodTypeDesc.of(result, parameters), MemberKind.STATIC_METHOD);
    }

    /// Returns the `get` method of the cell class `cell`, whose value has the JVM type `valueType`.
    private static RuntimeMember cellGet(ClassDesc cell, ClassDesc valueType) {
        return new RuntimeMember(cell, "get", MethodTypeDesc.of(valueType), MemberKind.INSTANCE_METHOD);
    }

    /// Returns the `set` method of the cell class `cell`, whose value has the JVM type `valueType`.
    private static RuntimeMember cellSet(ClassDesc cell, ClassDesc valueType) {
        return new RuntimeMember(cell, "set", MethodTypeDesc.of(CD_void, valueType), MemberKind.INSTANCE_METHOD);
    }

    /// Returns every listed member.
    public static List<RuntimeMember> members() {
        return MEMBERS;
    }

    /// Returns whether generated code may use `type` as a type (in a class entry or a descriptor).
    public static boolean isOperandType(ClassDesc type) {
        return OPERAND_TYPES.contains(type);
    }

    /// Returns the listed member with this owner, name and descriptor, if there is one.
    public static Optional<RuntimeMember> findMember(ClassDesc owner, String name, MethodTypeDesc type) {
        return MEMBERS.stream()
                .filter(member -> member.owner().equals(owner) && member.name().equals(name))
                .filter(member -> member.type().descriptorString().equals(type.descriptorString()))
                .findFirst();
    }

    /// Returns the classes a script class loader may resolve, by binary name: the operand and bootstrap-only classes.
    public static Map<String, Class<?>> loadableClasses() {
        return LOADABLE_CLASSES_BY_NAME;
    }

    /// Returns the class hierarchy information the Class-File API needs to compute stack map frames and to verify
    /// generated classes, for the runtime classes and the JDK classes.
    public static ClassHierarchyResolver classHierarchyResolver() {
        var supportClassesToSuperclass = OPERAND_CLASSES.stream()
                .filter(type -> type.getPackageName().equals(Linkage.class.getPackageName()))
                .collect(Collectors.toUnmodifiableMap(CompilerRuntime::describe, type -> CD_Object));
        return ClassHierarchyResolver.of(Set.of(), supportClassesToSuperclass)
                .orElse(ClassHierarchyResolver.defaultResolver());
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }

    /// How generated code may use a listed member.
    public enum MemberKind {
        STATIC_METHOD,
        INSTANCE_METHOD,
        /// Only as the bootstrap method of a dynamic constant or call site, never invoked or loaded directly.
        BOOTSTRAP_METHOD
    }

    /// A member of the allowlist.
    ///
    /// @param owner the class that declares the member
    /// @param name the member's name
    /// @param type the member's descriptor
    /// @param kind how generated code may use it
    public record RuntimeMember(ClassDesc owner, String name, MethodTypeDesc type, MemberKind kind) {}
}
