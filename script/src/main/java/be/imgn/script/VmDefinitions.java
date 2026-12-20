package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// An immutable snapshot of a VM's definitions, taken with [Vm#definitions()] or, for what every new VM of an
/// engine starts with, [Engine#definitions()], against which [Engine#compile(Source, VmDefinitions)] compiles on
/// any thread.
///
/// A snapshot is thread-safe. It belongs to the engine of the VM it was taken from, and only that engine compiles
/// against it. It holds the definitions' names, kinds and types and the constants' values, but no variable's
/// value, so keeping it keeps no VM state alive.
///
/// **What scripts can reach.** The snapshot lists what the engine and the host offer scripts, from the same
/// definitions the compiler resolves names against: the host functions, constants and global variables, the
/// events, the host arrays, the declared classes with the members scripts see through each, the structs records
/// stand for, the Java enums mapped to script enums, and the built-in namespaces. Each list is sorted by name, and
/// each element carries the description the host gave it, if any. What modules publish with `export global` is not
/// listed: it is the scripts' own. A host generates the reference of its scripting API from these lists:
///
/// ```java
/// for (var function : engine.definitions().functions()) {
///     System.out.println(function.name() + ": " + function.type().name()
///             + function.description().map(text -> " - " + text).orElse(""));
/// }
/// ```
///
/// @since 0.1.0
public final class VmDefinitions {

    private final Engine engine;
    private final GlobalScope scope;

    VmDefinitions(Engine engine, GlobalScope scope) {
        this.engine = engine;
        this.scope = scope;
    }

    Engine engine() {
        return engine;
    }

    GlobalScope scope() {
        return scope;
    }

    /// Returns the host functions scripts can call, those of the engine and those the VM defines, sorted by path.
    ///
    /// @return the host functions
    /// @since 0.1.0
    public List<FunctionDefinition> functions() {
        return DefinitionListing.functions(this);
    }

    /// Returns the global constants, of the engine and of the VM, sorted by path.
    ///
    /// @return the constants
    /// @since 0.1.0
    public List<ConstantDefinition> constants() {
        return DefinitionListing.constants(this);
    }

    /// Returns the global variables the host defines in the VM, sorted by path; an engine defines none.
    ///
    /// @return the global variables
    /// @since 0.1.0
    public List<VariableDefinition> variables() {
        return DefinitionListing.variables(this);
    }

    /// Returns the events the engine declares, sorted by path.
    ///
    /// @return the events
    /// @since 0.1.0
    public List<EventDefinition> events() {
        return DefinitionListing.events(this);
    }

    /// Returns the host arrays the engine declares, sorted by path.
    ///
    /// @return the host arrays
    /// @since 0.1.0
    public List<HostArrayDefinition> hostArrays() {
        return DefinitionListing.hostArrays(this);
    }

    /// Returns the declared classes, sorted by script name, each with the members scripts see through it.
    ///
    /// @return the declared classes
    /// @since 0.1.0
    public List<ClassDefinition> classes() {
        return DefinitionListing.classes(this);
    }

    /// Returns the structs that records stand for at the host boundary, sorted by name: those the engine declares
    /// ([Engine.Builder#declareStruct(Class, String)]), and the built-in vector types the engine maps records to.
    ///
    /// @return the structs
    /// @since 0.1.0
    public List<StructDefinition> structs() {
        return DefinitionListing.structs(this);
    }

    /// Returns the Java enums the engine maps to script enums ([Engine.Builder#mapEnum(Class, String)]), sorted by
    /// the script enum's name.
    ///
    /// @return the mapped enums
    /// @since 0.1.0
    public List<EnumDefinition> enums() {
        return DefinitionListing.enums(this);
    }

    /// Returns the names of the built-in namespaces scripts can use, sorted: `events`, `math`, and `random` unless
    /// the engine was built without the built-in generator ([Engine.Builder#builtInRandom(boolean)]).
    ///
    /// @return the built-in namespaces
    /// @since 0.1.0
    public List<String> builtInNamespaces() {
        return DefinitionListing.builtInNamespaces(this);
    }

    /// Returns a description of the snapshot with its number of definitions, for debugging.
    ///
    /// @return a description of this snapshot
    /// @since 0.1.0
    @Override
    public String toString() {
        return "VmDefinitions[definitions=" + scope.definitions().size() + "]";
    }

