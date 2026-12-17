package be.imgn.script.internal.save;

/// The constants of the save format, version 3 (milestone 7 design 4, milestone 10 design 6.1): its magic, its
/// version, the kinds of its sections, of its types, of its function identities, of its objects and of its Java
/// table entries, the flags of its references, and the statuses, waits, roles and forms of its coroutines.
public final class SaveFormat {

    /// The version of the format this writer writes (FMT9): version 2, a clock in ticks, the type `i64` and the
    /// empty `GENERATOR` section of an engine without the built-in generator.
    public static final int VERSION = 3;

    /// The version of milestone 10, which added coroutines: the reader reads it too.
    public static final int VERSION_2 = 2;

    /// The first version, which saves no coroutines: the reader reads it too (milestone 10 design 6.1).
    public static final int VERSION_1 = 1;

    /// The section of types, functions, events, codecs and enum classes the data refers to.
    public static final int SECTION_SCHEMA = 1;

    /// The section of the installed modules and their variables.
    public static final int SECTION_MODULES = 2;

    /// The section of the writable host variables.
    public static final int SECTION_HOST = 3;

    /// The section of the Java object table.
    public static final int SECTION_JAVA = 4;

    /// The section of the counted objects and subscriptions, in post-order.
    public static final int SECTION_OBJECTS = 5;

    /// The section of the values of the roots and of the registry lists.
    public static final int SECTION_ROOTS = 6;

    /// The section of the random generator's state, empty from version 3 for an engine without the generator.
    public static final int SECTION_GENERATOR = 7;

    /// The section of the host arrays the engine opted into saves.
    public static final int SECTION_HOST_ARRAYS = 8;

    /// The section of the clock, the tick and the coroutines; a count of 0 in version 1.
    public static final int SECTION_COROUTINES = 9;

    /// The type `i32`.
    public static final int TYPE_I32 = 0;

    /// The type `f32`.
    public static final int TYPE_F32 = 1;

    /// The type `bool`.
    public static final int TYPE_BOOL = 2;

    /// The type `string`.
    public static final int TYPE_STRING = 3;

    /// The type `string?`.
    public static final int TYPE_NULLABLE_STRING = 4;

    /// A declared Java class: its script name, then a nullable byte.
    public static final int TYPE_DECLARED_CLASS = 5;

    /// An opaque Java class: its binary name, then a nullable byte.
    public static final int TYPE_OPAQUE_CLASS = 6;

    /// A struct: its qualified name and its fields.
    public static final int TYPE_STRUCT = 7;

    /// A sum type: its qualified name and its variants.
    public static final int TYPE_SUM = 8;

    /// `Option` of a type.
    public static final int TYPE_OPTION = 9;

    /// `Result` of two types.
    public static final int TYPE_RESULT = 10;

    /// `Array` of a type.
    public static final int TYPE_ARRAY = 11;

    /// `List` of a type.
    public static final int TYPE_LIST = 12;

    /// `Map` of a key type and a value type.
    public static final int TYPE_MAP = 13;

    /// A function type: its parameter types and its result type, if it has one.
    public static final int TYPE_FUNCTION = 14;

    /// `Subscription`.
    public static final int TYPE_SUBSCRIPTION = 15;

    /// The unit type `()`, the payload of `Option<()>` and `Result<(), E>`: a value of it is written as one `0`
    /// byte, as a struct without fields is (V12, R2-S1).
    public static final int TYPE_UNIT = 16;

    /// `Coroutine`, a handle: a value of it is the index of an entry of `COROUTINES` (version 2).
    public static final int TYPE_COROUTINE = 17;

    /// The type `i64`: a value of it is 8 bytes, in the byte order of an `i32`'s 4 (version 3).
    public static final int TYPE_I64 = 18;

    /// A variant without fields.
    public static final int VARIANT_UNIT = 0;

    /// A variant with positional fields, `0`, `1`, ...
    public static final int VARIANT_POSITIONAL = 1;

    /// A variant with named fields.
    public static final int VARIANT_NAMED = 2;

    /// A named function, method or operator, or the module initialiser.
    public static final int FUNCTION_NAMED = 0;

    /// A declared event handler.
    public static final int FUNCTION_HANDLER = 1;

    /// A lambda.
    public static final int FUNCTION_LAMBDA = 2;

    /// A function taken through a published global path.
    public static final int FUNCTION_GLOBAL_PATH = 3;

    /// A coroutine function, with its body fingerprint, frame variables and states (version 2).
    public static final int FUNCTION_COROUTINE = 4;

    /// An array or a list.
    public static final int OBJECT_LIST = 0;

