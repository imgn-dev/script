package be.imgn.script.internal.java;

import be.imgn.script.internal.runtime.support.Linkage;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/// The types a host opens to scripts through a [MethodHandles.Lookup] (`Engine.Builder.lookup`, design 5.15): a
/// record, enum, class or interface that is not public, or whose package is not exported to script class loaders,
/// which generated code cannot name.
///
/// Such a type **needs a lookup** ([#needsLookup(Class)]). Generated code holds its values as [Object], its
/// **carrier** ([#carrierOf(Class)]), in descriptors, locals and stack map frames, and reaches it only through
/// `invokedynamic` instructions whose bootstrap is `Linkage.hostMember` ([#callSite]): a member of the type, or of
/// another class whose descriptor names it, a record's canonical constructor or accessor, an enum constant or a type
/// test. The bootstrap gives a [ConstantCallSite] whose target is the member's handle, found through the lookup
/// that opened the type and adapted to the carriers, so the JIT inlines it as it would a direct call. Every other
/// type keeps the direct instructions.
///
/// A type is opened by the first lookup of an engine builder that can access it ([#find]), which this class then
/// keeps for the type, for every engine: any lookup that passed the check reaches the same members. A lookup gives
/// scripts nothing beyond what the engine declares: the compiler emits a host member only for a member scripts can
/// see, the bootstrap resolves the owner through the calling class's loader, which sees only the engine's classes,
/// and it refuses a member that is not public, but for a record's canonical constructor.
public final class HostLookups {

    /// The kind of a type test, `instanceof`, beside the reference kinds of [MethodHandleInfo] that name the other
    /// host members.
    public static final int TYPE_TEST = 0;

    /// The package of the runtime library, which every script class loader's module is given access to.
    private static final String RUNTIME_SUPPORT_PACKAGE = Linkage.class.getPackageName();

    private static final MethodHandle IS_INSTANCE;