    /// A host function scripts can call.
    ///
    /// @since 0.1.0
    public static final class FunctionDefinition {

        private final String name;
        private final List<TypeInfo> parameterTypes;
        private final @Nullable List<String> parameterNames;
        private final TypeInfo resultType;
        private final @Nullable String description;

        FunctionDefinition(
                String name,
                List<TypeInfo> parameterTypes,
                @Nullable List<String> parameterNames,
                TypeInfo resultType,
                @Nullable String description) {
            this.name = name;
            this.parameterTypes = List.copyOf(parameterTypes);
            // A function without parameters has all their names.
            this.parameterNames = parameterNames == null && parameterTypes.isEmpty() ? List.of() : parameterNames;
            this.resultType = resultType;
            this.description = description;
        }

        /// Returns the function's path, such as `dice.roll`.
        ///
        /// @return the path
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the types of the function's parameters, in order.
        ///
        /// @return the parameter types
        /// @since 0.1.0
        public List<TypeInfo> parameterTypes() {
            return parameterTypes;
        }

        /// Returns the names of the parameters, in order, as long as [#parameterTypes()]: the names the host gave
        /// ([Vm#defineFunction(String, java.lang.invoke.MethodHandle, String, List)]), or those of its host
        /// interface's method when that was compiled with `-parameters`, else `arg0`, `arg1`...
        /// ([#parameterNamesPresent()]).
        ///
        /// @return the parameter names
        /// @since 0.1.0
        public List<String> parameterNames() {
            return DefinitionListing.parameterNames(parameterNames, parameterTypes.size());
        }

        /// Returns whether the names of [#parameterNames()] are those of the parameters, rather than `arg0`,
        /// `arg1`...: `true` for no parameter.
        ///
        /// @return `true` if the parameter names are known
        /// @since 0.1.0
        public boolean parameterNamesPresent() {
            return parameterNames != null;
        }

        /// Returns the function's result type, [TypeInfo.Builtin#UNIT] for a function without a value.
        ///
        /// @return the result type
        /// @since 0.1.0
        public TypeInfo resultType() {
            return resultType;
        }

        /// Returns the function's type, `fn(i32) -> i32`.
        ///
        /// @return the function type
        /// @since 0.1.0
        public TypeInfo.FunctionOf type() {
            return new TypeInfo.FunctionOf(parameterTypes, resultType);
        }

