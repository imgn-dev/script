package be.imgn.script;

import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.StringJoiner;

/// The structure of a script type, as the host sees it in the exports of a module ([Export#type()]) and in the
/// definitions an engine offers scripts ([VmDefinitions]): enough to find every exported value of a struct, or to
/// tell which Java type a value can be read as ([Vm#value(String, String, Class)]).
///
/// ```java
/// for (var export : vm.exports("monsters")) {
///     if (export.type() instanceof TypeInfo.Struct struct && struct.records().contains(MonsterDef.class)) {
///         var def = vm.value("monsters", export.name(), MonsterDef.class);
///     }
/// }
/// ```
///
/// @since 0.1.0
public sealed interface TypeInfo {

    /// Returns the type as script source writes it: `i32`, `List<MonsterDef>`, `Option<string>`, `fn(i32) -> bool`.
    ///
    /// @return the type's name
    /// @since 0.1.0
    String name();

    /// A built-in type: `i32`, `i64`, `f32`, `bool`, `string` or `()`, the unit type, each a constant of this
    /// record, which a host compares types with: `type.equals(TypeInfo.Builtin.I32)`. No other name makes one.
    ///
    /// @param name the type's name
    /// @since 0.1.0
    record Builtin(String name) implements TypeInfo {

        /// The type `i32`.
        ///
        /// @since 0.1.0
        public static final Builtin I32 = new Builtin("i32");

        /// The type `i64`.
        ///
        /// @since 0.1.0
        public static final Builtin I64 = new Builtin("i64");

        /// The type `f32`.
        ///
        /// @since 0.1.0
        public static final Builtin F32 = new Builtin("f32");

        /// The type `bool`.
        ///
        /// @since 0.1.0
        public static final Builtin BOOL = new Builtin("bool");

        /// The type `string`.
        ///
        /// @since 0.1.0
        public static final Builtin STRING = new Builtin("string");

        /// The unit type `()`: the result of a function without a value.
        ///
        /// @since 0.1.0
        public static final Builtin UNIT = new Builtin("()");

        /// Creates a built-in type, equal to the constant of that name.
        ///
        /// @throws NullPointerException if `name` is `null`
        /// @throws IllegalArgumentException if `name` names no built-in type
        /// @since 0.1.0
        public Builtin {
            requireNonNull(name, "name");
            if (!List.of("i32", "i64", "f32", "bool", "string", "()").contains(name)) {
                throw new IllegalArgumentException("'" + name + "' is no built-in type");
            }
        }
    }

    /// A struct: a built-in vector type, a struct the engine declares, or a struct a module declares.
    ///
    /// @param name the struct's name as source writes it, without its module's (`MonsterDef`, `vec3`, `Loot`)
    /// @param records the records that stand for it at the host boundary, its primary record first
    ///     ([Engine.Builder#mapRecord(Class, String)]); empty for a struct a module declares, which cannot cross
    /// @since 0.1.0
    record Struct(String name, List<Class<? extends Record>> records) implements TypeInfo {

        /// Creates a struct type.
        ///
        /// @throws NullPointerException if an argument or a record is `null`
        /// @since 0.1.0
        public Struct {
            requireNonNull(name, "name");
            records = List.copyOf(records);
        }
    }

    /// A sum type, which the language declares with `enum`.
    ///
    /// @param name the enum's own name, such as `Element`
    /// @param module the name of the module that declares it, such as `monsters`: with `name`, what
    ///     [Engine.Builder#mapEnum(Class, String)] names
    /// @param variants the names of its variants, in declaration order
    /// @param hasFields whether a variant has fields: such an enum cannot cross to the host
    /// @since 0.1.0
    record EnumType(String name, String module, List<String> variants, boolean hasFields) implements TypeInfo {

        /// Creates an enum type.
        ///
        /// @throws NullPointerException if an argument or a variant is `null`
        /// @since 0.1.0
        public EnumType {
            requireNonNull(name, "name");
            requireNonNull(module, "module");
            variants = List.copyOf(variants);
        }
    }

    /// A `List<T>`.
    ///
    /// @param element its element type
    /// @since 0.1.0
    record ListOf(TypeInfo element) implements TypeInfo {

        /// Creates a list type.
        ///
        /// @throws NullPointerException if `element` is `null`
        /// @since 0.1.0
        public ListOf {
            requireNonNull(element, "element");
        }

        @Override
        public String name() {
            return "List<" + element.name() + ">";
        }
    }

    /// An `Array<T>`.
    ///
    /// @param element its element type
    /// @since 0.1.0
    record ArrayOf(TypeInfo element) implements TypeInfo {