    static {
        try {
            IS_INSTANCE = MethodHandles.lookup()
                    .findVirtual(Class.class, "isInstance", MethodType.methodType(boolean.class, Object.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private static final ClassValue<Boolean> NEEDS_LOOKUP = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            var elementType = ValueTypes.elementTypeOf(type);
            return !ValueTypes.isAccessible(elementType)
                    && !elementType.getPackageName().equals(RUNTIME_SUPPORT_PACKAGE);
        }
    };

    private static final ClassValue<Opened> OPENED = new ClassValue<>() {
        @Override
        protected Opened computeValue(Class<?> type) {
            return new Opened();
        }
    };

    private HostLookups() {}

    /// Returns whether generated code cannot name `type`, an array's element type: it is not public, or its
    /// package is not exported to script class loaders (nor the runtime library's, which they may use).
    public static boolean needsLookup(Class<?> type) {
        return !type.isPrimitive() && NEEDS_LOOKUP.get(type);
    }

    /// Returns the class through which generated code holds a value of `type`: [Object] if it needs a lookup, else
    /// `type`.
    public static Class<?> carrierOf(Class<?> type) {
        return needsLookup(type) ? Object.class : type;
    }

    /// Returns `type` with each of its classes replaced by its carrier ([#carrierOf(Class)]).
    public static MethodType carrierType(MethodType type) {
        var carried = type.changeReturnType(carrierOf(type.returnType()));
        for (var index = 0; index < type.parameterCount(); index++) {
            carried = carried.changeParameterType(index, carrierOf(type.parameterType(index)));
        }
        return carried;
    }

    /// Returns whether a reference to `member` goes through its handle: its declaring class needs a lookup, or one
    /// of its parameters, its result or its type is a declared class or a struct record that needs one. A member
    /// of a public class whose result is merely an undeclared class keeps its direct reference.
    public static boolean isHostMember(JavaMember member) {
        if (needsLookup(member.declaringClass().javaClass())) {
            return true;
        }
        var types = switch (member) {
            case JavaMethod method -> {
                var all = new ArrayList<>(method.parameters());
                all.add(method.result());
                yield all;
            }
            case JavaField field -> List.of(field.type());
        };
        return types.stream()
                .anyMatch(type -> (type instanceof JavaValueType.Declared || type instanceof JavaValueType.StructRecord)
                        && needsLookup(type.javaClass()));
    }

    /// Returns whether the canonical constructor and the accessors of the struct record `record` go through their
    /// handles: it needs a lookup, or one of its components' types does.
    public static boolean isHostRecord(Class<?> record) {
        return needsLookup(record)
                || Arrays.stream(record.getRecordComponents()).anyMatch(component -> needsLookup(component.getType()));
    }

    /// Returns the reference kind through which generated code invokes `method`.
    public static int kindOf(JavaMethod method) {
        return switch (method.kind()) {
            case CONSTRUCTOR -> MethodHandleInfo.REF_newInvokeSpecial;
            case STATIC_METHOD -> MethodHandleInfo.REF_invokeStatic;
            case INSTANCE_METHOD ->
                method.ownerIsInterface() ? MethodHandleInfo.REF_invokeInterface : MethodHandleInfo.REF_invokeVirtual;
        };
    }

    /// Returns the reference kind through which generated code reads `field`, or writes it if `write`.
    public static int kindOf(JavaField field, boolean write) {
        if (field.isStatic()) {
            return write ? MethodHandleInfo.REF_putStatic : MethodHandleInfo.REF_getStatic;
        }
        return write ? MethodHandleInfo.REF_putField : MethodHandleInfo.REF_getField;
    }

    /// Returns the type of the handle of the host member of kind `kind` and owner `owner` whose own type is
    /// `memberType`, its field's type as a result for a field, before [#carrierType(MethodType)]: a receiver
    /// first for an instance member, the object for a constructor, the field's value for a read and the stored
    /// value last for a write.
    public static MethodType handleType(int kind, Class<?> owner, MethodType memberType) {
        return switch (kind) {
            case TYPE_TEST -> MethodType.methodType(boolean.class, Object.class);
            case MethodHandleInfo.REF_newInvokeSpecial -> memberType.changeReturnType(owner);
            case MethodHandleInfo.REF_invokeStatic, MethodHandleInfo.REF_getStatic -> memberType;
            case MethodHandleInfo.REF_putStatic -> MethodType.methodType(void.class, memberType.returnType());
            case MethodHandleInfo.REF_putField -> MethodType.methodType(void.class, owner, memberType.returnType());
            default -> memberType.insertParameterTypes(0, owner);
        };
    }

    /// Returns the first of `lookups` that can access `type`, and for a record its canonical constructor, after
    /// keeping it as the lookup of `type`; `null` if none can.
    public static MethodHandles.@Nullable Lookup find(List<MethodHandles.Lookup> lookups, Class<?> type) {
        for (var lookup : lookups) {
            if (canAccess(lookup, type)) {
                OPENED.get(type).lookup.compareAndSet(null, lookup);
                return lookup;
            }
        }
        return null;
    }

    /// Returns the end of the message that refuses a type no lookup of `lookups` opens ([#find]): that there is no
    /// lookup, naming the builder method that gives one, or that none of them can access the type.
    public static String noLookupReason(List<MethodHandles.Lookup> lookups) {
        return lookups.isEmpty()
                ? ", and the engine builder has no lookup that could open it to scripts (Engine.Builder.lookup)"
                : ", and no lookup given to the engine builder can access it";
    }

    /// Returns the lookup that opened `type` ([#find]), or `null` if none did.
    public static MethodHandles.@Nullable Lookup lookupOf(Class<?> type) {
        return OPENED.get(type).lookup.get();
    }

    private static boolean canAccess(MethodHandles.Lookup lookup, Class<?> type) {
        try {
            var _ = lookup.accessClass(type);
            if (type.isRecord()) {
                var _ = lookup.findConstructor(type, canonicalConstructorType(type));
            }
            return true;
        } catch (IllegalAccessException | NoSuchMethodException exception) {
            return false;
        }
    }

    /// Returns the type of `method` as [#handleType] takes it: its parameters and result, `void` for a constructor.
    public static MethodType memberTypeOf(JavaMethod method) {
        var result = method.kind() == JavaMethod.Kind.CONSTRUCTOR
                ? void.class
                : method.result().javaClass();
        return MethodType.methodType(
                result,
                method.parameters().stream().map(JavaValueType::javaClass).toList());
    }

    /// Returns the type of the canonical constructor of `record`, its components' types.
    public static MethodType canonicalConstructorType(Class<?> record) {
        return MethodType.methodType(
                void.class,
                Arrays.stream(record.getRecordComponents())
                        .map(RecordComponent::getType)
                        .toList());
    }

    /// Returns the handle of the visible member `member`, for a field its read, or its write if `write`, adapted
    /// to the carriers: found now, so that an engine that cannot reach one through its lookups fails to build.
    ///
    /// @throws IllegalStateException if no lookup reaches it
    public static MethodHandle handleOf(JavaMember member, boolean write) {
        var owner = member.declaringClass().javaClass();
        return switch (member) {
            case JavaMethod method -> handleOf(kindOf(method), owner, method.name(), memberTypeOf(method));
            case JavaField field ->
                handleOf(
                        kindOf(field, write),
                        owner,
                        field.name(),
                        MethodType.methodType(field.type().javaClass()));
        };
    }

    /// Returns the handle of the host member of kind `kind`, owner `owner`, name `name` and own type `memberType`
    /// ([#handleType]), adapted to the carriers; the handle of a type test of `owner` for [#TYPE_TEST]. Found once
    /// per member, through the lookup of `owner`, else that of a type its signature names, else the public lookup.
    ///
    /// @throws IllegalStateException if none of them reaches it, or it is neither public nor a record's canonical
    ///     constructor
    public static MethodHandle handleOf(int kind, Class<?> owner, String name, MethodType memberType) {
        var key = kind + " " + name + memberType.toMethodDescriptorString();
        return OPENED.get(owner).handles.computeIfAbsent(key, _ -> findHandle(kind, owner, name, memberType));
    }

    private static MethodHandle findHandle(int kind, Class<?> owner, String name, MethodType memberType) {
        if (kind == TYPE_TEST) {
            return IS_INSTANCE.bindTo(owner);
        }
        var candidates = new LinkedHashSet<MethodHandles.Lookup>();
        var types = new ArrayList<Class<?>>(memberType.parameterList());
        types.addFirst(owner);
        types.add(memberType.returnType());
        for (var type : types) {
            var lookup = type.isPrimitive() ? null : lookupOf(type);
            if (lookup != null) {
                candidates.add(lookup);
            }
        }
        candidates.add(MethodHandles.publicLookup());
        ReflectiveOperationException failure = null;
        for (var lookup : candidates) {
            try {
                var handle = resolve(lookup, kind, owner, name, memberType);
                var modifiers = lookup.revealDirect(handle).getModifiers();
                var isCanonicalConstructor = kind == MethodHandleInfo.REF_newInvokeSpecial
                        && owner.isRecord()
                        && memberType.equals(canonicalConstructorType(owner));
                if (!Modifier.isPublic(modifiers) && !isCanonicalConstructor) {
                    throw new IllegalStateException(
                            "scripts cannot use " + describe(owner, name, memberType) + ": it is not public");
                }
                return handle.asType(carrierType(handle.type()));
            } catch (ReflectiveOperationException exception) {
                failure = exception;
            }
        }
        throw new IllegalStateException(
                "no lookup given to the engine builder reaches " + describe(owner, name, memberType), failure);
    }

    private static MethodHandle resolve(
            MethodHandles.Lookup lookup, int kind, Class<?> owner, String name, MethodType memberType)
            throws ReflectiveOperationException {
        var fieldType = memberType.returnType();
        return switch (kind) {
            case MethodHandleInfo.REF_getField -> lookup.findGetter(owner, name, fieldType);
            case MethodHandleInfo.REF_getStatic -> lookup.findStaticGetter(owner, name, fieldType);
            case MethodHandleInfo.REF_putField -> lookup.findSetter(owner, name, fieldType);
            case MethodHandleInfo.REF_putStatic -> lookup.findStaticSetter(owner, name, fieldType);
            case MethodHandleInfo.REF_invokeStatic -> lookup.findStatic(owner, name, memberType);
            case MethodHandleInfo.REF_newInvokeSpecial -> lookup.findConstructor(owner, memberType);
            case MethodHandleInfo.REF_invokeVirtual, MethodHandleInfo.REF_invokeInterface ->
                lookup.findVirtual(owner, name, memberType);
            default -> throw new IllegalArgumentException("not the kind of a host member: " + kind);
        };
    }

    private static String describe(Class<?> owner, String name, MethodType memberType) {
        return owner.getName() + "." + name + memberType.toMethodDescriptorString();
    }

    /// Returns the call site of the `invokedynamic` of a host member in the class of `lookup`, whose type is `type`
    /// ([#handleOf(int, Class, String, MethodType)]): the owner is found by its binary name through that class's
    /// loader, which resolves only the classes of the class's engine, and the member's own type from the
    /// descriptor `descriptor`, a field's type for a field, through the owner's loader.
    ///
    /// @throws ClassNotFoundException if the class's loader cannot see the owner
    /// @throws IllegalStateException if the member cannot be reached, or its handle's type is not `type`
    public static CallSite callSite(
            MethodHandles.Lookup lookup, MethodType type, int kind, String owner, String name, String descriptor)
            throws ClassNotFoundException {
        var ownerClass = Class.forName(owner, false, lookup.lookupClass().getClassLoader());
        var memberType = descriptor.startsWith("(")
                ? MethodType.fromMethodDescriptorString(descriptor, ownerClass.getClassLoader())
                : MethodType.fromMethodDescriptorString("()" + descriptor, ownerClass.getClassLoader());
        var handle = handleOf(kind, ownerClass, name, memberType);
        if (!handle.type().equals(type)) {
            throw new IllegalStateException("the host member " + describe(ownerClass, name, memberType)
                    + " has the type " + handle.type() + ", not " + type);
        }
        return new ConstantCallSite(handle);
    }

    /// What this class keeps for a type: the lookup that opened it, if any, and the handles of its host members.
    private static final class Opened {

        private final AtomicReference<MethodHandles.@Nullable Lookup> lookup = new AtomicReference<>();
        private final Map<String, MethodHandle> handles = new ConcurrentHashMap<>();
    }
}