        /// Returns the host's description of the function, if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the function as `name(range: f32, degrees: f32) -> i32` if its parameter names are known, else
        /// as `name: type`, for debugging.
        ///
        /// @return the function's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return parameterNames != null
                    ? DefinitionListing.signatureText(name, parameterTypes, parameterNames, resultType)
                    : name + ": " + type().name();
        }
    }

    /// A global constant.
    ///
    /// @since 0.1.0
    public static final class ConstantDefinition {

        private final String name;
        private final TypeInfo type;
        private final Object value;
        private final @Nullable String description;

        ConstantDefinition(String name, TypeInfo type, Object value, @Nullable String description) {
            this.name = name;
            this.type = type;
            this.value = value;
            this.description = description;
        }

        /// Returns the constant's path, such as `rules.maxLevel`.
        ///
        /// @return the path
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the constant's type: `i32`, `i64`, `f32`, `bool` or `string`.
        ///
        /// @return the type
        /// @since 0.1.0
        public TypeInfo type() {
            return type;
        }

        /// Returns the constant's value, boxed: an `Integer`, `Long`, `Float`, `Boolean` or `String`.
        ///
        /// @return the value
        /// @since 0.1.0
        public Object value() {
            return value;
        }

        /// Returns the host's description of the constant, if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the constant as `name: type = value`, for debugging.
        ///
        /// @return the constant's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return name + ": " + type.name() + " = " + value;
        }
    }

    /// A global variable the host defines.
    ///
    /// @since 0.1.0
    public static final class VariableDefinition {

        private final String name;
        private final TypeInfo type;
        private final boolean readOnly;
        private final @Nullable String description;

        VariableDefinition(String name, TypeInfo type, boolean readOnly, @Nullable String description) {
            this.name = name;
            this.type = type;
            this.readOnly = readOnly;
            this.description = description;
        }

        /// Returns the variable's path, such as `party.gold`.
        ///
        /// @return the path
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the variable's type.
        ///
        /// @return the type
        /// @since 0.1.0
        public TypeInfo type() {
            return type;
        }

        /// Returns whether scripts can only read the variable ([Vm#defineReadOnlyVariable]).
        ///
        /// @return `true` if the variable is read-only to scripts
        /// @since 0.1.0
        public boolean readOnly() {
            return readOnly;
        }

        /// Returns the host's description of the variable, if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the variable as `name: type`, `read-only` first if it is, for debugging.
        ///
        /// @return the variable's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return (readOnly ? "read-only " : "") + name + ": " + type.name();
        }
    }

    /// An event the engine declares, which modules handle with `on` and scripts raise through `events`.
    ///
    /// @since 0.1.0
    public static final class EventDefinition {

        private final String name;
        private final List<TypeInfo> parameterTypes;
        private final @Nullable String description;

        EventDefinition(String name, List<TypeInfo> parameterTypes, @Nullable String description) {
            this.name = name;
            this.parameterTypes = List.copyOf(parameterTypes);
            this.description = description;
        }

        /// Returns the event's path, as written after `events.`, such as `player.enteredArea`.
        ///
        /// @return the path
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the types of the event's parameters, in order.
        ///
        /// @return the parameter types
        /// @since 0.1.0
        public List<TypeInfo> parameterTypes() {
            return parameterTypes;
        }

        /// Returns the host's description of the event, if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the event as `name(types)`, for debugging.
        ///
        /// @return the event's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return name + DefinitionListing.parameterText(parameterTypes, null);
        }
    }

    /// A host array the engine declares.
    ///
    /// @since 0.1.0
    public static final class HostArrayDefinition {

        private final String name;
        private final TypeInfo elementType;
        private final @Nullable String description;

        HostArrayDefinition(String name, TypeInfo elementType, @Nullable String description) {
            this.name = name;
            this.elementType = elementType;
            this.description = description;
        }

        /// Returns the host array's path, such as `particles`.
        ///
        /// @return the path
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the type of the host array's elements.
        ///
        /// @return the element type
        /// @since 0.1.0
        public TypeInfo elementType() {
            return elementType;
        }

        /// Returns the host's description of the host array, if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the host array as `name: Array<element>`, for debugging.
        ///
        /// @return the host array's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return name + ": Array<" + elementType.name() + ">";
        }
    }

    /// A declared Java class, with the members scripts see through it: those it declares and those it inherits
    /// from declared supertypes, as its declaration and the engine's [Engine#exposedMembersOnly()] leave them.
    ///
    /// @since 0.1.0
    public static final class ClassDefinition {

        private final String name;
        private final Class<?> javaClass;
        private final List<String> supertypes;
        private final List<MethodDefinition> constructors;
        private final List<MethodDefinition> methods;
        private final List<FieldDefinition> fields;
        private final @Nullable String description;

        ClassDefinition(
                String name,
                Class<?> javaClass,
                List<String> supertypes,
                List<MethodDefinition> constructors,
                List<MethodDefinition> methods,
                List<FieldDefinition> fields,
                @Nullable String description) {
            this.name = name;
            this.javaClass = javaClass;
            this.supertypes = List.copyOf(supertypes);
            this.constructors = List.copyOf(constructors);
            this.methods = List.copyOf(methods);
            this.fields = List.copyOf(fields);
            this.description = description;
        }

        /// Returns the class's script name.
        ///
        /// @return the script name
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the Java class.
        ///
        /// @return the class
        /// @since 0.1.0
        public Class<?> javaClass() {
            return javaClass;
        }

        /// Returns the script names of the declared classes this class is a subtype of, nearest first.
        ///
        /// @return the declared supertypes
        /// @since 0.1.0
        public List<String> supertypes() {
            return supertypes;
        }

        /// Returns the constructors scripts can call with `new`, each named `new`; none for an interface or an
        /// abstract class.
        ///
        /// @return the constructors
        /// @since 0.1.0
        public List<MethodDefinition> constructors() {
            return constructors;
        }

        /// Returns the methods scripts can call, static and instance, sorted by name, overloads in a fixed order.
        ///
        /// @return the methods
        /// @since 0.1.0
        public List<MethodDefinition> methods() {
            return methods;
        }

        /// Returns the fields scripts can read, static and instance, sorted by name.
        ///
        /// @return the fields
        /// @since 0.1.0
        public List<FieldDefinition> fields() {
            return fields;
        }

        /// Returns the host's description of the class ([ClassDeclaration#description(String)]), if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the class's script name and Java name, for debugging.
        ///
        /// @return the class's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return name + " (" + javaClass.getName() + ")";
        }
    }

    /// A constructor or a method of a declared class that scripts can call.
    ///
    /// @since 0.1.0
    public static final class MethodDefinition {

        private final String name;
        private final boolean isStatic;
        private final List<TypeInfo> parameterTypes;
        private final @Nullable List<String> parameterNames;
        private final TypeInfo resultType;
        private final @Nullable String description;

        MethodDefinition(
                String name,
                boolean isStatic,
                List<TypeInfo> parameterTypes,
                @Nullable List<String> parameterNames,
                TypeInfo resultType,
                @Nullable String description) {
            this.name = name;
            this.isStatic = isStatic;
            this.parameterTypes = List.copyOf(parameterTypes);
            this.parameterNames = parameterNames;
            this.resultType = resultType;
            this.description = description;
        }

        /// Returns the method's name, `new` for a constructor.
        ///
        /// @return the name
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns whether scripts call it on the class rather than on an object: a static method; a constructor
        /// is neither.
        ///
        /// @return `true` for a static method
        /// @since 0.1.0
        public boolean isStatic() {
            return isStatic;
        }

        /// Returns the types scripts pass, in order, with their nullness ([TypeInfo.NullableOf]).
        ///
        /// @return the parameter types
        /// @since 0.1.0
        public List<TypeInfo> parameterTypes() {
            return parameterTypes;
        }

        /// Returns the names of the parameters, in order, as long as [#parameterTypes()]: their Java names when
        /// the class that declares the method or constructor was compiled with `-parameters`, else `arg0`,
        /// `arg1`... ([#parameterNamesPresent()]).
        ///
        /// @return the parameter names
        /// @since 0.1.0
        public List<String> parameterNames() {
            return DefinitionListing.parameterNames(parameterNames, parameterTypes.size());
        }

        /// Returns whether the names of [#parameterNames()] are those of the parameters, rather than `arg0`,
        /// `arg1`...: `true` for no parameter.
        ///
        /// @return `true` if the parameter names are known
        /// @since 0.1.0
        public boolean parameterNamesPresent() {
            return parameterNames != null;
        }

        /// Returns the type of a call, with its nullness: the class for a constructor, `()` for a method without
        /// a result, and a [TypeInfo.ResultOf] when the declaration maps exceptions to results.
        ///
        /// @return the result type
        /// @since 0.1.0
        public TypeInfo resultType() {
            return resultType;
        }

        /// Returns the host's description of this method or constructor
        /// ([ClassDeclaration#describe(java.lang.reflect.Member, String)]), else of the members of its name
        /// ([ClassDeclaration#describe(String, String)]), if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the method as `name(types) -> type`, `static` first if it is, each type after its parameter's
        /// name if the names are known (`name(range: f32) -> i32`), without a result type for a method
        /// without a value, as a function type leaves it out ([TypeInfo.FunctionOf#name()]).
        ///
        /// @return the method's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return (isStatic ? "static " : "")
                    + DefinitionListing.signatureText(name, parameterTypes, parameterNames, resultType);
        }
    }

    /// A field of a declared class that scripts can read.
    ///
    /// @since 0.1.0
    public static final class FieldDefinition {

        private final String name;
        private final boolean isStatic;
        private final TypeInfo type;
        private final @Nullable TypeInfo writeType;
        private final @Nullable String description;

        FieldDefinition(
                String name,
                boolean isStatic,
                TypeInfo type,
                @Nullable TypeInfo writeType,
                @Nullable String description) {
            this.name = name;
            this.isStatic = isStatic;
            this.type = type;
            this.writeType = writeType;
            this.description = description;
        }

        /// Returns the field's name.
        ///
        /// @return the name
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns whether scripts read it on the class rather than on an object.
        ///
        /// @return `true` for a static field
        /// @since 0.1.0
        public boolean isStatic() {
            return isStatic;
        }

        /// Returns the type scripts read, with its nullness: a field of a Java primitive type that is no script type,
        /// such as `double`, is [TypeInfo.Other], which a script converts as it reads it (`f32.fromDouble`).
        ///
        /// @return the type
        /// @since 0.1.0
        public TypeInfo type() {
            return type;
        }

        /// Returns whether scripts can assign the field: it is not `final`, and its type lets a script value be
        /// written to it.
        ///
        /// @return `true` if scripts can assign it
        /// @since 0.1.0
        public boolean writable() {
            return writeType != null;
        }

        /// Returns the type a value scripts assign to the field must have, if they can assign it: its [#type()],
        /// except for a field of an undeclared class, which scripts read as a declared supertype but write only
        /// with a value of the field's own class, an opaque type.
        ///
        /// @return the type of a write, empty if scripts cannot assign the field
        /// @since 0.1.0
        public Optional<TypeInfo> writeType() {
            return Optional.ofNullable(writeType);
        }

        /// Returns the host's description of this field ([ClassDeclaration#describe(java.lang.reflect.Member,
        /// String)]), else of the
        /// members of its name ([ClassDeclaration#describe(String, String)]), if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the field as `name: type`, `static` first if it is, for debugging.
        ///
        /// @return the field's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return (isStatic ? "static " : "") + name + ": " + type.name() + (writeType == null ? " (read-only)" : "");
        }
    }

    /// A struct that records stand for at the host boundary, with its fields.
    ///
    /// @since 0.1.0
    public static final class StructDefinition {

        private final String name;
        private final List<Field> fields;
        private final List<Class<? extends Record>> records;
        private final @Nullable String description;

        StructDefinition(
                String name, List<Field> fields, List<Class<? extends Record>> records, @Nullable String description) {
            this.name = name;
            this.fields = List.copyOf(fields);
            this.records = List.copyOf(records);
            this.description = description;
        }

        /// Returns the struct's name, such as `Stats` or `vec3`.
        ///
        /// @return the name
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the struct's fields, in order: the components of its records, all of which scripts see.
        ///
        /// @return the fields
        /// @since 0.1.0
        public List<Field> fields() {
            return fields;
        }

        /// Returns the records that stand for the struct, its primary record first.
        ///
        /// @return the records
        /// @since 0.1.0
        public List<Class<? extends Record>> records() {
            return records;
        }

        /// Returns the host's description of the struct, if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the struct as `name { fields }`, for debugging.
        ///
        /// @return the struct's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return name + " " + fields;
        }

        /// A field of a struct.
        ///
        /// @param name the field's name
        /// @param type its type
        /// @since 0.1.0
        public record Field(String name, TypeInfo type) {

            /// Creates a field.
            ///
            /// @throws NullPointerException if an argument is `null`
            /// @since 0.1.0
            public Field {
                requireNonNull(name, "name");
                requireNonNull(type, "type");
            }
        }
    }

    /// A Java enum mapped to a script enum.
    ///
    /// @since 0.1.0
    public static final class EnumDefinition {

        private final String name;
        private final Class<?> javaClass;
        private final List<String> variants;
        private final @Nullable String description;

        EnumDefinition(String name, Class<?> javaClass, List<String> variants, @Nullable String description) {
            this.name = name;
            this.javaClass = javaClass;
            this.variants = List.copyOf(variants);
            this.description = description;
        }

        /// Returns the script enum's module and name, such as `monsters.Element`.
        ///
        /// @return the script enum's name
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns the Java enum.
        ///
        /// @return the enum class
        /// @since 0.1.0
        public Class<?> javaClass() {
            return javaClass;
        }

        /// Returns the variants the script enum must have, the names of the Java enum's constants in order.
        ///
        /// @return the variants
        /// @since 0.1.0
        public List<String> variants() {
            return variants;
        }

        /// Returns the host's description of the enum, if it gave one.
        ///
        /// @return the description
        /// @since 0.1.0
        public Optional<String> description() {
            return Optional.ofNullable(description);
        }

        /// Returns the enum as `name (Java class)`, for debugging.
        ///
        /// @return the enum's text
        /// @since 0.1.0
        @Override
        public String toString() {
            return name + " (" + javaClass.getName() + ")";
        }
    }
}
