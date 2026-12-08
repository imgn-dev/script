package be.imgn.script.internal.runtime;

import static java.lang.constant.ConstantDescs.CD_Class;
import static java.lang.constant.ConstantDescs.CD_MethodHandles_Lookup;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_void;

import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.Linkage;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.VmServices;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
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

    /// The bootstrap of the dynamic constants that load linkage entries; only valid as a bootstrap method.
    public static final RuntimeMember LINKAGE_ENTRY = new RuntimeMember(
            LINKAGE,
            "entry",
            MethodTypeDesc.of(CD_Object, CD_MethodHandles_Lookup, CD_String, CD_Class, CD_int),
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

    private static final List<RuntimeMember> MEMBERS = List.of(
            LINKAGE_ENTRY,
            VM_SERVICES_PRINT,
            TEXT_FORM_OF_I32,
            TEXT_FORM_OF_F32,
            TEXT_FORM_OF_BOOL,
            INTEGER_DIVIDE,
            INTEGER_REMAINDER,
            STRINGS_CONCAT,
            STRING_EQUALS);

    /// Classes generated code may use as types: in class entries and in any descriptor.
    private static final List<Class<?>> OPERAND_CLASSES = List.of(
            Object.class,
            String.class,
            VmServices.class,
            Linkage.class,
            TextForms.class,
            IntegerArithmetic.class,
            Strings.class);

    /// Classes that may appear only in the descriptor of a listed bootstrap method, never in generated code itself.
    private static final List<Class<?>> BOOTSTRAP_ONLY_CLASSES = List.of(MethodHandles.Lookup.class, Class.class);

    private static final Set<ClassDesc> OPERAND_TYPES =
            OPERAND_CLASSES.stream().map(CompilerRuntime::describe).collect(Collectors.toUnmodifiableSet());

    private static final Map<String, Class<?>> LOADABLE_CLASSES_BY_NAME = Stream.concat(
                    OPERAND_CLASSES.stream(), BOOTSTRAP_ONLY_CLASSES.stream())
            .collect(Collectors.toUnmodifiableMap(Class::getName, Function.identity()));

    private CompilerRuntime() {}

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