    /// A map.
    public static final int OBJECT_MAP = 1;

    /// A function value with its captures.
    public static final int OBJECT_FUNCTION = 2;

    /// A subscription.
    public static final int OBJECT_SUBSCRIPTION = 3;

    /// A Java object written by its codec.
    public static final int JAVA_CODEC = 0;

    /// A constant of a declared enum class without a codec.
    public static final int JAVA_ENUM = 1;

    /// An entry of a reload's identity table (plan refinement 9): only the round trip of a reload writes it, and a
    /// decoder given no identity table rejects it.
    public static final int JAVA_IDENTITY = 2;

    /// The flag of a cancelled subscription.
    public static final int SUBSCRIPTION_CANCELLED = 0;

    /// The flag of an active subscription.
    public static final int SUBSCRIPTION_ACTIVE = 1;

    /// The flag of an active subscription kept by identity in a reload's round trip (plan refinement 9), which a
    /// decoder given no identity table rejects.
    public static final int SUBSCRIPTION_KEPT_BY_IDENTITY = 2;

    /// The object kind reserved for coroutines, rejected in every version: a coroutine is an entry of
    /// `COROUTINES`, never an object (milestone 10 design 6.1).
    public static final int OBJECT_COROUTINE = 4;

    /// A coroutine that finished, or an owned child that finished with a result of `()`.
    public static final int COROUTINE_FINISHED = 0;

    /// A suspended coroutine: its function, starting module, state, suspension tick, wait and live set.
    public static final int COROUTINE_SUSPENDED = 1;

    /// An owned child that finished, its result not yet taken: its function and its result.
    public static final int COROUTINE_RESULT = 2;

    /// A coroutine that was cancelled or trapped.
    public static final int COROUTINE_ENDED = 3;

    /// A wait for the next tick.
    public static final int WAIT_NEXT = 0;

    /// A wait for a deadline of the clock, which follows.
    public static final int WAIT_SECONDS = 1;

    /// A wait for the end of a coroutine: its entry and an owned byte follow.
    public static final int WAIT_JOIN = 2;

    /// A wait for a tick of a clock in ticks, which follows (version 3).
    public static final int WAIT_TICK = 3;

    /// A frame variable that is no loop counter.
    public static final int ROLE_PLAIN = 0;

    /// The index of a suspending loop over an array or a list, followed by its held variable.
    public static final int ROLE_INDEX = 1;

    /// The entry index of a suspending loop over a map, written as its live ordinal, followed by its held variable.
    public static final int ROLE_ENTRY_INDEX = 2;

    /// A state of `wait next` or `wait until`.
    public static final int FORM_NEXT = 0;

    /// A state of `wait seconds`.
    public static final int FORM_SECONDS = 1;

    /// A state of `wait handle`.
    public static final int FORM_HANDLE = 2;

    /// A state of `wait f(args)`, followed by its callee, a coroutine function entry.
    public static final int FORM_CALL = 3;

    /// A state of `wait n ticks` (version 3).
    public static final int FORM_TICKS = 4;

    /// A function value reference to an object.
    public static final int REFERENCE_OBJECT = 0;

    /// A function value reference to the installation constant of a function.
    public static final int REFERENCE_CONSTANT = 1;

    /// A function value reference to an unavailable value of a function.
    public static final int REFERENCE_UNAVAILABLE = 2;

    /// The number of low bits of a function value reference that hold its flag.
    public static final int REFERENCE_FLAG_BITS = 2;

    /// The low bit of a string header: 1 for a new string, 0 for a back-reference or `null`.
    public static final int STRING_NEW = 1;

    /// The second bit of a new string's header: 1 for UTF-16LE units, 0 for Latin-1 bytes.
    public static final int STRING_UTF16 = 2;

    /// The number of low bits of a new string's header before its length.
    public static final int STRING_LENGTH_SHIFT = 2;

    /// The header of a `null` string.
    public static final int STRING_NULL = 0;

    /// The most UTF-16 units a string may have, so that its header fits a varint of 32 bits.
    public static final long MAXIMUM_STRING_UNITS = (1L << (Integer.SIZE - STRING_LENGTH_SHIFT)) - 1;

    /// The magic every save starts with: `0x89`, `SCR`, CR LF, SUB, LF (FMT2).
    private static final byte[] MAGIC = {(byte) 0x89, 'S', 'C', 'R', '\r', '\n', 0x1A, '\n'};

    private SaveFormat() {}

    /// Returns a copy of the magic.
    public static byte[] magic() {
        return MAGIC.clone();
    }
}
