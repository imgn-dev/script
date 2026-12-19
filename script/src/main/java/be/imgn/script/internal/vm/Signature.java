package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// What a compiled unit relies on when it uses a global definition (design 4.1): its kind and its types, and a
/// constant's value. Two definitions with equal signatures are interchangeable for compiled code, so a redefinition
/// with an equal signature is compatible, and an installation is valid when each dependency's signature is still
/// the current one (design 7.3).
public sealed interface Signature {

    /// Returns how messages show the signature: `i32`, `read-only i32`, `const i32 = 5`,
    /// `class com.example.Monster`, `struct Stats`.
    String describe();

    /// The signature of a global variable. A variable of a struct type also has the record class through which
    /// the host reads and writes it (milestone 4 design 8.3): two variables of one struct seen through two record
    /// classes have two signatures.
    ///
    /// @param type the variable's type; never the unit or error type
    /// @param readOnly whether scripts may only read it
    /// @param record the record class of a variable of a struct type; `null` for any other type
    record VariableSignature(
            Type type, boolean readOnly, @Nullable Class<? extends Record> record) implements Signature {

        public VariableSignature {
            if ((type instanceof StructType) != (record != null)) {
                throw new IllegalArgumentException(
                        "a variable has a record class exactly when its type is a struct: " + type.displayName());
            }
        }

        /// Creates the signature of a variable whose type is not a struct.
        public VariableSignature(Type type, boolean readOnly) {
            this(type, readOnly, null);
        }

        /// Returns how messages show the signature: `i32`, `read-only i32`, and for a struct with its record class,
        /// `vec3 (record com.example.Position)`.
        @Override
        public String describe() {
            var typeText =
                    record == null ? type.displayName() : type.displayName() + " (record " + record.getName() + ")";
            return readOnly ? "read-only " + typeText : typeText;
        }
    }

    /// The signature of a global constant: its type and value, since code that uses a constant compiles to its
    /// value.
    ///
    /// Values compare with [Object#equals(Object)], which for a `Float` compares the bits
    /// [Float#floatToIntBits(float)] gives: every NaN is one value, and `-0.0` differs from `0.0` (design 3.4).
    ///
    /// @param type the constant's type; never the unit or error type
    /// @param value its value: an `Integer`, `Float`, `Boolean` or `String` of the type
    record ConstantSignature(Type type, Object value) implements Signature {

        @Override
        public String describe() {
            return "const " + type.displayName() + " = " + valueText();
        }

        private String valueText() {
            return switch (value) {
                case String string when type == BuiltinType.STRING -> '"' + string + '"';
                case Float floatingPoint -> TextForms.of(floatingPoint);
                default -> value.toString();
            };
        }
    }

    /// The signature of a host function (design 3.3): its parameter types and its return type, since code that calls
    /// it passes and receives values of exactly those types, and its JVM type, which names the record class through
    /// which each struct crosses (milestone 4 design 8.2): two functions taking records of one struct through two
    /// record classes have two signatures.
    ///
    /// @param parameterTypes the types of its parameters, each with a value
    /// @param returnType its return type; the unit type for a function without a value
    /// @param methodType the JVM type of a function of this signature (design 1.2): the type of its call sites and
    ///     of its adapted implementation. A declared class is its class (milestone 3 design 1.3), and a struct the
    ///     record class of its implementation's type
    record FunctionSignature(List<Type> parameterTypes, Type returnType, MethodType methodType)
            implements CallableSignature {

        public FunctionSignature {
            parameterTypes = List.copyOf(parameterTypes);
            if (methodType.parameterCount() != parameterTypes.size()) {
                throw new IllegalArgumentException(
                        "the JVM type " + methodType + " does not have " + parameterTypes.size() + " parameters");
            }
        }

        /// Creates the signature of a function whose types are not structs, whose JVM type they give.
        ///
        /// @throws IllegalStateException if one of the types is a struct, which needs its record class
        public FunctionSignature(List<Type> parameterTypes, Type returnType) {
            this(parameterTypes, returnType, methodTypeOf(parameterTypes, returnType));
        }

        @Override
        public String describe() {
            var parameters = new StringJoiner(", ", "fn(", ")");
            for (var index = 0; index < parameterTypes.size(); index++) {
                parameters.add(describe(parameterTypes.get(index), methodType.parameterType(index)));
            }
            return returnType == BuiltinType.UNIT
                    ? parameters.toString()
                    : parameters + " -> " + describe(returnType, methodType.returnType());
        }

        /// Returns how [#describe()] shows `type`, of the JVM class `jvmClass`: a struct with its record class,
        /// `vec3 (com.example.Position)`, since the record class is part of the signature.
        private static String describe(Type type, Class<?> jvmClass) {
            return type instanceof StructType
                    ? type.displayName() + " (" + jvmClass.getName() + ")"
                    : type.displayName();
        }

        private static MethodType methodTypeOf(List<Type> parameterTypes, Type returnType) {
            var parameterClasses =
                    parameterTypes.stream().map(FunctionSignature::jvmClassOf).toList();
            return MethodType.methodType(jvmClassOf(returnType), parameterClasses);
        }

        /// Returns the JVM class of a value of `type`, a type with one scalar or the unit type (`void`).
        public static Class<?> jvmClassOf(Type type) {
            return switch (type) {
                case BuiltinType.I32 -> int.class;
                case BuiltinType.I64 -> long.class;
                case BuiltinType.F32 -> float.class;
                case BuiltinType.BOOL -> boolean.class;
                case BuiltinType.STRING -> String.class;
                case BuiltinType.UNIT -> void.class;
                case JavaClassType classType -> classType.declaredClass().javaClass();
                case BuiltinType.ERROR -> throw new IllegalStateException("no JVM type for the error type");
                default -> throw new IllegalStateException("no host function has the type " + type.displayName());
            };
        }
    }

