package be.imgn.script.internal.runtime;

import static java.lang.constant.ConstantDescs.CD_CallSite;
import static java.lang.constant.ConstantDescs.CD_Class;
import static java.lang.constant.ConstantDescs.CD_MethodHandle;
import static java.lang.constant.ConstantDescs.CD_MethodHandles_Lookup;
import static java.lang.constant.ConstantDescs.CD_MethodType;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_byte;
import static java.lang.constant.ConstantDescs.CD_char;
import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_short;
import static java.lang.constant.ConstantDescs.CD_void;

import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.CoroutineStarter;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.EventRegistry;
import be.imgn.script.internal.runtime.support.EventSubscriber;
import be.imgn.script.internal.runtime.support.ExceptionMapping;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.I64Cell;
import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.JavaAdapter;
import be.imgn.script.internal.runtime.support.JavaBoundary;
import be.imgn.script.internal.runtime.support.JavaConversions;
import be.imgn.script.internal.runtime.support.Linkage;
import be.imgn.script.internal.runtime.support.LongArithmetic;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.Overflows;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.VectorMath;
import be.imgn.script.internal.runtime.support.VmServices;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// The allowlist of what generated code may reference besides the classes declared on the engine
/// (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4).
///
/// It is the single source of truth for three users: the code generator emits only these references, the script class
/// loader resolves only these classes, and the sandbox audit rejects any other reference in a generated class. The
/// list is member-level: allowing a whole JDK class would allow `Object.getClass()` too.
public final class CompilerRuntime {

    public static final ClassDesc LINKAGE = describe(Linkage.class);
    public static final ClassDesc VM_SERVICES = describe(VmServices.class);
    public static final ClassDesc TEXT_FORMS = describe(TextForms.class);
    public static final ClassDesc INTEGER_ARITHMETIC = describe(IntegerArithmetic.class);
    public static final ClassDesc LONG_ARITHMETIC = describe(LongArithmetic.class);
    public static final ClassDesc STRINGS = describe(Strings.class);
    public static final ClassDesc DETERMINISTIC_MATH = describe(DeterministicMath.class);
    public static final ClassDesc DETERMINISTIC_RANDOM = describe(DeterministicRandom.class);
    public static final ClassDesc I32_CELL = describe(I32Cell.class);
    public static final ClassDesc F32_CELL = describe(F32Cell.class);
    public static final ClassDesc I64_CELL = describe(I64Cell.class);
    public static final ClassDesc BOOL_CELL = describe(BoolCell.class);
    public static final ClassDesc STRING_CELL = describe(StringCell.class);
    public static final ClassDesc REFERENCE_CELL = describe(ReferenceCell.class);
    public static final ClassDesc JAVA_BOUNDARY = describe(JavaBoundary.class);
    public static final ClassDesc OVERFLOWS = describe(Overflows.class);
    public static final ClassDesc STACK_OVERFLOW_ERROR = describe(StackOverflowError.class);
    public static final ClassDesc JAVA_CONVERSIONS = describe(JavaConversions.class);
    public static final ClassDesc EXCEPTION = describe(Exception.class);
    public static final ClassDesc EXCEPTION_MAPPING = describe(ExceptionMapping.class);
    public static final ClassDesc RETURN_REGISTERS = describe(ReturnRegisters.class);
    public static final ClassDesc FLOATS = describe(Floats.class);
    public static final ClassDesc VECTOR_MATH = describe(VectorMath.class);
    public static final ClassDesc NUMBERS = describe(Numbers.class);
    public static final ClassDesc COLUMN_SHAPE = describe(ColumnShape.class);
    public static final ClassDesc COLUMN_STORAGE = describe(ColumnStorage.class);
    public static final ClassDesc MAP_STORAGE = describe(MapStorage.class);
    public static final ClassDesc PIN_STACK = describe(PinStack.class);
    public static final ClassDesc BORROW_CHECKS = describe(BorrowChecks.class);
    public static final ClassDesc FUNCTION_VALUE = describe(FunctionValue.class);
    public static final ClassDesc FUNCTION_SLOT = describe(FunctionSlot.class);
    public static final ClassDesc JAVA_ADAPTER = describe(JavaAdapter.class);
    public static final ClassDesc EVENT_REGISTRY = describe(EventRegistry.class);
    public static final ClassDesc EVENT_SUBSCRIBER = describe(EventSubscriber.class);
    public static final ClassDesc SUBSCRIPTION = describe(Subscription.class);
    public static final ClassDesc COROUTINE_FRAME = describe(CoroutineFrame.class);
    public static final ClassDesc COROUTINE_HANDLE = describe(CoroutineHandle.class);
    public static final ClassDesc COROUTINE_STARTER = describe(CoroutineStarter.class);

    /// The type of a trap, which only the event bridge unit names: the catch type of its one handler (milestone
    /// 6 design 9.5, 12).
    public static final ClassDesc SCRIPT_TRAP = describe(ScriptTrap.class);

    /// The name of the method through which generated code calls a function value's target (milestone 6 design
    /// 2.3): `MethodHandle.invokeExact`, with the descriptor `(FunctionValue, P...)R` of the call.
    public static final String INVOKE_EXACT = "invokeExact";

    /// The prefix of the name of each `invokedynamic` through which generated code calls a function of another
    /// module, through its script call site (milestone 6 design 6.6): `$script$combat$applyHit`. A host
    /// function's call is named after its path, which never starts with `$`, so the name tells the two apart:
    /// a script call site's target writes the return registers, as a direct call does.
    public static final String SCRIPT_CALL_PREFIX = "$script$";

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

    /// The bootstrap of the `invokedynamic` instructions that reach a type the host opened through a lookup (design
    /// 5.15): a member, a record's canonical constructor or accessor, or a type test; only valid as a bootstrap
    /// method.
    public static final RuntimeMember LINKAGE_HOST_MEMBER = new RuntimeMember(
            LINKAGE,
            "hostMember",
            MethodTypeDesc.of(
                    CD_CallSite,
                    CD_MethodHandles_Lookup,
                    CD_String,
                    CD_MethodType,
                    CD_int,
                    CD_String,
                    CD_String,
                    CD_String),
            MemberKind.BOOTSTRAP_METHOD);

    /// The bootstrap of the dynamic constants of the empty handles through which a class's `$link` method links its
    /// `invokeExact` calls (design 5.20.4); only valid as a bootstrap method.
    public static final RuntimeMember LINKAGE_EMPTY_HANDLE = new RuntimeMember(
            LINKAGE,
            "emptyHandle",
            MethodTypeDesc.of(CD_MethodHandle, CD_MethodHandles_Lookup, CD_String, CD_Class, CD_String),
            MemberKind.BOOTSTRAP_METHOD);

