package be.imgn.script.internal.runtime;

import be.imgn.script.internal.host.BoxedScalars;
import be.imgn.script.internal.host.HostForm;
import be.imgn.script.internal.host.HostForms;
import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Turns the host's implementation of a host function into what the VM and the engine store (design 3.3): its script
/// signature, read from the implementation's type, and its implementation adapted to the script semantics of a call,
/// after its call shape is pre-linked.
///
/// A parameter may also be a collection (design 5.19): a Java array is an `Array` of its component's type, and a
/// [List] whose element type an interface's method declares is a `List` of it; the elements are `int`, `long`,
/// `float`, `boolean` (their boxes in a `List`), `String`, a declared class, a record declared or mapped as a
/// struct, or collections of those. The call site passes the collection's storage, which the implementation's
/// adapter copies into a new Java array or unmodifiable list before the implementation runs.
public final class HostFunctions {

    private static final MethodHandle READ_STORAGE;

    /// The script type of each class an element of a collection parameter can be, records and declared classes
    /// aside.
    private static final Map<Class<?>, Type> ELEMENT_TYPES = Map.of(
            int.class, BuiltinType.I32,
            Integer.class, BuiltinType.I32,
            long.class, BuiltinType.I64,
            Long.class, BuiltinType.I64,
            float.class, BuiltinType.F32,
            Float.class, BuiltinType.F32,
            boolean.class, BuiltinType.BOOL,
            Boolean.class, BuiltinType.BOOL,
            String.class, BuiltinType.STRING);