    /// The signature of a function scripts call through the call site of its global path (design 3.3): a host
    /// function, or a function a module published (milestone 6 design 7.2).
    sealed interface CallableSignature extends Signature {

        /// Returns the types of its parameters, each with a value.
        List<Type> parameterTypes();

        /// Returns its return type; the unit type for a function without a value.
        Type returnType();
    }

    /// The signature of a function a module published into the global scope (milestone 6 design 7.2): its
    /// parameter and return types, which may be any script types, structs, sum types, collections and function
    /// types included, since scripts call it through a call site of its scalarised type (milestone 4 design 4.1),
    /// which takes no records. Two published functions with equal signatures are interchangeable for compiled
    /// code, so a module permitted to replace one (design 7.3) must declare an equal signature.
    ///
    /// @param parameterTypes the types of its parameters, each with a value
    /// @param returnType its return type; the unit type for a function without a value
    record ScriptFunctionSignature(List<Type> parameterTypes, Type returnType) implements CallableSignature {

        public ScriptFunctionSignature {
            parameterTypes = List.copyOf(parameterTypes);
        }

        /// Returns how messages show the signature: `fn(i32, Wave) -> bool`, as a function type is written.
        @Override
        public String describe() {
            var parameters = new StringJoiner(", ", "fn(", ")");
            for (var type : parameterTypes) {
                parameters.add(type.displayName());
            }
            return returnType == BuiltinType.UNIT
                    ? parameters.toString()
                    : parameters + " -> " + returnType.displayName();
        }
    }

    /// The signature of a type, a constant or a module variable a module published into the global scope
    /// (milestone 6 design 7.2): its export, through which other modules and snippets name, construct and match
    /// the type, fold the constant's value, or read the variable's cell, as an import of it would.
    ///
    /// @param export the export the module publishes; never a function, whose signature is a
    ///     [ScriptFunctionSignature]
    record PublishedSignature(ModuleExport export) implements Signature {

        public PublishedSignature {
            if (export instanceof ModuleExport.FunctionExport function) {
                throw new IllegalArgumentException(
                        "a published function has a script function signature: " + function.name());
            }
        }

        /// Returns how messages show the signature: `struct waves.Wave`, `enum waves.Outcome`, `const i32`,
        /// `let i32` or `var i32`.
        @Override
        public String describe() {
            return switch (export) {
                case ModuleExport.TypeExport type ->
                    (type.type() instanceof StructSymbol ? "struct " : "enum ")
                            + type.type().displayName();
                case ModuleExport.ConstantExport constant ->
                    "const " + constant.type().displayName();
                case ModuleExport.VariableExport variable ->
                    (variable.mutable() ? "var " : "let ") + variable.type().displayName();
                case ModuleExport.FunctionExport function -> "fn " + function.name();
            };
        }
    }

    /// The signature of a Java class declared on the engine (milestone 3 design 1.4): an engine-level definition
    /// at a one-segment path, its script name, so that it conflicts with every other definition and namespace
    /// there.
    ///
    /// @param declaredClass the class and its script name
    record ClassSignature(DeclaredClass declaredClass) implements Signature {

        @Override
        public String describe() {
            return "class " + declaredClass.javaClass().getName();
        }
    }

    /// The signature of an engine struct type (milestone 4 design 8.1), declared from a Java record: an
    /// engine-level definition at a one-segment path, its script name, like a declared class.
    ///
    /// @param struct the struct, compared by identity
    record StructSignature(StructSymbol struct) implements Signature {

        @Override
        public String describe() {
            return "struct " + struct.name();
        }
    }

    /// The signature of a host array (milestone 5 design 6.4): an engine definition whose script type is
    /// `Array<T>` of its element type, which each VM of the engine holds in a storage of its own and binds to the
    /// host's arrays.
    ///
    /// @param name the host array's path
    /// @param elementType the type of its elements: `i32`, `f32`, `bool`, or a struct whose fields are, at any
    ///     depth, of those types or such structs
    /// @param record the record class through which the host declared a struct element type; `null` for a scalar
    ///     one
    record HostArraySignature(
            String name, Type elementType, @Nullable Class<? extends Record> record) implements Signature {

        public HostArraySignature {
            if ((elementType instanceof StructType) != (record != null)) {
                throw new IllegalArgumentException(
                        "a host array has a record class exactly when its elements are structs: "
                                + elementType.displayName());
            }
        }

        /// Returns the script type of the host array: `Array<T>` of its element type.
        public ArrayType type() {
            return new ArrayType(elementType);
        }

        /// Returns how messages show the signature: `host array Array<f32>`, and for a struct element type with
        /// its record class, `host array Array<Particle> (record com.example.Particle)`.
        @Override
        public String describe() {
            var text = "host array " + type().displayName();
            return record == null ? text : text + " (record " + record.getName() + ")";
        }
    }
}