    public static final RuntimeMember VM_SERVICES_PRINT =
            new RuntimeMember(VM_SERVICES, "print", MethodTypeDesc.of(CD_void, CD_String), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember TEXT_FORM_OF_I32 =
            new RuntimeMember(TEXT_FORMS, "of", MethodTypeDesc.of(CD_String, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember TEXT_FORM_OF_F32 =
            new RuntimeMember(TEXT_FORMS, "of", MethodTypeDesc.of(CD_String, CD_float), MemberKind.STATIC_METHOD);

    public static final RuntimeMember TEXT_FORM_OF_I64 =
            new RuntimeMember(TEXT_FORMS, "of", MethodTypeDesc.of(CD_String, CD_long), MemberKind.STATIC_METHOD);

    public static final RuntimeMember TEXT_FORM_OF_BOOL =
            new RuntimeMember(TEXT_FORMS, "of", MethodTypeDesc.of(CD_String, CD_boolean), MemberKind.STATIC_METHOD);

    /// `TextForms.quoted(String)`: a `string` or `string?` element as a literal writes it (milestone 5 design 1.6).
    public static final RuntimeMember TEXT_FORMS_QUOTED =
            new RuntimeMember(TEXT_FORMS, "quoted", MethodTypeDesc.of(CD_String, CD_String), MemberKind.STATIC_METHOD);

    /// `TextForms.list(String[])`: an array's or a list's text form from its elements' (milestone 5 design 1.6).
    public static final RuntimeMember TEXT_FORMS_LIST = new RuntimeMember(
            TEXT_FORMS, "list", MethodTypeDesc.of(CD_String, CD_String.arrayType()), MemberKind.STATIC_METHOD);

    /// `TextForms.map(String[], String[])`: a map's text form from its entries' (milestone 5 design 1.6).
    public static final RuntimeMember TEXT_FORMS_MAP = new RuntimeMember(
            TEXT_FORMS,
            "map",
            MethodTypeDesc.of(CD_String, CD_String.arrayType(), CD_String.arrayType()),
            MemberKind.STATIC_METHOD);

    /// The `i32` operations that trap: `+`, `-`, `*` and unary `-` on overflow, `/` and `%` on a zero divisor and
    /// `/` on overflow.
    public static final RuntimeMember INTEGER_ADD = integerArithmetic("add", CD_int, CD_int, CD_int);

    public static final RuntimeMember INTEGER_SUBTRACT = integerArithmetic("subtract", CD_int, CD_int, CD_int);

    public static final RuntimeMember INTEGER_MULTIPLY = integerArithmetic("multiply", CD_int, CD_int, CD_int);

    public static final RuntimeMember INTEGER_NEGATE = integerArithmetic("negate", CD_int, CD_int);

    public static final RuntimeMember INTEGER_DIVIDE = new RuntimeMember(
            INTEGER_ARITHMETIC, "divide", MethodTypeDesc.of(CD_int, CD_int, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember INTEGER_REMAINDER = new RuntimeMember(
            INTEGER_ARITHMETIC, "remainder", MethodTypeDesc.of(CD_int, CD_int, CD_int), MemberKind.STATIC_METHOD);

    /// The `i64` operations that trap (design 4.3): `+`, `-`, `*` and unary `-` on overflow, `/` and `%` on a zero
    /// divisor and `/` on overflow, and the conversions to `i32` and from `f32` out of range.
    public static final RuntimeMember LONG_ADD = longArithmetic("add", CD_long, CD_long, CD_long);

    public static final RuntimeMember LONG_SUBTRACT = longArithmetic("subtract", CD_long, CD_long, CD_long);

    public static final RuntimeMember LONG_MULTIPLY = longArithmetic("multiply", CD_long, CD_long, CD_long);

    public static final RuntimeMember LONG_NEGATE = longArithmetic("negate", CD_long, CD_long);

    public static final RuntimeMember LONG_DIVIDE = longArithmetic("divide", CD_long, CD_long, CD_long);

    public static final RuntimeMember LONG_REMAINDER = longArithmetic("remainder", CD_long, CD_long, CD_long);

    public static final RuntimeMember LONG_TO_I32 = longArithmetic("toI32", CD_int, CD_long);

    public static final RuntimeMember LONG_FROM_F32 = longArithmetic("fromF32", CD_long, CD_float);

    public static final RuntimeMember STRINGS_CONCAT = new RuntimeMember(
            STRINGS, "concat", MethodTypeDesc.of(CD_String, CD_String, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRING_EQUALS = new RuntimeMember(
            CD_String, "equals", MethodTypeDesc.of(CD_boolean, CD_Object), MemberKind.INSTANCE_METHOD);

    /// Orders strings by UTF-16 code unit (design 6.1).
    public static final RuntimeMember STRING_COMPARE_TO =
            new RuntimeMember(CD_String, "compareTo", MethodTypeDesc.of(CD_int, CD_String), MemberKind.INSTANCE_METHOD);

    /// The hash code of a string, which a `match` on more than two `string` literals switches on (milestone 4
    /// design 7.7).
    public static final RuntimeMember STRING_HASH_CODE =
            new RuntimeMember(CD_String, "hashCode", MethodTypeDesc.of(CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRING_LENGTH =
            new RuntimeMember(CD_String, "length", MethodTypeDesc.of(CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRING_STARTS_WITH = new RuntimeMember(
            CD_String, "startsWith", MethodTypeDesc.of(CD_boolean, CD_String), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRING_ENDS_WITH = new RuntimeMember(
            CD_String, "endsWith", MethodTypeDesc.of(CD_boolean, CD_String), MemberKind.INSTANCE_METHOD);

    /// Implements `s.indexOf(t)` (milestone 4 design 3.6): the first index of `t`, or `-1`, which the lowering turns
    /// into `None`.
    public static final RuntimeMember STRING_INDEX_OF =
            new RuntimeMember(CD_String, "indexOf", MethodTypeDesc.of(CD_int, CD_String), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember STRINGS_SUBSTRING = new RuntimeMember(
            STRINGS, "substring", MethodTypeDesc.of(CD_String, CD_String, CD_int, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_CONTAINS = new RuntimeMember(
            STRINGS, "contains", MethodTypeDesc.of(CD_boolean, CD_String, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_TRIM =
            new RuntimeMember(STRINGS, "trim", MethodTypeDesc.of(CD_String, CD_String), MemberKind.STATIC_METHOD);

    /// Implements `==` on `string?` (milestone 3 design 3.3).
    public static final RuntimeMember STRINGS_EQUALS_NULLABLE = new RuntimeMember(
            STRINGS, "equalsNullable", MethodTypeDesc.of(CD_boolean, CD_String, CD_String), MemberKind.STATIC_METHOD);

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

    /// The identity rule on two `f32` values, which the literal patterns `0.0` and `-0.0` follow (milestone 4
    /// design 4.7).
    public static final RuntimeMember FLOATS_IDENTICAL = new RuntimeMember(
            FLOATS, "identical", MethodTypeDesc.of(CD_boolean, CD_float, CD_float), MemberKind.STATIC_METHOD);

    /// The hashes of map keys (milestone 5 design 4.4): an `f32` key's bits, and a `string` or `string?` key's hash.
    public static final RuntimeMember FLOATS_KEY_BITS =
            new RuntimeMember(FLOATS, "keyBits", MethodTypeDesc.of(CD_int, CD_float), MemberKind.STATIC_METHOD);

    public static final RuntimeMember STRINGS_HASH_NULLABLE =
            new RuntimeMember(STRINGS, "hashNullable", MethodTypeDesc.of(CD_int, CD_String), MemberKind.STATIC_METHOD);

    /// The accessors of the cells of module variables (design 2.3), one pair per cell class.
    public static final RuntimeMember I32_CELL_GET = cellGet(I32_CELL, CD_int);

    public static final RuntimeMember I32_CELL_SET = cellSet(I32_CELL, CD_int);

    public static final RuntimeMember F32_CELL_GET = cellGet(F32_CELL, CD_float);

    public static final RuntimeMember F32_CELL_SET = cellSet(F32_CELL, CD_float);

    public static final RuntimeMember I64_CELL_GET = cellGet(I64_CELL, CD_long);

    public static final RuntimeMember I64_CELL_SET = cellSet(I64_CELL, CD_long);

    public static final RuntimeMember BOOL_CELL_GET = cellGet(BOOL_CELL, CD_boolean);

    public static final RuntimeMember BOOL_CELL_SET = cellSet(BOOL_CELL, CD_boolean);

    public static final RuntimeMember STRING_CELL_GET = cellGet(STRING_CELL, CD_String);

    public static final RuntimeMember STRING_CELL_SET = cellSet(STRING_CELL, CD_String);

    /// The accessors of the cells of variables of Java class, nullable and opaque types (milestone 3 design 7.3):
    /// generated code casts what `get` returns to the variable's class.
    public static final RuntimeMember REFERENCE_CELL_GET = cellGet(REFERENCE_CELL, CD_Object);

    public static final RuntimeMember REFERENCE_CELL_SET = cellSet(REFERENCE_CELL, CD_Object);

    /// The handler of every Java call (milestone 3 design 6.1): returns the trap the call's exception raises.
    public static final RuntimeMember JAVA_BOUNDARY_TRAP =
            new RuntimeMember(JAVA_BOUNDARY, "trap", MethodTypeDesc.of(EXCEPTION, EXCEPTION), MemberKind.STATIC_METHOD);

    /// The handler of a comparison of collections whose equality helper overflowed the stack (milestone 5
    /// design 5.3): returns the `call depth exceeded` trap it raises at the comparison's line.
    public static final RuntimeMember OVERFLOWS_TRAP = new RuntimeMember(
            OVERFLOWS, "trap", MethodTypeDesc.of(EXCEPTION, STACK_OVERFLOW_ERROR), MemberKind.STATIC_METHOD);

    /// Checks a result or field value declared non-null (milestone 3 design 7.4).
    public static final RuntimeMember JAVA_BOUNDARY_CHECK_RETURNED = new RuntimeMember(
            JAVA_BOUNDARY, "checkReturned", MethodTypeDesc.of(CD_void, CD_Object), MemberKind.STATIC_METHOD);

    /// The `string` error of a mapped exception (milestone 3 design 6.2): its message, or its class's simple name.
    public static final RuntimeMember JAVA_BOUNDARY_MESSAGE_OF = new RuntimeMember(
            JAVA_BOUNDARY, "messageOf", MethodTypeDesc.of(CD_String, EXCEPTION), MemberKind.STATIC_METHOD);

    /// Tests whether the exception a mapped call threw is mapped (milestone 3 design 7.5).
    public static final RuntimeMember EXCEPTION_MAPPING_MATCHES = new RuntimeMember(
            EXCEPTION_MAPPING, "matches", MethodTypeDesc.of(CD_boolean, EXCEPTION), MemberKind.INSTANCE_METHOD);

    /// The checked conversions of `i32.toShort`, `i32.toByte` and `i32.toChar` (milestone 3 design 7.6), which trap
    /// when the value does not fit.
    public static final RuntimeMember JAVA_CONVERSIONS_TO_SHORT = javaConversion("toShort", CD_short, CD_int);

    public static final RuntimeMember JAVA_CONVERSIONS_TO_BYTE = javaConversion("toByte", CD_byte, CD_int);

    public static final RuntimeMember JAVA_CONVERSIONS_TO_CHAR = javaConversion("toChar", CD_char, CD_int);

    /// The methods of the VM's random generator behind the namespace `random` (milestone 2 design 8.1), called on
    /// the generator, a linkage entry. Its `seed` method is not listed: scripts cannot seed the generator.
    public static final RuntimeMember RANDOM_NEXT_I32 = new RuntimeMember(
            DETERMINISTIC_RANDOM, "nextI32", MethodTypeDesc.of(CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_NEXT_F32 =
            new RuntimeMember(DETERMINISTIC_RANDOM, "nextF32", MethodTypeDesc.of(CD_float), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_NEXT_I64 = new RuntimeMember(
            DETERMINISTIC_RANDOM, "nextI64", MethodTypeDesc.of(CD_long, CD_long), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_RANGE_I32 = new RuntimeMember(
            DETERMINISTIC_RANDOM, "rangeI32", MethodTypeDesc.of(CD_int, CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_RANGE_I64 = new RuntimeMember(
            DETERMINISTIC_RANDOM, "rangeI64", MethodTypeDesc.of(CD_long, CD_long, CD_long), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RANDOM_RANGE_F32 = new RuntimeMember(
            DETERMINISTIC_RANDOM,
            "rangeF32",
            MethodTypeDesc.of(CD_float, CD_float, CD_float),
            MemberKind.INSTANCE_METHOD);

    /// The accessors of the VM's return registers (milestone 4 design 7.4), called on the registers, a linkage
    /// entry, with the register's index as a constant. Their `clearReferences` is not listed: only the host entries
    /// call it.
    public static final RuntimeMember RETURN_REGISTERS_SET_INT = new RuntimeMember(
            RETURN_REGISTERS, "setInt", MethodTypeDesc.of(CD_void, CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RETURN_REGISTERS_GET_INT = new RuntimeMember(
            RETURN_REGISTERS, "getInt", MethodTypeDesc.of(CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RETURN_REGISTERS_SET_FLOAT = new RuntimeMember(
            RETURN_REGISTERS, "setFloat", MethodTypeDesc.of(CD_void, CD_int, CD_float), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RETURN_REGISTERS_GET_FLOAT = new RuntimeMember(
            RETURN_REGISTERS, "getFloat", MethodTypeDesc.of(CD_float, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RETURN_REGISTERS_SET_LONG = new RuntimeMember(
            RETURN_REGISTERS, "setLong", MethodTypeDesc.of(CD_void, CD_int, CD_long), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RETURN_REGISTERS_GET_LONG = new RuntimeMember(
            RETURN_REGISTERS, "getLong", MethodTypeDesc.of(CD_long, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RETURN_REGISTERS_SET_REFERENCE = new RuntimeMember(
            RETURN_REGISTERS,
            "setReference",
            MethodTypeDesc.of(CD_void, CD_int, CD_Object),
            MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember RETURN_REGISTERS_TAKE_REFERENCE = new RuntimeMember(
            RETURN_REGISTERS, "takeReference", MethodTypeDesc.of(CD_Object, CD_int), MemberKind.INSTANCE_METHOD);

    /// `math.sqrt`, which `length()` and `distance()` of the built-in structs also call (milestone 4 design 7.9).
    public static final RuntimeMember MATH_SQRT = math("sqrt", CD_float, CD_float);

    /// `math.sin`, which `quat.fromAxisAngle` and `slerp()` also call (milestone 4 design 7.9).
    public static final RuntimeMember MATH_SIN = math("sin", CD_float, CD_float);

    /// `math.cos`, which `quat.fromAxisAngle` also calls (milestone 4 design 7.9).
    public static final RuntimeMember MATH_COS = math("cos", CD_float, CD_float);

    /// `math.acos`, which `slerp()` also calls (milestone 4 design 7.9).
    public static final RuntimeMember MATH_ACOS = math("acos", CD_float, CD_float);

    /// `normalized()` of a `vec2`, of a `vec3`, and of a `vec4` or a `quat` (milestone 4 design 7.9): the registers
    /// first, then the components, returning the first.
    public static final RuntimeMember VECTOR_MATH_NORMALIZED_2 =
            vectorMath("normalized2", RETURN_REGISTERS, CD_float, CD_float);

    public static final RuntimeMember VECTOR_MATH_NORMALIZED_3 =
            vectorMath("normalized3", RETURN_REGISTERS, CD_float, CD_float, CD_float);
    public static final RuntimeMember VECTOR_MATH_NORMALIZED_4 =
            vectorMath("normalized4", RETURN_REGISTERS, CD_float, CD_float, CD_float, CD_float);

    /// `i32.parse(s)`, `i64.parse(s)` and `f32.parse(s)` (milestone 4 design 3.6): the registers first, then the
    /// text, returning the tag of the `Option`.
    public static final RuntimeMember NUMBERS_PARSE_I32 = new RuntimeMember(
            NUMBERS, "parseI32", MethodTypeDesc.of(CD_int, RETURN_REGISTERS, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember NUMBERS_PARSE_I64 = new RuntimeMember(
            NUMBERS, "parseI64", MethodTypeDesc.of(CD_int, RETURN_REGISTERS, CD_String), MemberKind.STATIC_METHOD);

    public static final RuntimeMember NUMBERS_PARSE_F32 = new RuntimeMember(
            NUMBERS, "parseF32", MethodTypeDesc.of(CD_int, RETURN_REGISTERS, CD_String), MemberKind.STATIC_METHOD);

    /// Creates the storage of a non-empty literal or of `filled` (milestone 5 design 2.5): its shape, a linkage
    /// entry, and its length.
    public static final RuntimeMember COLUMN_STORAGE_CREATE = new RuntimeMember(
            COLUMN_STORAGE,
            "create",
            MethodTypeDesc.of(COLUMN_STORAGE, COLUMN_SHAPE, CD_int),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember COLUMN_STORAGE_LENGTH = storageMethod("length", CD_int);

    /// The column accessors of a storage (milestone 5 design 5.1), each taking the column's number within its kind.
    public static final RuntimeMember COLUMN_STORAGE_TAG_COLUMN =
            storageMethod("tagColumn", CD_byte.arrayType(), CD_int);

    public static final RuntimeMember COLUMN_STORAGE_BOOL_COLUMN =
            storageMethod("boolColumn", CD_boolean.arrayType(), CD_int);

    public static final RuntimeMember COLUMN_STORAGE_INT_COLUMN =
            storageMethod("intColumn", CD_int.arrayType(), CD_int);

    public static final RuntimeMember COLUMN_STORAGE_FLOAT_COLUMN =
            storageMethod("floatColumn", CD_float.arrayType(), CD_int);

    public static final RuntimeMember COLUMN_STORAGE_LONG_COLUMN =
            storageMethod("longColumn", CD_long.arrayType(), CD_int);

    public static final RuntimeMember COLUMN_STORAGE_REFERENCE_COLUMN =
            storageMethod("referenceColumn", CD_Object.arrayType(), CD_int);

    /// The checks of an index from the script (milestone 5 design 5.1): each returns its argument or traps.
    public static final RuntimeMember COLUMN_STORAGE_CHECK_INDEX = storageMethod("checkIndex", CD_int, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_CHECK_INSERT_INDEX =
            storageMethod("checkInsertIndex", CD_int, CD_int);

    /// The resolution of a place for a change (milestone 5 design 2.4).
    public static final RuntimeMember COLUMN_STORAGE_IS_SHARED = storageMethod("isShared", CD_boolean);

    public static final RuntimeMember COLUMN_STORAGE_DETACH = storageMethod("detach", COLUMN_STORAGE);

    /// The resolution of a place through a host array, which is never shared, in place of a detach (milestone 5
    /// design 6.3).
    public static final RuntimeMember COLUMN_STORAGE_CHECK_NOT_LENT = storageMethod("checkNotLent", CD_void);

    /// The list operations (milestone 5 design 4.3).
    public static final RuntimeMember COLUMN_STORAGE_RESERVE_SLOT = storageMethod("reserveSlot", CD_void);

    public static final RuntimeMember COLUMN_STORAGE_APPEND_SLOT = storageMethod("appendSlot", CD_void);

    public static final RuntimeMember COLUMN_STORAGE_INSERT_SLOT = storageMethod("insertSlot", CD_void, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_REMOVE_AT = storageMethod("removeAt", CD_void, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_SWAP_REMOVE = storageMethod("swapRemove", CD_void, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_REMOVE_LAST = storageMethod("removeLast", CD_void);

    public static final RuntimeMember COLUMN_STORAGE_CLEAR = storageMethod("clear", CD_void);

    /// The copies of the first element of `filled` (milestone 5 design 1.2), counted once per element.
    public static final RuntimeMember COLUMN_STORAGE_FILL = storageMethod("fill", CD_void);

    /// The members that take a function (milestone 6 design 4.2): the check made once the place of `removeWhere`
    /// or `sortBy` is resolved, the marks of `removeWhere` and its compaction, the keys of `sortBy`, and the sorts.
    public static final RuntimeMember COLUMN_STORAGE_CHECK_UNPINNED = storageMethod("checkUnpinned", CD_void);

    public static final RuntimeMember COLUMN_STORAGE_MARK_FOR_REMOVAL =
            storageMethod("markForRemoval", CD_void, CD_int, CD_boolean);

    public static final RuntimeMember COLUMN_STORAGE_REMOVE_MARKED = storageMethod("removeMarked", CD_int);

    public static final RuntimeMember COLUMN_STORAGE_SET_INT_KEY = storageMethod("setIntKey", CD_void, CD_int, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_SET_FLOAT_KEY =
            storageMethod("setFloatKey", CD_void, CD_int, CD_float);

    public static final RuntimeMember COLUMN_STORAGE_SET_LONG_KEY =
            storageMethod("setLongKey", CD_void, CD_int, CD_long);

    public static final RuntimeMember COLUMN_STORAGE_SET_REFERENCE_KEY =
            storageMethod("setReferenceKey", CD_void, CD_int, CD_Object);

    public static final RuntimeMember COLUMN_STORAGE_SORT_BY_KEYS = storageMethod("sortByKeys", CD_void, CD_boolean);

    public static final RuntimeMember COLUMN_STORAGE_SORT_ELEMENTS = storageMethod("sortElements", CD_void, CD_boolean);

    /// The counting of value semantics (milestone 5 design 2.3): a retain returns what to store, a release `null`.
    public static final RuntimeMember COLUMN_STORAGE_RETAIN = new RuntimeMember(
            COLUMN_STORAGE, "retain", MethodTypeDesc.of(COLUMN_STORAGE, COLUMN_STORAGE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember COLUMN_STORAGE_RELEASE = new RuntimeMember(
            COLUMN_STORAGE, "release", MethodTypeDesc.of(COLUMN_STORAGE, COLUMN_STORAGE), MemberKind.STATIC_METHOD);

    /// The replacement check of a store over a collection (milestone 5 design 5.4 rule 3).
    public static final RuntimeMember COLUMN_STORAGE_REQUIRE_REPLACEABLE = new RuntimeMember(
            COLUMN_STORAGE, "requireReplaceable", MethodTypeDesc.of(CD_void, COLUMN_STORAGE), MemberKind.STATIC_METHOD);

    /// Creates the storage of a non-empty map literal (milestone 5 design 2.5): its shape, a linkage entry, and the
    /// number of entries it has room for.
    public static final RuntimeMember MAP_STORAGE_CREATE = new RuntimeMember(
            MAP_STORAGE, "create", MethodTypeDesc.of(MAP_STORAGE, COLUMN_SHAPE, CD_int), MemberKind.STATIC_METHOD);

    /// The sizes of a map (milestone 5 design 4.4): its length, and its entries including the removed ones.
    public static final RuntimeMember MAP_STORAGE_LENGTH = mapMethod("length", CD_int);

    public static final RuntimeMember MAP_STORAGE_ENTRY_COUNT = mapMethod("entryCount", CD_int);

    /// The column accessors of a map's entries (milestone 5 design 4.4), the key's columns then the value's.
    public static final RuntimeMember MAP_STORAGE_TAG_COLUMN = mapMethod("tagColumn", CD_byte.arrayType(), CD_int);

    public static final RuntimeMember MAP_STORAGE_BOOL_COLUMN = mapMethod("boolColumn", CD_boolean.arrayType(), CD_int);

    public static final RuntimeMember MAP_STORAGE_INT_COLUMN = mapMethod("intColumn", CD_int.arrayType(), CD_int);

    public static final RuntimeMember MAP_STORAGE_FLOAT_COLUMN = mapMethod("floatColumn", CD_float.arrayType(), CD_int);

    public static final RuntimeMember MAP_STORAGE_LONG_COLUMN = mapMethod("longColumn", CD_long.arrayType(), CD_int);

    public static final RuntimeMember MAP_STORAGE_REFERENCE_COLUMN =
            mapMethod("referenceColumn", CD_Object.arrayType(), CD_int);

    /// The read-only arrays of a map (milestone 5 design 4.4, 8.3), whose elements generated code may load but
    /// never store.
    public static final RuntimeMember MAP_STORAGE_REMOVED_COLUMN = mapMethod("removedColumn", CD_boolean.arrayType());

    public static final RuntimeMember MAP_STORAGE_HASH_COLUMN = mapMethod("hashColumn", CD_int.arrayType());

    public static final RuntimeMember MAP_STORAGE_INDEX_COLUMN = mapMethod("indexColumn", CD_int.arrayType());

    /// The probes of a lookup (milestone 5 design 4.4, 5.3): the first slot of a hash, and the next slot.
    public static final RuntimeMember MAP_STORAGE_FIRST_SLOT = mapMethod("firstSlot", CD_int, CD_int);

    public static final RuntimeMember MAP_STORAGE_NEXT_SLOT = mapMethod("nextSlot", CD_int, CD_int);

    /// The check of a lookup's result: the entry, or the `key not found` trap (milestone 5 design 8.5).
    public static final RuntimeMember MAP_STORAGE_CHECK_FOUND = mapMethod("checkFound", CD_int, CD_int);

    /// The map operations (milestone 5 design 4.4).
    public static final RuntimeMember MAP_STORAGE_RESERVE_ENTRY = mapMethod("reserveEntry", CD_void, CD_int);

    public static final RuntimeMember MAP_STORAGE_APPEND_ENTRY = mapMethod("appendEntry", CD_void);

    public static final RuntimeMember MAP_STORAGE_REMOVE_ENTRY = mapMethod("removeEntry", CD_void, CD_int);

    public static final RuntimeMember MAP_STORAGE_CLEAR = mapMethod("clear", CD_void);

    /// The resolution of a place for a change (milestone 5 design 2.4).
    public static final RuntimeMember MAP_STORAGE_IS_SHARED = mapMethod("isShared", CD_boolean);

    public static final RuntimeMember MAP_STORAGE_DETACH = mapMethod("detach", MAP_STORAGE);

    /// The counting of value semantics (milestone 5 design 2.3) and the replacement check (5.4 rule 3) of maps.
    public static final RuntimeMember MAP_STORAGE_RETAIN = new RuntimeMember(
            MAP_STORAGE, "retain", MethodTypeDesc.of(MAP_STORAGE, MAP_STORAGE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember MAP_STORAGE_RELEASE = new RuntimeMember(
            MAP_STORAGE, "release", MethodTypeDesc.of(MAP_STORAGE, MAP_STORAGE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember MAP_STORAGE_REQUIRE_REPLACEABLE = new RuntimeMember(
            MAP_STORAGE, "requireReplaceable", MethodTypeDesc.of(CD_void, MAP_STORAGE), MemberKind.STATIC_METHOD);

    /// The column accessors, whose results are the only arrays generated code may read and write elements of besides
    /// the `String` arrays it creates (milestone 5 design 8.3).
    public static final List<RuntimeMember> COLUMN_ACCESSORS = List.of(
            COLUMN_STORAGE_TAG_COLUMN,
            COLUMN_STORAGE_BOOL_COLUMN,
            COLUMN_STORAGE_INT_COLUMN,
            COLUMN_STORAGE_FLOAT_COLUMN,
            COLUMN_STORAGE_LONG_COLUMN,
            COLUMN_STORAGE_REFERENCE_COLUMN,
            MAP_STORAGE_TAG_COLUMN,
            MAP_STORAGE_BOOL_COLUMN,
            MAP_STORAGE_INT_COLUMN,
            MAP_STORAGE_FLOAT_COLUMN,
            MAP_STORAGE_LONG_COLUMN,
            MAP_STORAGE_REFERENCE_COLUMN);

    /// The accessors of a map's read-only arrays, whose elements generated code may load but never store (milestone 5
    /// design 8.3).
    public static final List<RuntimeMember> READ_ONLY_COLUMN_ACCESSORS =
            List.of(MAP_STORAGE_REMOVED_COLUMN, MAP_STORAGE_HASH_COLUMN, MAP_STORAGE_INDEX_COLUMN);

    /// The methods of the VM's pin stack (milestone 5 design 3.2), called on the stack, a linkage entry.
    public static final RuntimeMember PIN_STACK_DEPTH =
            new RuntimeMember(PIN_STACK, "depth", MethodTypeDesc.of(CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember PIN_STACK_PIN =
            new RuntimeMember(PIN_STACK, "pin", MethodTypeDesc.of(CD_void, COLUMN_STORAGE), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember PIN_STACK_PROTECT = new RuntimeMember(
            PIN_STACK, "protect", MethodTypeDesc.of(CD_void, COLUMN_STORAGE), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember PIN_STACK_PIN_MAP =
            new RuntimeMember(PIN_STACK, "pin", MethodTypeDesc.of(CD_void, MAP_STORAGE), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember PIN_STACK_PROTECT_MAP = new RuntimeMember(
            PIN_STACK, "protect", MethodTypeDesc.of(CD_void, MAP_STORAGE), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember PIN_STACK_UNWIND_TO =
            new RuntimeMember(PIN_STACK, "unwindTo", MethodTypeDesc.of(CD_void, CD_int), MemberKind.INSTANCE_METHOD);

    /// The test-only borrow checker (milestone 5 design 13), which only code compiled with it calls.
    public static final RuntimeMember BORROW_CHECKS_READ = new RuntimeMember(
            BORROW_CHECKS, "read", MethodTypeDesc.of(CD_int, COLUMN_STORAGE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_CHECK = new RuntimeMember(
            BORROW_CHECKS,
            "check",
            MethodTypeDesc.of(CD_void, COLUMN_STORAGE, CD_int, CD_int, CD_int),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_HELD = new RuntimeMember(
            BORROW_CHECKS, "held", MethodTypeDesc.of(CD_void, COLUMN_STORAGE, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_CHANGED = new RuntimeMember(
            BORROW_CHECKS, "changed", MethodTypeDesc.of(CD_void, COLUMN_STORAGE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_READ_MAP =
            new RuntimeMember(BORROW_CHECKS, "read", MethodTypeDesc.of(CD_int, MAP_STORAGE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_CHECK_MAP = new RuntimeMember(
            BORROW_CHECKS,
            "check",
            MethodTypeDesc.of(CD_void, MAP_STORAGE, CD_int, CD_int, CD_int),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_HELD_MAP = new RuntimeMember(
            BORROW_CHECKS, "held", MethodTypeDesc.of(CD_void, MAP_STORAGE, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_CHANGED_MAP = new RuntimeMember(
            BORROW_CHECKS, "changed", MethodTypeDesc.of(CD_void, MAP_STORAGE), MemberKind.STATIC_METHOD);

    /// The creation of a lambda's value (milestone 6 design F4): a new value of a slot, a linkage entry, whose
    /// captures generated code then writes.
    public static final RuntimeMember FUNCTION_SLOT_NEW_VALUE =
            new RuntimeMember(FUNCTION_SLOT, "newValue", MethodTypeDesc.of(FUNCTION_VALUE), MemberKind.INSTANCE_METHOD);

    /// The target of a function value, which a call through it invokes (milestone 6 design 2.3).
    public static final RuntimeMember FUNCTION_VALUE_TARGET = functionValueMethod("target", CD_MethodHandle);

    /// The accessors of a function value's captures (milestone 6 design 2.1): the reads of a lambda's prologue,
    /// and the writes of a value being created.
    public static final RuntimeMember FUNCTION_VALUE_INT_CAPTURE = functionValueMethod("intCapture", CD_int, CD_int);

    public static final RuntimeMember FUNCTION_VALUE_FLOAT_CAPTURE =
            functionValueMethod("floatCapture", CD_float, CD_int);

    public static final RuntimeMember FUNCTION_VALUE_LONG_CAPTURE = functionValueMethod("longCapture", CD_long, CD_int);

    public static final RuntimeMember FUNCTION_VALUE_REFERENCE_CAPTURE =
            functionValueMethod("referenceCapture", CD_Object, CD_int);

    public static final RuntimeMember FUNCTION_VALUE_INIT_INT = functionValueMethod("initInt", CD_void, CD_int, CD_int);

    public static final RuntimeMember FUNCTION_VALUE_INIT_FLOAT =
            functionValueMethod("initFloat", CD_void, CD_int, CD_float);

    public static final RuntimeMember FUNCTION_VALUE_INIT_LONG =
            functionValueMethod("initLong", CD_void, CD_int, CD_long);

    public static final RuntimeMember FUNCTION_VALUE_INIT_REFERENCE =
            functionValueMethod("initReference", CD_void, CD_int, CD_Object);

    /// The counting of function values (milestone 6 design 3): a retain returns what to store, a release
    /// `null`.
    public static final RuntimeMember FUNCTION_VALUE_RETAIN = new RuntimeMember(
            FUNCTION_VALUE, "retain", MethodTypeDesc.of(FUNCTION_VALUE, FUNCTION_VALUE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember FUNCTION_VALUE_RELEASE = new RuntimeMember(
            FUNCTION_VALUE, "release", MethodTypeDesc.of(FUNCTION_VALUE, FUNCTION_VALUE), MemberKind.STATIC_METHOD);

    /// The protection of a function value (milestone 6 design F2, F6).
    public static final RuntimeMember PIN_STACK_PROTECT_FUNCTION = new RuntimeMember(
            PIN_STACK, "protect", MethodTypeDesc.of(CD_void, FUNCTION_VALUE), MemberKind.INSTANCE_METHOD);

    /// The creation of a scoped value on the arena (milestone 6 design F11), which the pin stack's `unwindTo`
    /// pops.
    public static final RuntimeMember PIN_STACK_PUSH_SCOPED = new RuntimeMember(
            PIN_STACK, "pushScoped", MethodTypeDesc.of(FUNCTION_VALUE, FUNCTION_SLOT), MemberKind.INSTANCE_METHOD);

    /// The borrow checker's checks of function values and of their captures (milestone 6 design 3, plan
    /// refinement 10).
    public static final RuntimeMember BORROW_CHECKS_READ_FUNCTION = new RuntimeMember(
            BORROW_CHECKS, "read", MethodTypeDesc.of(CD_int, FUNCTION_VALUE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_CHECK_FUNCTION = new RuntimeMember(
            BORROW_CHECKS,
            "check",
            MethodTypeDesc.of(CD_void, FUNCTION_VALUE, CD_int, CD_int, CD_int),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_HELD_FUNCTION = new RuntimeMember(
            BORROW_CHECKS, "held", MethodTypeDesc.of(CD_void, FUNCTION_VALUE, CD_int), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_RECORD_CAPTURES = new RuntimeMember(
            BORROW_CHECKS, "recordCaptures", MethodTypeDesc.of(CD_void, FUNCTION_VALUE), MemberKind.STATIC_METHOD);

    public static final RuntimeMember BORROW_CHECKS_CHECK_CAPTURE = new RuntimeMember(
            BORROW_CHECKS,
            "checkCapture",
            MethodTypeDesc.of(CD_void, FUNCTION_VALUE, CD_int, CD_int),
            MemberKind.STATIC_METHOD);

    /// The conversion of a function value passed to Java where a host functional interface is expected
    /// (milestone 6 design 5.2), on the converter of the interface, a linkage entry: generated code casts the
    /// result to the interface.
    public static final RuntimeMember JAVA_ADAPTER_TO_JAVA = new RuntimeMember(
            JAVA_ADAPTER, "toJava", MethodTypeDesc.of(CD_Object, FUNCTION_VALUE), MemberKind.INSTANCE_METHOD);

    /// The subscription of a handler to an event (milestone 6 design 9.3), on the subscriber of the event of the
    /// unit's installation, a linkage entry, which retains the handler (F9) and returns the new subscription.
    public static final RuntimeMember EVENT_SUBSCRIBER_SUBSCRIBE = new RuntimeMember(
            EVENT_SUBSCRIBER, "subscribe", MethodTypeDesc.of(SUBSCRIPTION, FUNCTION_VALUE), MemberKind.INSTANCE_METHOD);

    /// The cancellation of a subscription (milestone 6 design 9.3), which releases its handler (F9).
    public static final RuntimeMember SUBSCRIPTION_CANCEL =
            new RuntimeMember(SUBSCRIPTION, "cancel", MethodTypeDesc.of(CD_void), MemberKind.INSTANCE_METHOD);

    /// The creation of a coroutine (milestone 10 design 4.1), on the starter of the module whose code starts it, a
    /// linkage entry, from the resume slot of its function and the number of its result's scalars of each kind,
    /// which the start method then fills and starts.
    public static final RuntimeMember COROUTINE_STARTER_CREATE = new RuntimeMember(
            COROUTINE_STARTER,
            "create",
            MethodTypeDesc.of(COROUTINE_FRAME, FUNCTION_SLOT, CD_int, CD_int, CD_int, CD_int),
            MemberKind.INSTANCE_METHOD);

    /// The first run of a coroutine the start method filled, which returns its handle.
    public static final RuntimeMember COROUTINE_STARTER_START = new RuntimeMember(
            COROUTINE_STARTER,
            "start",
            MethodTypeDesc.of(COROUTINE_HANDLE, COROUTINE_FRAME),
            MemberKind.INSTANCE_METHOD);

    /// The state a resume method goes on from, which its prologue's `tableswitch` reads (milestone 10 design 4.3).
    public static final RuntimeMember COROUTINE_FRAME_STATE =
            new RuntimeMember(COROUTINE_FRAME, "state", MethodTypeDesc.of(CD_int), MemberKind.INSTANCE_METHOD);

    /// The reads of a frame slot, by kind, which a reload makes.
    public static final RuntimeMember COROUTINE_FRAME_INT_SLOT = new RuntimeMember(
            COROUTINE_FRAME, "intSlot", MethodTypeDesc.of(CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_FLOAT_SLOT = new RuntimeMember(
            COROUTINE_FRAME, "floatSlot", MethodTypeDesc.of(CD_float, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_LONG_SLOT = new RuntimeMember(
            COROUTINE_FRAME, "longSlot", MethodTypeDesc.of(CD_long, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_REFERENCE_SLOT = new RuntimeMember(
            COROUTINE_FRAME, "referenceSlot", MethodTypeDesc.of(CD_Object, CD_int), MemberKind.INSTANCE_METHOD);

    /// The stores into a frame slot, by kind, which a spill and the start method make.
    public static final RuntimeMember COROUTINE_FRAME_STORE_INT = new RuntimeMember(
            COROUTINE_FRAME, "storeInt", MethodTypeDesc.of(CD_void, CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_STORE_FLOAT = new RuntimeMember(
            COROUTINE_FRAME, "storeFloat", MethodTypeDesc.of(CD_void, CD_int, CD_float), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_STORE_LONG = new RuntimeMember(
            COROUTINE_FRAME, "storeLong", MethodTypeDesc.of(CD_void, CD_int, CD_long), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_STORE_REFERENCE = new RuntimeMember(
            COROUTINE_FRAME,
            "storeReference",
            MethodTypeDesc.of(CD_void, CD_int, CD_Object),
            MemberKind.INSTANCE_METHOD);

    /// The suspensions of `wait next`, `wait seconds` and `wait n ticks`, which return what the resume method
    /// returns.
    public static final RuntimeMember COROUTINE_FRAME_SUSPEND_NEXT = new RuntimeMember(
            COROUTINE_FRAME, "suspendNext", MethodTypeDesc.of(CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_SUSPEND_FOR = new RuntimeMember(
            COROUTINE_FRAME, "suspendFor", MethodTypeDesc.of(CD_int, CD_int, CD_float), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_SUSPEND_TICKS = new RuntimeMember(
            COROUTINE_FRAME, "suspendTicks", MethodTypeDesc.of(CD_int, CD_int, CD_long), MemberKind.INSTANCE_METHOD);

    /// The join of `wait handle;` and `wait f(args)` (milestone 10 design 4.5): the state, the coroutine joined and
    /// whether the waiter owns it; whether the waiter goes on at once.
    public static final RuntimeMember COROUTINE_FRAME_JOIN = new RuntimeMember(
            COROUTINE_FRAME,
            "join",
            MethodTypeDesc.of(CD_boolean, CD_int, COROUTINE_HANDLE, CD_boolean),
            MemberKind.INSTANCE_METHOD);

    /// The stores of a coroutine's result by a `return` (milestone 10 design 4.6), by the kind of its first scalar,
    /// the others read from the return registers.
    public static final RuntimeMember COROUTINE_FRAME_FINISH_INT = new RuntimeMember(
            COROUTINE_FRAME, "finishInt", MethodTypeDesc.of(CD_void, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_FINISH_FLOAT = new RuntimeMember(
            COROUTINE_FRAME, "finishFloat", MethodTypeDesc.of(CD_void, CD_float), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_FINISH_LONG = new RuntimeMember(
            COROUTINE_FRAME, "finishLong", MethodTypeDesc.of(CD_void, CD_long), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_FINISH_REFERENCE = new RuntimeMember(
            COROUTINE_FRAME, "finishReference", MethodTypeDesc.of(CD_void, CD_Object), MemberKind.INSTANCE_METHOD);

    /// The takes of the result of the child a `wait f(args)` joined, by the kind of its first scalar, which they
    /// return, the others written into the return registers, as a call returns them; and the end of a join whose
    /// child has no result.
    public static final RuntimeMember COROUTINE_FRAME_TAKE_RESULT_INT =
            new RuntimeMember(COROUTINE_FRAME, "takeResultInt", MethodTypeDesc.of(CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_TAKE_RESULT_FLOAT = new RuntimeMember(
            COROUTINE_FRAME, "takeResultFloat", MethodTypeDesc.of(CD_float), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_TAKE_RESULT_LONG = new RuntimeMember(
            COROUTINE_FRAME, "takeResultLong", MethodTypeDesc.of(CD_long), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_TAKE_RESULT_REFERENCE = new RuntimeMember(
            COROUTINE_FRAME, "takeResultReference", MethodTypeDesc.of(CD_Object), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_FRAME_END_JOIN =
            new RuntimeMember(COROUTINE_FRAME, "endJoin", MethodTypeDesc.of(CD_void), MemberKind.INSTANCE_METHOD);

    /// The members of a `Coroutine` handle (milestone 10 design 2.5): `c.done` and `c.cancel()`.
    public static final RuntimeMember COROUTINE_HANDLE_DONE =
            new RuntimeMember(COROUTINE_HANDLE, "done", MethodTypeDesc.of(CD_boolean), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember COROUTINE_HANDLE_CANCEL =
            new RuntimeMember(COROUTINE_HANDLE, "cancel", MethodTypeDesc.of(CD_void), MemberKind.INSTANCE_METHOD);

    /// The borrow checker's assertion at a suspension that the coroutine's call left nothing on the pin stack
    /// (milestone 10 design 4.3), which only code compiled with it calls.
    public static final RuntimeMember BORROW_CHECKS_CHECK_SUSPENSION = new RuntimeMember(
            BORROW_CHECKS,
            "checkSuspension",
            MethodTypeDesc.of(CD_void, COROUTINE_FRAME, CD_int),
            MemberKind.STATIC_METHOD);

    /// The members of an event's registry that the event bridge unit's dispatch methods call (milestone 6
    /// design 9.5): only the bridge unit may call them, not a module's code ([#findEventBridgeMember]).
    public static final RuntimeMember EVENT_REGISTRY_SNAPSHOT = new RuntimeMember(
            EVENT_REGISTRY, "snapshot", MethodTypeDesc.of(SUBSCRIPTION.arrayType()), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember EVENT_REGISTRY_SIZE = new RuntimeMember(
            EVENT_REGISTRY, "size", MethodTypeDesc.of(CD_int, SUBSCRIPTION.arrayType()), MemberKind.STATIC_METHOD);

    public static final RuntimeMember EVENT_REGISTRY_ACTIVE_VALUE = new RuntimeMember(
            EVENT_REGISTRY,
            "activeValue",
            MethodTypeDesc.of(FUNCTION_VALUE, SUBSCRIPTION.arrayType(), CD_int),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember EVENT_REGISTRY_ENTER = new RuntimeMember(
            EVENT_REGISTRY, "enter", MethodTypeDesc.of(CD_int, FUNCTION_VALUE), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember EVENT_REGISTRY_TRAPPED = new RuntimeMember(
            EVENT_REGISTRY,
            "trapped",
            MethodTypeDesc.of(SCRIPT_TRAP, SCRIPT_TRAP, CD_int, SCRIPT_TRAP),
            MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember EVENT_REGISTRY_LEAVE =
            new RuntimeMember(EVENT_REGISTRY, "leave", MethodTypeDesc.of(CD_void, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember EVENT_REGISTRY_FINISH = new RuntimeMember(
            EVENT_REGISTRY, "finish", MethodTypeDesc.of(CD_void, SCRIPT_TRAP), MemberKind.INSTANCE_METHOD);

    /// The VM's meter (milestone 8 design MT1), a class generated code may name only in a metered compile.
    public static final ClassDesc METER = describe(Meter.class);

    /// The charging methods of the meter, called on the meter, a linkage entry: the only members of it a metered
    /// compile may call, and an unmetered one none (milestone 8 plan refinement 5).
    public static final RuntimeMember METER_ENTER =
            new RuntimeMember(METER, "enter", MethodTypeDesc.of(CD_void, CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember METER_LEAVE =
            new RuntimeMember(METER, "leave", MethodTypeDesc.of(CD_void, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember METER_CHARGE =
            new RuntimeMember(METER, "charge", MethodTypeDesc.of(CD_void, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember METER_CHUNK =
            new RuntimeMember(METER, "chunk", MethodTypeDesc.of(CD_int, CD_int, CD_int), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember METER_CHARGE_ITERATIONS = new RuntimeMember(
            METER, "chargeIterations", MethodTypeDesc.of(CD_void, CD_long, CD_int), MemberKind.INSTANCE_METHOD);

    /// The stores of a metered compile into a variable that may hold a string (milestone 8 design VS2): the cell, the
    /// value, then the meter.
    public static final RuntimeMember METER_SET_STRING = new RuntimeMember(
            METER, "setString", MethodTypeDesc.of(CD_void, STRING_CELL, CD_String, METER), MemberKind.STATIC_METHOD);

    public static final RuntimeMember METER_SET_REFERENCE = new RuntimeMember(
            METER,
            "setReference",
            MethodTypeDesc.of(CD_void, REFERENCE_CELL, CD_Object, METER),
            MemberKind.STATIC_METHOD);

    /// The stores of a metered compile into a reference column that is not counted (milestone 8 design VS2): the
    /// column, the index, the value, then the storage.
    public static final RuntimeMember COLUMN_STORAGE_STORE_REFERENCE = new RuntimeMember(
            COLUMN_STORAGE,
            "storeReference",
            MethodTypeDesc.of(CD_void, CD_Object.arrayType(), CD_int, CD_Object, COLUMN_STORAGE),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember MAP_STORAGE_STORE_REFERENCE = new RuntimeMember(
            MAP_STORAGE,
            "storeReference",
            MethodTypeDesc.of(CD_void, CD_Object.arrayType(), CD_int, CD_Object, MAP_STORAGE),
            MemberKind.STATIC_METHOD);

    /// What a metered compile calls for a store of several scalars, two or more of which may hold a string
    /// (milestone 8 design 9): the change of the VM's size each makes, a cell's from the bytes of its old and new
    /// strings, a column's from `referenceChange` (the column, the index, the value, then the storage), summed,
    /// then checked once by the meter's `change` before the first write.
    public static final RuntimeMember METER_CHANGE =
            new RuntimeMember(METER, "change", MethodTypeDesc.of(CD_void, CD_long), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember METER_REFERENCE_BYTES =
            new RuntimeMember(METER, "referenceBytes", MethodTypeDesc.of(CD_long, CD_Object), MemberKind.STATIC_METHOD);

    public static final RuntimeMember COLUMN_STORAGE_REFERENCE_CHANGE = new RuntimeMember(
            COLUMN_STORAGE,
            "referenceChange",
            MethodTypeDesc.of(CD_long, CD_Object.arrayType(), CD_int, CD_Object, COLUMN_STORAGE),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember MAP_STORAGE_REFERENCE_CHANGE = new RuntimeMember(
            MAP_STORAGE,
            "referenceChange",
            MethodTypeDesc.of(CD_long, CD_Object.arrayType(), CD_int, CD_Object, MAP_STORAGE),
            MemberKind.STATIC_METHOD);

    /// The metered twins of the operations generated code calls once per element (milestone 8 design MT6): each
    /// accounts the VM's size, then does what its unmetered twin does.
    public static final RuntimeMember COLUMN_STORAGE_APPEND_SLOT_METERED = storageMethod("appendSlotMetered", CD_void);

    public static final RuntimeMember COLUMN_STORAGE_INSERT_SLOT_METERED =
            storageMethod("insertSlotMetered", CD_void, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_REMOVE_AT_METERED =
            storageMethod("removeAtMetered", CD_void, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_REMOVE_MARKED_METERED =
            storageMethod("removeMarkedMetered", CD_int);

    public static final RuntimeMember COLUMN_STORAGE_SWAP_REMOVE_METERED =
            storageMethod("swapRemoveMetered", CD_void, CD_int);

    public static final RuntimeMember COLUMN_STORAGE_REMOVE_LAST_METERED = storageMethod("removeLastMetered", CD_void);

    public static final RuntimeMember COLUMN_STORAGE_CHECK_UNPINNED_METERED =
            storageMethod("checkUnpinnedMetered", CD_void);

    public static final RuntimeMember FUNCTION_SLOT_NEW_VALUE_METERED = new RuntimeMember(
            FUNCTION_SLOT, "newValueMetered", MethodTypeDesc.of(FUNCTION_VALUE), MemberKind.INSTANCE_METHOD);

    public static final RuntimeMember MAP_STORAGE_APPEND_ENTRY_METERED = mapMethod("appendEntryMetered", CD_void);

    public static final RuntimeMember MAP_STORAGE_REMOVE_ENTRY_METERED =
            mapMethod("removeEntryMetered", CD_void, CD_int);

    public static final RuntimeMember FUNCTION_VALUE_INIT_REFERENCE_METERED =
            functionValueMethod("initReferenceMetered", CD_void, CD_int, CD_Object);

    /// The metered twins of the creations generated code calls, which charge the new storage's scalars (milestone 8
    /// design 4.3).
    public static final RuntimeMember COLUMN_STORAGE_CREATE_METERED = new RuntimeMember(
            COLUMN_STORAGE,
            "createMetered",
            MethodTypeDesc.of(COLUMN_STORAGE, COLUMN_SHAPE, CD_int),
            MemberKind.STATIC_METHOD);

    public static final RuntimeMember MAP_STORAGE_CREATE_METERED = new RuntimeMember(
            MAP_STORAGE,
            "createMetered",
            MethodTypeDesc.of(MAP_STORAGE, COLUMN_SHAPE, CD_int),
            MemberKind.STATIC_METHOD);

    /// The members whose work grows with their strings (milestone 8 design 4.3), or that create strings (AL2), each
    /// of which has a metered entry point, [#chargedEntry(RuntimeMember)]: string operations, parsing and the text
    /// forms.
    private static final List<RuntimeMember> CHARGED_STRING_WORK = List.of(
            TEXT_FORM_OF_I32,
            TEXT_FORM_OF_I64,
            TEXT_FORM_OF_F32,
            STRINGS_CONCAT,
            STRING_EQUALS,
            STRING_COMPARE_TO,
            STRING_STARTS_WITH,
            STRING_ENDS_WITH,
            STRING_INDEX_OF,
            STRINGS_SUBSTRING,
            STRINGS_CONTAINS,
            STRINGS_TRIM,
            STRINGS_EQUALS_NULLABLE,
            STRINGS_INTERPOLATE_2,
            STRINGS_INTERPOLATE_3,
            STRINGS_INTERPOLATE_4,
            STRINGS_INTERPOLATE_ARRAY,
            TEXT_FORMS_QUOTED,
            TEXT_FORMS_LIST,
            TEXT_FORMS_MAP,
            NUMBERS_PARSE_I32,
            NUMBERS_PARSE_I64,
            NUMBERS_PARSE_F32);

    /// Each member that has a metered twin, followed by its twin.
    private static final List<RuntimeMember> METERED_TWINS = Stream.concat(
                    CHARGED_STRING_WORK.stream().flatMap(member -> Stream.of(member, chargedEntry(member))),
                    Stream.of(
                            COLUMN_STORAGE_CREATE,
                            COLUMN_STORAGE_CREATE_METERED,
                            MAP_STORAGE_CREATE,
                            MAP_STORAGE_CREATE_METERED,
                            COLUMN_STORAGE_APPEND_SLOT,
                            COLUMN_STORAGE_APPEND_SLOT_METERED,
                            COLUMN_STORAGE_INSERT_SLOT,
                            COLUMN_STORAGE_INSERT_SLOT_METERED,
                            COLUMN_STORAGE_REMOVE_AT,
                            COLUMN_STORAGE_REMOVE_AT_METERED,
                            COLUMN_STORAGE_SWAP_REMOVE,
                            COLUMN_STORAGE_SWAP_REMOVE_METERED,
                            COLUMN_STORAGE_REMOVE_LAST,
                            COLUMN_STORAGE_REMOVE_LAST_METERED,
                            COLUMN_STORAGE_REMOVE_MARKED,
                            COLUMN_STORAGE_REMOVE_MARKED_METERED,
                            COLUMN_STORAGE_CHECK_UNPINNED,
                            COLUMN_STORAGE_CHECK_UNPINNED_METERED,
                            FUNCTION_SLOT_NEW_VALUE,
                            FUNCTION_SLOT_NEW_VALUE_METERED,
                            MAP_STORAGE_APPEND_ENTRY,
                            MAP_STORAGE_APPEND_ENTRY_METERED,
                            MAP_STORAGE_REMOVE_ENTRY,
                            MAP_STORAGE_REMOVE_ENTRY_METERED,
                            FUNCTION_VALUE_INIT_REFERENCE,
                            FUNCTION_VALUE_INIT_REFERENCE_METERED))
            .toList();

    private static final List<RuntimeMember> METER_MEMBERS = List.of(
            METER_ENTER,
            METER_LEAVE,
            METER_CHARGE,
            METER_CHUNK,
            METER_CHARGE_ITERATIONS,
            METER_SET_STRING,
            METER_SET_REFERENCE,
            COLUMN_STORAGE_STORE_REFERENCE,
            MAP_STORAGE_STORE_REFERENCE,
            METER_CHANGE,
            METER_REFERENCE_BYTES,
            COLUMN_STORAGE_REFERENCE_CHANGE,
            MAP_STORAGE_REFERENCE_CHANGE,
            COLUMN_STORAGE_APPEND_SLOT_METERED,
            COLUMN_STORAGE_INSERT_SLOT_METERED,
            COLUMN_STORAGE_REMOVE_AT_METERED,
            COLUMN_STORAGE_SWAP_REMOVE_METERED,
            COLUMN_STORAGE_REMOVE_LAST_METERED,
            COLUMN_STORAGE_REMOVE_MARKED_METERED,
            COLUMN_STORAGE_CHECK_UNPINNED_METERED,
            FUNCTION_SLOT_NEW_VALUE_METERED,
            MAP_STORAGE_APPEND_ENTRY_METERED,
            MAP_STORAGE_REMOVE_ENTRY_METERED,
            FUNCTION_VALUE_INIT_REFERENCE_METERED,
            COLUMN_STORAGE_CREATE_METERED,
            MAP_STORAGE_CREATE_METERED);

    private static final List<RuntimeMember> METERED_MEMBERS = Stream.concat(
                    METER_MEMBERS.stream(), CHARGED_STRING_WORK.stream().map(CompilerRuntime::chargedEntry))
            .toList();

    private static final List<RuntimeMember> EVENT_BRIDGE_MEMBERS = List.of(
            EVENT_REGISTRY_SNAPSHOT,
            EVENT_REGISTRY_SIZE,
            EVENT_REGISTRY_ACTIVE_VALUE,
            EVENT_REGISTRY_ENTER,
            EVENT_REGISTRY_TRAPPED,
            EVENT_REGISTRY_LEAVE,
            EVENT_REGISTRY_FINISH);

    /// The functions of the namespace `math` (design 7), every form of each: static methods of `DeterministicMath`
    /// whose parameters and results are `int` (`i32`), `long` (`i64`) or `float` (`f32`).
    public static final List<RuntimeMember> MATH_FUNCTIONS = List.of(
            math("abs", CD_int, CD_int),
            math("abs", CD_long, CD_long),
            math("abs", CD_float, CD_float),
            math("min", CD_int, CD_int, CD_int),
            math("min", CD_long, CD_long, CD_long),
            math("min", CD_float, CD_float, CD_float),
            math("max", CD_int, CD_int, CD_int),
            math("max", CD_long, CD_long, CD_long),
            math("max", CD_float, CD_float, CD_float),
            math("clamp", CD_int, CD_int, CD_int, CD_int),
            math("clamp", CD_long, CD_long, CD_long, CD_long),
            math("clamp", CD_float, CD_float, CD_float, CD_float),
            math("sign", CD_int, CD_int),
            math("sign", CD_long, CD_long),
            math("sign", CD_float, CD_float),
            math("floor", CD_float, CD_float),
            math("ceil", CD_float, CD_float),
            math("trunc", CD_float, CD_float),
            math("round", CD_float, CD_float),
            MATH_SQRT,
            math("pow", CD_long, CD_long, CD_int),
            math("pow", CD_float, CD_float, CD_float),
            math("exp", CD_float, CD_float),
            math("log", CD_float, CD_float),
            MATH_SIN,
            MATH_COS,
            math("tan", CD_float, CD_float),
            math("asin", CD_float, CD_float),
            MATH_ACOS,
            math("atan", CD_float, CD_float),
            math("atan2", CD_float, CD_float, CD_float),
            math("hypot", CD_float, CD_float, CD_float),
            math("lerp", CD_float, CD_float, CD_float, CD_float),
            math("mulDiv", CD_long, CD_long, CD_long, CD_long),
            math("mulDivRound", CD_long, CD_long, CD_long, CD_long),
            math("mulDivCeil", CD_long, CD_long, CD_long, CD_long));

    private static final List<RuntimeMember> MEMBERS = Stream.concat(
                    Stream.of(
                            LINKAGE_ENTRY,
                            LINKAGE_CALL_SITE,
                            LINKAGE_HOST_MEMBER,
                            LINKAGE_EMPTY_HANDLE,
                            VM_SERVICES_PRINT,
                            TEXT_FORM_OF_I32,
                            TEXT_FORM_OF_I64,
                            TEXT_FORM_OF_F32,
                            TEXT_FORM_OF_BOOL,
                            TEXT_FORMS_QUOTED,
                            TEXT_FORMS_LIST,
                            TEXT_FORMS_MAP,
                            INTEGER_ADD,
                            INTEGER_SUBTRACT,
                            INTEGER_MULTIPLY,
                            INTEGER_NEGATE,
                            INTEGER_DIVIDE,
                            INTEGER_REMAINDER,
                            LONG_ADD,
                            LONG_SUBTRACT,
                            LONG_MULTIPLY,
                            LONG_NEGATE,
                            LONG_DIVIDE,
                            LONG_REMAINDER,
                            LONG_TO_I32,
                            LONG_FROM_F32,
                            STRINGS_CONCAT,
                            STRING_EQUALS,
                            STRING_COMPARE_TO,
                            STRING_HASH_CODE,
                            STRING_LENGTH,
                            STRING_STARTS_WITH,
                            STRING_ENDS_WITH,
                            STRINGS_SUBSTRING,
                            STRINGS_CONTAINS,
                            STRINGS_TRIM,
                            STRINGS_EQUALS_NULLABLE,
                            STRINGS_INTERPOLATE_2,
                            STRINGS_INTERPOLATE_3,
                            STRINGS_INTERPOLATE_4,
                            STRINGS_INTERPOLATE_ARRAY,
                            MATH_IS_FINITE,
                            FLOATS_IDENTICAL,
                            FLOATS_KEY_BITS,
                            STRINGS_HASH_NULLABLE,
                            I32_CELL_GET,
                            I32_CELL_SET,
                            F32_CELL_GET,
                            F32_CELL_SET,
                            I64_CELL_GET,
                            I64_CELL_SET,
                            BOOL_CELL_GET,
                            BOOL_CELL_SET,
                            STRING_CELL_GET,
                            STRING_CELL_SET,
                            REFERENCE_CELL_GET,
                            REFERENCE_CELL_SET,
                            JAVA_BOUNDARY_TRAP,
                            OVERFLOWS_TRAP,
                            JAVA_BOUNDARY_CHECK_RETURNED,
                            JAVA_BOUNDARY_MESSAGE_OF,
                            EXCEPTION_MAPPING_MATCHES,
                            JAVA_CONVERSIONS_TO_SHORT,
                            JAVA_CONVERSIONS_TO_BYTE,
                            JAVA_CONVERSIONS_TO_CHAR,
                            RANDOM_NEXT_I32,
                            RANDOM_NEXT_I64,
                            RANDOM_NEXT_F32,
                            RANDOM_RANGE_I32,
                            RANDOM_RANGE_I64,
                            RANDOM_RANGE_F32,
                            RETURN_REGISTERS_SET_INT,
                            RETURN_REGISTERS_GET_INT,
                            RETURN_REGISTERS_SET_FLOAT,
                            RETURN_REGISTERS_GET_FLOAT,
                            RETURN_REGISTERS_SET_LONG,
                            RETURN_REGISTERS_GET_LONG,
                            RETURN_REGISTERS_SET_REFERENCE,
                            RETURN_REGISTERS_TAKE_REFERENCE,
                            VECTOR_MATH_NORMALIZED_2,
                            VECTOR_MATH_NORMALIZED_3,
                            VECTOR_MATH_NORMALIZED_4,
                            STRING_INDEX_OF,
                            NUMBERS_PARSE_I32,
                            NUMBERS_PARSE_I64,
                            NUMBERS_PARSE_F32,
                            COLUMN_STORAGE_CREATE,
                            COLUMN_STORAGE_LENGTH,
                            COLUMN_STORAGE_TAG_COLUMN,
                            COLUMN_STORAGE_BOOL_COLUMN,
                            COLUMN_STORAGE_INT_COLUMN,
                            COLUMN_STORAGE_FLOAT_COLUMN,
                            COLUMN_STORAGE_LONG_COLUMN,
                            COLUMN_STORAGE_REFERENCE_COLUMN,
                            COLUMN_STORAGE_CHECK_INDEX,
                            COLUMN_STORAGE_CHECK_INSERT_INDEX,
                            COLUMN_STORAGE_IS_SHARED,
                            COLUMN_STORAGE_DETACH,
                            COLUMN_STORAGE_CHECK_NOT_LENT,
                            COLUMN_STORAGE_RESERVE_SLOT,
                            COLUMN_STORAGE_APPEND_SLOT,
                            COLUMN_STORAGE_INSERT_SLOT,
                            COLUMN_STORAGE_REMOVE_AT,
                            COLUMN_STORAGE_SWAP_REMOVE,
                            COLUMN_STORAGE_REMOVE_LAST,
                            COLUMN_STORAGE_CLEAR,
                            COLUMN_STORAGE_FILL,
                            COLUMN_STORAGE_CHECK_UNPINNED,
                            COLUMN_STORAGE_MARK_FOR_REMOVAL,
                            COLUMN_STORAGE_REMOVE_MARKED,
                            COLUMN_STORAGE_SET_INT_KEY,
                            COLUMN_STORAGE_SET_FLOAT_KEY,
                            COLUMN_STORAGE_SET_LONG_KEY,
                            COLUMN_STORAGE_SET_REFERENCE_KEY,
                            COLUMN_STORAGE_SORT_BY_KEYS,
                            COLUMN_STORAGE_SORT_ELEMENTS,
                            COLUMN_STORAGE_RETAIN,
                            COLUMN_STORAGE_RELEASE,
                            COLUMN_STORAGE_REQUIRE_REPLACEABLE,
                            MAP_STORAGE_CREATE,
                            MAP_STORAGE_LENGTH,
                            MAP_STORAGE_ENTRY_COUNT,
                            MAP_STORAGE_TAG_COLUMN,
                            MAP_STORAGE_BOOL_COLUMN,
                            MAP_STORAGE_INT_COLUMN,
                            MAP_STORAGE_FLOAT_COLUMN,
                            MAP_STORAGE_LONG_COLUMN,
                            MAP_STORAGE_REFERENCE_COLUMN,
                            MAP_STORAGE_REMOVED_COLUMN,
                            MAP_STORAGE_HASH_COLUMN,
                            MAP_STORAGE_INDEX_COLUMN,
                            MAP_STORAGE_FIRST_SLOT,
                            MAP_STORAGE_NEXT_SLOT,
                            MAP_STORAGE_CHECK_FOUND,
                            MAP_STORAGE_RESERVE_ENTRY,
                            MAP_STORAGE_APPEND_ENTRY,
                            MAP_STORAGE_REMOVE_ENTRY,
                            MAP_STORAGE_CLEAR,
                            MAP_STORAGE_IS_SHARED,
                            MAP_STORAGE_DETACH,
                            MAP_STORAGE_RETAIN,
                            MAP_STORAGE_RELEASE,
                            MAP_STORAGE_REQUIRE_REPLACEABLE,
                            PIN_STACK_DEPTH,
                            PIN_STACK_PIN,
                            PIN_STACK_PROTECT,
                            PIN_STACK_PIN_MAP,
                            PIN_STACK_PROTECT_MAP,
                            PIN_STACK_UNWIND_TO,
                            BORROW_CHECKS_READ,
                            BORROW_CHECKS_CHECK,
                            BORROW_CHECKS_HELD,
                            BORROW_CHECKS_CHANGED,
                            BORROW_CHECKS_READ_MAP,
                            BORROW_CHECKS_CHECK_MAP,
                            BORROW_CHECKS_HELD_MAP,
                            BORROW_CHECKS_CHANGED_MAP,
                            FUNCTION_SLOT_NEW_VALUE,
                            FUNCTION_VALUE_TARGET,
                            FUNCTION_VALUE_INT_CAPTURE,
                            FUNCTION_VALUE_FLOAT_CAPTURE,
                            FUNCTION_VALUE_LONG_CAPTURE,
                            FUNCTION_VALUE_REFERENCE_CAPTURE,
                            FUNCTION_VALUE_INIT_INT,
                            FUNCTION_VALUE_INIT_FLOAT,
                            FUNCTION_VALUE_INIT_LONG,
                            FUNCTION_VALUE_INIT_REFERENCE,
                            FUNCTION_VALUE_RETAIN,
                            FUNCTION_VALUE_RELEASE,
                            PIN_STACK_PROTECT_FUNCTION,
                            PIN_STACK_PUSH_SCOPED,
                            BORROW_CHECKS_READ_FUNCTION,
                            BORROW_CHECKS_CHECK_FUNCTION,
                            BORROW_CHECKS_HELD_FUNCTION,
                            BORROW_CHECKS_RECORD_CAPTURES,
                            BORROW_CHECKS_CHECK_CAPTURE,
                            JAVA_ADAPTER_TO_JAVA,
                            EVENT_SUBSCRIBER_SUBSCRIBE,
                            SUBSCRIPTION_CANCEL,
                            COROUTINE_STARTER_CREATE,
                            COROUTINE_STARTER_START,
                            COROUTINE_FRAME_STATE,
                            COROUTINE_FRAME_INT_SLOT,
                            COROUTINE_FRAME_FLOAT_SLOT,
                            COROUTINE_FRAME_LONG_SLOT,
                            COROUTINE_FRAME_REFERENCE_SLOT,
                            COROUTINE_FRAME_STORE_INT,
                            COROUTINE_FRAME_STORE_FLOAT,
                            COROUTINE_FRAME_STORE_LONG,
                            COROUTINE_FRAME_STORE_REFERENCE,
                            COROUTINE_FRAME_SUSPEND_NEXT,
                            COROUTINE_FRAME_SUSPEND_FOR,
                            COROUTINE_FRAME_SUSPEND_TICKS,
                            COROUTINE_FRAME_JOIN,
                            COROUTINE_FRAME_FINISH_INT,
                            COROUTINE_FRAME_FINISH_FLOAT,
                            COROUTINE_FRAME_FINISH_LONG,
                            COROUTINE_FRAME_FINISH_REFERENCE,
                            COROUTINE_FRAME_TAKE_RESULT_INT,
                            COROUTINE_FRAME_TAKE_RESULT_FLOAT,
                            COROUTINE_FRAME_TAKE_RESULT_LONG,
                            COROUTINE_FRAME_TAKE_RESULT_REFERENCE,
                            COROUTINE_FRAME_END_JOIN,
                            COROUTINE_HANDLE_DONE,
                            COROUTINE_HANDLE_CANCEL,
                            BORROW_CHECKS_CHECK_SUSPENSION),
                    MATH_FUNCTIONS.stream())
            .toList();

    /// Each member that has a counterpart for maps, followed by that counterpart ([#forStorage]).
    private static final List<RuntimeMember> MAP_COUNTERPARTS = List.of(
            COLUMN_STORAGE_CREATE,
            MAP_STORAGE_CREATE,
            COLUMN_STORAGE_LENGTH,
            MAP_STORAGE_LENGTH,
            COLUMN_STORAGE_TAG_COLUMN,
            MAP_STORAGE_TAG_COLUMN,
            COLUMN_STORAGE_BOOL_COLUMN,
            MAP_STORAGE_BOOL_COLUMN,
            COLUMN_STORAGE_INT_COLUMN,
            MAP_STORAGE_INT_COLUMN,
            COLUMN_STORAGE_FLOAT_COLUMN,
            MAP_STORAGE_FLOAT_COLUMN,
            COLUMN_STORAGE_LONG_COLUMN,
            MAP_STORAGE_LONG_COLUMN,
            COLUMN_STORAGE_REFERENCE_COLUMN,
            MAP_STORAGE_REFERENCE_COLUMN,
            COLUMN_STORAGE_IS_SHARED,
            MAP_STORAGE_IS_SHARED,
            COLUMN_STORAGE_DETACH,
            MAP_STORAGE_DETACH,
            COLUMN_STORAGE_CLEAR,
            MAP_STORAGE_CLEAR,
            COLUMN_STORAGE_RETAIN,
            MAP_STORAGE_RETAIN,
            COLUMN_STORAGE_RELEASE,
            MAP_STORAGE_RELEASE,
            COLUMN_STORAGE_REQUIRE_REPLACEABLE,
            MAP_STORAGE_REQUIRE_REPLACEABLE,
            PIN_STACK_PIN,
            PIN_STACK_PIN_MAP,
            PIN_STACK_PROTECT,
            PIN_STACK_PROTECT_MAP,
            BORROW_CHECKS_READ,
            BORROW_CHECKS_READ_MAP,
            BORROW_CHECKS_CHECK,
            BORROW_CHECKS_CHECK_MAP,
            BORROW_CHECKS_HELD,
            BORROW_CHECKS_HELD_MAP,
            BORROW_CHECKS_CHANGED,
            BORROW_CHECKS_CHANGED_MAP);

    /// Each member that has a counterpart for function values, followed by that counterpart ([#forStorage]):
    /// the counting, the protection and the borrow checks, all a function value needs, since it is never
    /// changed, pinned or replaced (milestone 6 design F2).
    private static final List<RuntimeMember> FUNCTION_COUNTERPARTS = List.of(
            COLUMN_STORAGE_RETAIN,
            FUNCTION_VALUE_RETAIN,
            COLUMN_STORAGE_RELEASE,
            FUNCTION_VALUE_RELEASE,
            PIN_STACK_PROTECT,
            PIN_STACK_PROTECT_FUNCTION,
            BORROW_CHECKS_READ,
            BORROW_CHECKS_READ_FUNCTION,
            BORROW_CHECKS_CHECK,
            BORROW_CHECKS_CHECK_FUNCTION,
            BORROW_CHECKS_HELD,
            BORROW_CHECKS_HELD_FUNCTION);

    /// Classes generated code may use as types: in class entries and in any descriptor.
    private static final List<Class<?>> OPERAND_CLASSES = List.of(
            Object.class,
            String.class,
            Exception.class,
            VmServices.class,
            Linkage.class,
            TextForms.class,
            IntegerArithmetic.class,
            LongArithmetic.class,
            Strings.class,
            DeterministicMath.class,
            DeterministicRandom.class,
            Floats.class,
            I32Cell.class,
            F32Cell.class,
            I64Cell.class,
            BoolCell.class,
            StringCell.class,
            ReferenceCell.class,
            JavaBoundary.class,
            Overflows.class,
            StackOverflowError.class,
            JavaConversions.class,
            ExceptionMapping.class,
            ReturnRegisters.class,
            VectorMath.class,
            Numbers.class,
            ColumnShape.class,
            ColumnStorage.class,
            MapStorage.class,
            PinStack.class,
            BorrowChecks.class,
            FunctionValue.class,
            FunctionSlot.class,
            JavaAdapter.class,
            EventRegistry.class,
            EventSubscriber.class,
            Subscription.class,
            CoroutineFrame.class,
            CoroutineHandle.class,
            CoroutineStarter.class,
            MethodHandle.class);

    /// Classes that may appear only in the descriptor of a listed bootstrap method, never in generated code itself.
    private static final List<Class<?>> BOOTSTRAP_ONLY_CLASSES =
            List.of(MethodHandles.Lookup.class, Class.class, MethodType.class, CallSite.class);

    /// Classes the verifier loads through a script class loader, though generated code never names them: it checks
    /// that the catch type of a handler and the operand of `athrow` are throwables, which loads [Throwable].
    private static final List<Class<?>> VERIFIER_ONLY_CLASSES = List.of(Throwable.class);

    private static final Set<ClassDesc> OPERAND_TYPES =
            OPERAND_CLASSES.stream().map(CompilerRuntime::describe).collect(Collectors.toUnmodifiableSet());

    private static final Map<String, Class<?>> LOADABLE_CLASSES_BY_NAME = Stream.of(
                    OPERAND_CLASSES.stream(),
                    Stream.<Class<?>>of(Meter.class),
                    BOOTSTRAP_ONLY_CLASSES.stream(),
                    VERIFIER_ONLY_CLASSES.stream())
            .flatMap(Function.identity())
            .collect(Collectors.toUnmodifiableMap(Class::getName, Function.identity()));

    private CompilerRuntime() {}

    /// Returns the `DeterministicMath` method `name`, of this result and these parameter types.
    private static RuntimeMember math(String name, ClassDesc result, ClassDesc... parameters) {
        return new RuntimeMember(
                DETERMINISTIC_MATH, name, MethodTypeDesc.of(result, parameters), MemberKind.STATIC_METHOD);
    }

    /// Returns the `IntegerArithmetic` method `name`, of this result and these parameter types.
    private static RuntimeMember integerArithmetic(String name, ClassDesc result, ClassDesc... parameters) {
        return new RuntimeMember(
                INTEGER_ARITHMETIC, name, MethodTypeDesc.of(result, parameters), MemberKind.STATIC_METHOD);
    }

    /// Returns the `LongArithmetic` method `name`, of this result and these parameter types.
    private static RuntimeMember longArithmetic(String name, ClassDesc result, ClassDesc... parameters) {
        return new RuntimeMember(
                LONG_ARITHMETIC, name, MethodTypeDesc.of(result, parameters), MemberKind.STATIC_METHOD);
    }

    /// Returns the `VectorMath` method `name`, of these parameter types, which returns a `float`.
    private static RuntimeMember vectorMath(String name, ClassDesc... parameters) {
        return new RuntimeMember(VECTOR_MATH, name, MethodTypeDesc.of(CD_float, parameters), MemberKind.STATIC_METHOD);
    }

    /// Returns the `ColumnStorage` instance method `name`, of this result and these parameter types.
    private static RuntimeMember storageMethod(String name, ClassDesc result, ClassDesc... parameters) {
        return new RuntimeMember(
                COLUMN_STORAGE, name, MethodTypeDesc.of(result, parameters), MemberKind.INSTANCE_METHOD);
    }

    /// Returns the `MapStorage` instance method `name`, of this result and these parameter types.
    private static RuntimeMember mapMethod(String name, ClassDesc result, ClassDesc... parameters) {
        return new RuntimeMember(MAP_STORAGE, name, MethodTypeDesc.of(result, parameters), MemberKind.INSTANCE_METHOD);
    }

    /// Returns the `FunctionValue` instance method `name`, of this result and these parameter types.
    private static RuntimeMember functionValueMethod(String name, ClassDesc result, ClassDesc... parameters) {
        return new RuntimeMember(
                FUNCTION_VALUE, name, MethodTypeDesc.of(result, parameters), MemberKind.INSTANCE_METHOD);
    }

    /// Returns the `JavaConversions` method `name`, of this result and parameter type.
    private static RuntimeMember javaConversion(String name, ClassDesc result, ClassDesc parameter) {
        return new RuntimeMember(
                JAVA_CONVERSIONS, name, MethodTypeDesc.of(result, parameter), MemberKind.STATIC_METHOD);
    }

    /// Returns the metered entry point of `member`, an operation whose work grows with its strings (milestone 8
    /// design 4.3): a static method named after it with the suffix `Metered`, of `Strings` for a method of [String]
    /// and of `member`'s class otherwise, that takes `member`'s receiver if it has one, its parameters, then
    /// the meter.
    private static RuntimeMember chargedEntry(RuntimeMember member) {
        var instance = member.kind() == MemberKind.INSTANCE_METHOD;
        var type = instance ? member.type().insertParameterTypes(0, member.owner()) : member.type();
        return new RuntimeMember(
                instance ? STRINGS : member.owner(),
                member.name() + "Metered",
                type.insertParameterTypes(type.parameterCount(), METER),
                MemberKind.STATIC_METHOD);
    }

    /// Returns the `get` method of the cell class `cell`, whose value has the JVM type `valueType`.
    private static RuntimeMember cellGet(ClassDesc cell, ClassDesc valueType) {
        return new RuntimeMember(cell, "get", MethodTypeDesc.of(valueType), MemberKind.INSTANCE_METHOD);
    }

    /// Returns the `set` method of the cell class `cell`, whose value has the JVM type `valueType`.
    private static RuntimeMember cellSet(ClassDesc cell, ClassDesc valueType) {
        return new RuntimeMember(cell, "set", MethodTypeDesc.of(CD_void, valueType), MemberKind.INSTANCE_METHOD);
    }

    /// Returns the member that does for a counted object of class `countedClass` what `member`, a member taking
    /// or returning a `ColumnStorage`, does for arrays and lists: `member` itself for `ColumnStorage`, its
    /// counterpart for `MapStorage` (the storage's creation, length, column accessors, detach, `clear`,
    /// counting, replacement check, pin, protection and borrow checks) or for `FunctionValue` (counting,
    /// protection and borrow checks).
    ///
    /// @throws IllegalArgumentException if `countedClass` is no counted class, or `member` has no counterpart
    public static RuntimeMember forStorage(RuntimeMember member, ClassDesc countedClass) {
        if (countedClass.equals(COLUMN_STORAGE)) {
            return member;
        }
        List<RuntimeMember> counterparts;
        if (countedClass.equals(MAP_STORAGE)) {
            counterparts = MAP_COUNTERPARTS;
        } else if (countedClass.equals(FUNCTION_VALUE)) {
            counterparts = FUNCTION_COUNTERPARTS;
        } else {
            throw new IllegalArgumentException("not a counted class: " + countedClass.displayName());
        }
        for (var index = 0; index < counterparts.size(); index += 2) {
            if (counterparts.get(index).equals(member)) {
                return counterparts.get(index + 1);
            }
        }
        throw new IllegalArgumentException("no counterpart of " + member.name() + " for " + countedClass.displayName());
    }

    /// Returns whether a call of `owner`.`name` with the descriptor `type` is a call through a function value
    /// (milestone 6 design 2.3, 12): `MethodHandle.invokeExact` whose first parameter is a `FunctionValue`. The
    /// handle comes from [FunctionValue#target()], the only way generated code obtains one, and a slot's target
    /// always takes its function value first, so no other handle can be invoked.
    public static boolean isFunctionValueCall(ClassDesc owner, String name, MethodTypeDesc type) {
        return owner.equals(CD_MethodHandle)
                && name.equals(INVOKE_EXACT)
                && type.parameterCount() > 0
                && type.parameterType(0).equals(FUNCTION_VALUE);
    }

    /// Returns whether `callName`, the name of an `invokedynamic` of generated code, is that of a call of a
    /// function of another module through its script call site.
    public static boolean isScriptCall(String callName) {
        return callName.startsWith(SCRIPT_CALL_PREFIX);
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

    /// Returns the metered twin of `member` (milestone 8 design MT6), which a metered compile calls in its place,
    /// or `member` itself if it has none.
    public static RuntimeMember meteredTwin(RuntimeMember member) {
        var index = METERED_TWINS.indexOf(member);
        return index >= 0 && index % 2 == 0 ? METERED_TWINS.get(index + 1) : member;
    }

    /// Returns the members only a metered compile may call (milestone 8 plan refinement 5): the meter's, the
    /// metered stores and the metered twins.
    public static List<RuntimeMember> meterMembers() {
        return METERED_MEMBERS;
    }

    /// Returns the members only the event bridge unit may call (milestone 6 design 9.5, 12).
    public static List<RuntimeMember> eventBridgeMembers() {
        return EVENT_BRIDGE_MEMBERS;
    }

    /// Returns the member only the event bridge unit may call with this owner, name and descriptor, if there is
    /// one.
    public static Optional<RuntimeMember> findEventBridgeMember(ClassDesc owner, String name, MethodTypeDesc type) {
        return EVENT_BRIDGE_MEMBERS.stream()
                .filter(member -> member.owner().equals(owner) && member.name().equals(name))
                .filter(member -> member.type().descriptorString().equals(type.descriptorString()))
                .findFirst();
    }

    /// Returns the classes a script class loader may resolve, by binary name: the operand, bootstrap-only and
    /// verifier-only classes.
    public static Map<String, Class<?>> loadableClasses() {
        return LOADABLE_CLASSES_BY_NAME;
    }

    /// Returns the classes generated code may use as types, in class entries and in any descriptor: [Object],
    /// [String], [Exception] (the catch type of the handlers of Java calls), [MethodHandle] (the target of a
    /// function value, which only [#isFunctionValueCall] may invoke) and the runtime support classes.
    public static List<Class<?>> operandClasses() {
        return OPERAND_CLASSES;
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