    static {
        try {
            READ_STORAGE = MethodHandles.lookup()
                    .findVirtual(StorageReader.class, "read", MethodType.methodType(Object.class, ColumnStorage.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private HostFunctions() {}

    /// Returns the script signature of the host function `path` implemented by a handle of type `type`, as
    /// [#signatureOf(String, MethodType, List, JavaClasses)] does with the classes of `type` as the parameters'
    /// Java types.
    ///
    /// @throws IllegalArgumentException if a parameter or the return type has no script type
    public static FunctionSignature signatureOf(String path, MethodType type, JavaClasses classes) {
        return signatureOf(path, type, List.copyOf(type.parameterList()), classes);
    }

    /// Returns the script signature of the host function `path` implemented by a handle of type `type`, whose
    /// parameters have the Java types `parameters` (an interface method's generic types, or the classes of
    /// `type`), on an engine whose classes and records are `classes`: each parameter's type and the return type
    /// mapped exactly (design 1.2), a declared class to its non-null class type (milestone 3 design 1.3), a
    /// record declared or mapped as a struct to that struct, never an `Option` of it (milestone 4 design 8.2), and
    /// a parameter's array or list to an `Array` or a `List` (design 5.19). The signature's JVM type is the call
    /// site's: `type`, which names the record classes, with a `ColumnStorage` for each collection.
    ///
    /// @throws IllegalArgumentException if a parameter or the return type has no script type
    public static FunctionSignature signatureOf(
            String path, MethodType type, List<java.lang.reflect.Type> parameters, JavaClasses classes) {
        var structRecords = classes.structRecords();
        requireScriptTypes(
                path,
                type,
                parameters,
                classes,
                javaClass -> structRecords.of(javaClass).isPresent());
        var parameterTypes = new ArrayList<Type>();
        var callSiteType = type;
        for (var index = 0; index < type.parameterCount(); index++) {
            var collection = collectionTypeOf(parameters.get(index), leaf -> leafTypeOf(leaf, classes));
            if (collection == null) {
                parameterTypes.add(typeOf(type.parameterType(index), classes));
            } else {
                parameterTypes.add(collection);
                callSiteType = callSiteType.changeParameterType(index, ColumnStorage.class);
            }
        }
        return new FunctionSignature(parameterTypes, typeOf(type.returnType(), classes), callSiteType);
    }

    /// Checks that each parameter type and the return type of `type`, the type of the host function `path` whose
    /// parameters have the Java types `parameters`, has a script type: a built-in type, a class that `classes`
    /// finds, a record that `isStructRecord` accepts, or for a parameter, an array or a list of those.
    ///
    /// @throws IllegalArgumentException if one has none
    public static void requireScriptTypes(
            String path,
            MethodType type,
            List<java.lang.reflect.Type> parameters,
            ClassLookup classes,
            Predicate<Class<?>> isStructRecord) {
        Predicate<Class<?>> mapped = javaClass -> isStructRecord.test(javaClass)
                || HostTypes.fromClass(javaClass, classes).isPresent();
        Function<Class<?>, @Nullable Type> leaves =
                javaClass -> ELEMENT_TYPES.containsKey(javaClass) || mapped.test(javaClass) ? BuiltinType.UNIT : null;
        for (var index = 0; index < type.parameterCount(); index++) {
            var parameterClass = type.parameterType(index);
            if (List.class.isAssignableFrom(parameterClass) && parameters.get(index) instanceof Class<?>) {
                throw new IllegalArgumentException("host function '" + path + "' cannot take a parameter of the "
                        + "Java type " + parameterClass.getTypeName() + " (parameter " + (index + 1) + "): a list "
                        + "needs its element type, which only the method of a host interface declares");
            }
            if (!mapped.test(parameterClass) && collectionTypeOf(parameters.get(index), leaves) == null) {
                throw new IllegalArgumentException("host function '" + path + "' cannot take a parameter of the Java "
                        + "type " + parameters.get(index).getTypeName() + " (parameter " + (index + 1) + "): "
                        + HostTypes.MAPPED_TYPES + ", and as a parameter, arrays and lists of those");
            }
        }
        var returnClass = type.returnType();
        if (!mapped.test(returnClass)) {
            throw new IllegalArgumentException("host function '" + path + "' cannot return the Java type "
                    + returnClass.getTypeName() + ": " + HostTypes.MAPPED_TYPES);
        }
    }

    /// Returns `implementation`, of the Java parameter types `parameters`, with each collection parameter of
    /// `signature`, its signature on an engine whose classes and records are `classes`, taking the storage the
    /// call site passes and copying it into the Java array or list the implementation takes: of the JVM type of
    /// `signature`. `implementation` itself if it takes no collection.
    public static MethodHandle withCollectionParameters(
            MethodHandle implementation,
            FunctionSignature signature,
            List<java.lang.reflect.Type> parameters,
            JavaClasses classes) {
        if (signature.methodType().equals(implementation.type())) {
            return implementation;
        }
        var forms = new HostForms(classes);
        var adapted = implementation;
        for (var index = 0; index < parameters.size(); index++) {
            var type = signature.parameterTypes().get(index);
            if (type instanceof ListType || type instanceof ArrayType) {
                var form = forms.of(type, parameters.get(index), HostForms.Direction.TO_HOST);
                var reader = READ_STORAGE
                        .bindTo(new StorageReader(form))
                        .asType(MethodType.methodType(implementation.type().parameterType(index), ColumnStorage.class));
                adapted = MethodHandles.filterArguments(adapted, index, reader);
            }
        }
        return adapted;
    }

    /// Returns `implementation` adapted to the script semantics of a call, after pre-linking its call shape so that
    /// the first script call of a function of that shape spins no class at the script's depth (design 10.2).
    public static MethodHandle prepare(MethodHandle implementation) {
        HostCallShapes.ensureLinked(implementation.type());
        return HostCallAdapter.adapt(implementation);
    }

    /// Returns the `Array` or `List` type of `javaType`, a Java array or a parameterised [List] whose elements
    /// `leaves` gives a script type, at any depth; `null` if it is not one.
    private static @Nullable Type collectionTypeOf(
            java.lang.reflect.Type javaType, Function<Class<?>, @Nullable Type> leaves) {
        return switch (javaType) {
            case Class<?> array
            when array.isArray() -> {
                var element = elementTypeOf(array.getComponentType(), leaves);
                yield element == null ? null : new ArrayType(element);
            }
            case GenericArrayType array -> {
                var element = elementTypeOf(array.getGenericComponentType(), leaves);
                yield element == null ? null : new ArrayType(element);
            }
            case ParameterizedType parameterized
            when parameterized.getRawType() == List.class -> {
                var element = elementTypeOf(parameterized.getActualTypeArguments()[0], leaves);
                yield element == null ? null : new ListType(element);
            }
            default -> null;
        };
    }

    private static @Nullable Type elementTypeOf(
            java.lang.reflect.Type javaType, Function<Class<?>, @Nullable Type> leaves) {
        var collection = collectionTypeOf(javaType, leaves);
        if (collection != null) {
            return collection;
        }
        return javaType instanceof Class<?> javaClass ? leaves.apply(javaClass) : null;
    }

    /// Returns the script type of `javaClass` as an element of a collection parameter: a built-in type, a struct
    /// or a declared class; `null` if it has none.
    private static @Nullable Type leafTypeOf(Class<?> javaClass, JavaClasses classes) {
        var builtIn = ELEMENT_TYPES.get(javaClass);
        if (builtIn != null) {
            return builtIn;
        }
        var structRecord = classes.structRecords().of(javaClass);
        if (structRecord.isPresent()) {
            return structRecord.get().struct().type();
        }
        return HostTypes.typeOfClass(javaClass, classes).orElse(null);
    }

    /// Returns the script type of `javaClass`, which has one on the engine of `classes`: the struct of a struct
    /// record, else its type as a host type.
    private static Type typeOf(Class<?> javaClass, JavaClasses classes) {
        var structRecord = classes.structRecords().of(javaClass);
        if (structRecord.isPresent()) {
            return structRecord.get().struct().type();
        }
        return HostTypes.typeOfClass(javaClass, classes).orElseThrow();
    }

    /// The reader of a collection argument's storage into the Java array or list a host function takes: a copy,
    /// which the function may keep.
    ///
    /// @param form the collection's form
    record StorageReader(HostForm form) {

        // Package-private, not private, because only its method handle uses it.
        @Nullable
        Object read(ColumnStorage storage) {
            return form.read(BoxedScalars.of(Collections.singletonList(storage)), new int[] {0}, 0);
        }
    }
}