        /// Creates an array type.
        ///
        /// @throws NullPointerException if `element` is `null`
        /// @since 0.1.0
        public ArrayOf {
            requireNonNull(element, "element");
        }

        @Override
        public String name() {
            return "Array<" + element.name() + ">";
        }
    }

    /// A `Map<K, V>`.
    ///
    /// @param key its key type
    /// @param value its value type
    /// @since 0.1.0
    record MapOf(TypeInfo key, TypeInfo value) implements TypeInfo {

        /// Creates a map type.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public MapOf {
            requireNonNull(key, "key");
            requireNonNull(value, "value");
        }

        @Override
        public String name() {
            return "Map<" + key.name() + ", " + value.name() + ">";
        }
    }

    /// An `Option<T>`.
    ///
    /// @param value the type of the value of `Some`
    /// @since 0.1.0
    record OptionOf(TypeInfo value) implements TypeInfo {

        /// Creates an option type.
        ///
        /// @throws NullPointerException if `value` is `null`
        /// @since 0.1.0
        public OptionOf {
            requireNonNull(value, "value");
        }

        @Override
        public String name() {
            return "Option<" + value.name() + ">";
        }
    }

    /// A `Result<T, E>`.
    ///
    /// @param ok the type of the value of `Ok`
    /// @param error the type of the value of `Err`
    /// @since 0.1.0
    record ResultOf(TypeInfo ok, TypeInfo error) implements TypeInfo {

        /// Creates a result type.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public ResultOf {
            requireNonNull(ok, "ok");
            requireNonNull(error, "error");
        }

        @Override
        public String name() {
            return "Result<" + ok.name() + ", " + error.name() + ">";
        }
    }

    /// The nullable form of a type, `string?` or a Java class's.
    ///
    /// @param base the type that is nullable
    /// @since 0.1.0
    record NullableOf(TypeInfo base) implements TypeInfo {

        /// Creates a nullable type.
        ///
        /// @throws NullPointerException if `base` is `null`
        /// @since 0.1.0
        public NullableOf {
            requireNonNull(base, "base");
        }

        @Override
        public String name() {
            return base.name() + "?";
        }
    }

    /// The type of a Java class the engine declares ([Engine.Builder#declareClass(Class)]).
    ///
    /// @param name its script name
    /// @param javaClass the class
    /// @since 0.1.0
    record JavaClass(String name, Class<?> javaClass) implements TypeInfo {

        /// Creates a Java class type.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public JavaClass {
            requireNonNull(name, "name");
            requireNonNull(javaClass, "javaClass");
        }
    }

    /// The type of a Java class that the engine does not declare, which a member of a declared class takes or
    /// returns: scripts hold its values without reaching their members, and pass them back to Java, but cannot
    /// name the type.
    ///
    /// @param name how messages show the type, `<opaque java.util.UUID>`
    /// @param javaClass the Java class, or array type
    /// @since 0.1.0
    record Opaque(String name, Class<?> javaClass) implements TypeInfo {

        /// Creates an opaque type.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public Opaque {
            requireNonNull(name, "name");
            requireNonNull(javaClass, "javaClass");
        }
    }

    /// The type of a function: a function's own, or a function type.
    ///
    /// @param parameters its parameter types
    /// @param result its result type, [Builtin#UNIT] for a function without a value
    /// @since 0.1.0
    record FunctionOf(List<TypeInfo> parameters, TypeInfo result) implements TypeInfo {

        /// Creates a function type.
        ///
        /// @throws NullPointerException if an argument or a parameter is `null`
        /// @since 0.1.0
        public FunctionOf {
            parameters = List.copyOf(parameters);
            requireNonNull(result, "result");
        }

        @Override
        public String name() {
            var text = new StringJoiner(", ", "fn(", ")");
            parameters.forEach(parameter -> text.add(parameter.name()));
            return result.equals(Builtin.UNIT) ? text.toString() : text + " -> " + result.name();
        }
    }

    /// Any other type, such as `Subscription` or `Coroutine`, a coroutine function's type, or a Java primitive type
    /// that is no script type (`double`, `short`, `byte`, `char`), which a member of a declared class takes or
    /// returns.
    ///
    /// @param name the type as script source writes it
    /// @since 0.1.0
    record Other(String name) implements TypeInfo {

        /// Creates a type described by its name only.
        ///
        /// @throws NullPointerException if `name` is `null`
        /// @since 0.1.0
        public Other {
            requireNonNull(name, "name");
        }
    }
}
