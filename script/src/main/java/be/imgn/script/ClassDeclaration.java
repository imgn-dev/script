package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.DeclarationOptions;
import java.lang.reflect.Member;
import java.util.function.Consumer;

/// The configuration of a Java class declared on an engine with
/// [Engine.Builder#declareClass(Class, Consumer)]: the name scripts use for it, which of its members they see,
/// their nullness, the exceptions mapped to results, and the descriptions the engine lists with them
/// ([VmDefinitions#classes()]).
///
/// ```java
/// var engine = Engine.builder()
///         .declareClass(Inventory.class, inventory -> inventory
///                 .name("Bag")
///                 .hide("clear")
///                 .mapException("parse", NumberFormatException.class))
///         .build();
/// ```
///
/// A declaration is valid only during the configuration call: using it afterwards throws an
/// [IllegalStateException]. Each option is checked as it is given, with what the class alone decides: naming a
/// member the class does not have as a public member, or a [Member] of another class, is an
/// [IllegalArgumentException], so that a typo cannot silently expose or keep a member. Whether a member is
/// visible to scripts is decided when the engine is built.
///
/// **Naming members.** Members are named by their Java name; `"new"` names the constructors. A name covers every
/// overload, and both a field and the methods of that name. A [Member] (a [java.lang.reflect.Field],
/// [java.lang.reflect.Method] or [java.lang.reflect.Constructor]) names one member exactly: a public constructor
/// of the class, or a public field or method that the class declares or inherits. A method also names its
/// overrides, with the type arguments the declared class gives its generic supertypes substituted: through a
/// class that implements `Handler<Hero>`, `Handler.handle(Object)` names `handle(Hero)`, even when the class
/// inherits `handle(Hero)` from a class that is not generic. A bridge method that javac added names the method it
/// calls.
///
/// **What hiding and exposing mean.** [#expose(String...)] and [#hide(String...)] narrow what scripts can name
/// **through this class's type** only. They are not a boundary on the object: a member that this class hides but
/// a declared supertype exposes is still reachable through a value of the supertype, and virtual dispatch then
/// runs this class's implementation, as Java would. To keep a method from scripts altogether, hide it on every
/// declared class that declares it. Members declared only by classes that are not declared are never visible,
/// even when they are public and inherited: in particular, the public methods a class inherits from a
/// package-private superclass are not visible.
///
/// **Engines that show only exposed members.** On an engine built with
/// [Engine.Builder#exposedMembersOnly(boolean)], every declaration is narrowed, even one that exposes nothing:
/// scripts see a member only if the declaration of the class they see it through exposes it, and, for a member
/// inherited from a declared supertype, the supertype's declaration exposes it too. A class that exposes nothing is
/// still a type scripts can name, hold and pass, with no member.
///
/// **Records and enums.** The members javac generates for a record (`equals`, `hashCode`, `toString` and the
/// component accessors) and for an enum (`values`, `valueOf`) are declared by the class itself, so scripts see them
/// like hand-written members; those of [Record] and [Enum] (`ordinal`, `name`, `compareTo`...) are not visible. A
/// record's generated `hashCode` and `toString` may depend on identity hash codes, through components that do not
/// override `hashCode`, so their results may differ from run to run; a host that wants scripts deterministic hides
/// them with [#hide(String...)].
///
/// @since 0.1.0
public final class ClassDeclaration {

    private final DeclarationOptions.Builder options;
    private boolean open = true;

    private ClassDeclaration(DeclarationOptions.Builder options) {
        this.options = options;
    }

    /// Runs `configuration` on a new declaration of `type`, a class that may be declared, closes the
    /// declaration, and returns the options it collected.
    ///
    /// @throws IllegalArgumentException if an option or the script name is invalid
    static DeclarationOptions configure(Class<?> type, Consumer<ClassDeclaration> configuration) {
        var options = new DeclarationOptions.Builder(type);
        var declaration = new ClassDeclaration(options);
        try {
            configuration.accept(declaration);
        } finally {
            declaration.open = false;
        }
        return options.build();
    }

    /// Sets the name scripts use for the class; by default, its simple name ([Class#getSimpleName()]). It must be
    /// an identifier that is not a keyword nor a predeclared name such as `List` (so `java.util.List` must be
    /// renamed), and not the name of another class declared on the engine.
    ///
    /// @param scriptName the class's name in scripts
    /// @return this declaration
    /// @throws NullPointerException if `scriptName` is `null`
    /// @throws IllegalArgumentException if `scriptName` is not an identifier, or is a keyword or a predeclared
    ///     name
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration name(String scriptName) {
        requireNonNull(scriptName, "scriptName");
        requireOpen();
        options.name(scriptName);
        return this;
    }

    /// Narrows the class to the members named `memberNames`: once a declaration exposes members, scripts see only
    /// those. Several calls add up; [#hide(String...)] wins over exposing.
    ///
    /// @param memberNames the names of the members to expose, such as `"volume"` or `"new"`
    /// @return this declaration
    /// @throws NullPointerException if `memberNames` or one of them is `null`
    /// @throws IllegalArgumentException if `memberNames` is empty, or the class has no public member of one of
    ///     them
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration expose(String... memberNames) {
        requireElements(memberNames, "memberNames");
        requireOpen();
        options.expose(memberNames);
        return this;
    }

    /// Narrows the class to `members`, as [#expose(String...)] does, naming each member exactly. Building the
    /// engine fails if scripts cannot see one of them through this class (it is hidden by the declaration of the
    /// class that declares it, has a parameter of an unsafe generic type, is a static member inherited...), since
    /// the host would believe it exposed.
    ///
    /// @param members the members to expose
    /// @return this declaration
    /// @throws NullPointerException if `members` or one of them is `null`
    /// @throws IllegalArgumentException if `members` is empty, or one of them is not a public field, method or
    ///     constructor of the class
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration expose(Member... members) {
        requireElements(members, "members");
        requireOpen();
        options.expose(members);
        return this;
    }

    /// Hides the members named `memberNames` from scripts, through this class's type (see the class description).
    /// Hiding wins over exposing.
    ///
    /// @param memberNames the names of the members to hide, such as `"clear"` or `"new"`
    /// @return this declaration
    /// @throws NullPointerException if `memberNames` or one of them is `null`
    /// @throws IllegalArgumentException if `memberNames` is empty, or the class has no public member of one of
    ///     them
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration hide(String... memberNames) {
        requireElements(memberNames, "memberNames");
        requireOpen();
        options.hide(memberNames);
        return this;
    }

    /// Hides `members` from scripts, as [#hide(String...)] does, naming each member exactly. A member scripts
    /// could not see anyway may be hidden too, so that a host can hide defensively.
    ///
    /// @param members the members to hide
    /// @return this declaration
    /// @throws NullPointerException if `members` or one of them is `null`
    /// @throws IllegalArgumentException if `members` is empty, or one of them is not a public field, method or
    ///     constructor of the class
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration hide(Member... members) {
        requireElements(members, "members");
        requireOpen();
        options.hide(members);
        return this;
    }

    /// Makes the reference types of the members the class itself declares (results, field types and parameters)
    /// non-null where no JSpecify annotation on the type and no [#nullable(String...)] says otherwise, even in a
    /// `@NullUnmarked` scope. The members it inherits from a declared supertype keep the nullness that class's
    /// declaration and annotations give them, also when seen through this class; [#nullable(String...)] and
    /// [#nonNull(String...)] apply to those too. Without annotations and without this option, every Java reference
    /// type is nullable.
    ///
    /// @return this declaration
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration nullMarked() {
        requireOpen();
        options.nullMarked();
        return this;
    }

    /// Makes the results of the methods and the types of the fields named `memberNames` nullable, whatever their
    /// annotations say.
    ///
    /// @param memberNames the names of the methods and fields
    /// @return this declaration
    /// @throws NullPointerException if `memberNames` or one of them is `null`
    /// @throws IllegalArgumentException if `memberNames` is empty, the class has no public method or field of one
    ///     of them, or one of them is non-null by [#nonNull(String...)]
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration nullable(String... memberNames) {
        requireElements(memberNames, "memberNames");
        requireOpen();
        options.nullable(memberNames);
        return this;
    }

    /// Makes the results of the methods and the types of the fields named `memberNames` non-null, whatever their
    /// annotations say. A `null` that such a method returns, or that such a field holds when a script reads it,
    /// traps.
    ///
    /// @param memberNames the names of the methods and fields
    /// @return this declaration
    /// @throws NullPointerException if `memberNames` or one of them is `null`
    /// @throws IllegalArgumentException if `memberNames` is empty, the class has no public method or field of one
    ///     of them, or one of them is nullable by [#nullable(String...)]
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration nonNull(String... memberNames) {
        requireElements(memberNames, "memberNames");
        requireOpen();
        options.nonNull(memberNames);
        return this;
    }

    /// Maps `exceptionType`, and its subclasses, to a result for every method named `methodName`, or for every
    /// constructor if it is `"new"`: a script then sees a call of it as returning a `Result`, whose error is the
    /// exception, instead of trapping. Several calls map several types.
    ///
    /// A method whose result is a Java `double`, `short`, `byte` or `char` cannot have mapped exceptions; map a
    /// method returning `int`, `long` or `float` instead. Neither [ScriptTrap] nor one of its supertypes can be
    /// mapped, since a script trap must always pass through a Java call unchanged.
    ///
    /// @param methodName the name of the methods, or `"new"`
    /// @param exceptionType the exception type to map
    /// @return this declaration
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if the class has no public method or constructor named `methodName`, one
    ///     of those methods returns a Java `long`, `double`, `short`, `byte` or `char`, or `exceptionType` is
    ///     [ScriptTrap], [RuntimeException] or [Exception]
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration mapException(String methodName, Class<? extends Exception> exceptionType) {
        requireNonNull(methodName, "methodName");
        requireNonNull(exceptionType, "exceptionType");
        requireOpen();
        options.mapException(methodName, exceptionType);
        return this;
    }

    /// Maps `exceptionType` to a result for the one method or constructor `method`, as
    /// [#mapException(String, Class)] does for every overload of a name.
    ///
    /// @param method a public method or constructor of the class
    /// @param exceptionType the exception type to map
    /// @return this declaration
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `method` is not a public method or constructor of the class, returns a
    ///     Java `long`, `double`, `short`, `byte` or `char`, or `exceptionType` is [ScriptTrap],
    ///     [RuntimeException] or [Exception]
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration mapException(Member method, Class<? extends Exception> exceptionType) {
        requireNonNull(method, "method");
        requireNonNull(exceptionType, "exceptionType");
        requireOpen();
        options.mapException(method, exceptionType);
        return this;
    }

    /// Sets the description of the class, which [VmDefinitions#classes()] lists with it, for the host's reference
    /// documentation or tooling; a later call replaces it. A description never changes what scripts see, how they
    /// compile, nor what a save holds.
    ///
    /// @param text the description
    /// @return this declaration
    /// @throws NullPointerException if `text` is `null`
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration description(String text) {
        requireNonNull(text, "text");
        requireOpen();
        options.description(text);
        return this;
    }

    /// Sets the description of the members named `memberName` (`"new"` for the constructors), which
    /// [VmDefinitions#classes()] lists with each of them, overloads and a field of that name alike, unless
    /// [#describe(Member, String)] describes one exactly; a later call for the name replaces it. A member
    /// inherited from a declared supertype takes the description this declaration gives it, else the one the
    /// supertype's gives. A description never changes what scripts see.
    ///
    /// @param memberName the name of the members, such as `"volume"` or `"new"`
    /// @param text the description
    /// @return this declaration
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if the class has no public member named `memberName`
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration describe(String memberName, String text) {
        requireNonNull(memberName, "memberName");
        requireNonNull(text, "text");
        requireOpen();
        options.describe(memberName, text);
        return this;
    }

    /// Sets the description of the one constructor, method or field `member`, which [VmDefinitions#classes()] lists
    /// with it instead of the description of its name ([#describe(String, String)]); a later call for the member
    /// replaces it. A method also describes its overrides, as [#expose(Member...)] names them: describing
    /// `Handler.handle(Object)` describes the `handle(Hero)` that a class implementing `Handler<Hero>` lists. A
    /// member inherited from a declared supertype takes the description this declaration gives it, by member, else
    /// by name, else the one the supertype's declaration gives, by member, else by name. A description never
    /// changes what scripts see.
    ///
    /// @param member a public constructor of the class, or a public field or method that the class declares or
    ///     inherits
    /// @param text the description
    /// @return this declaration
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `member` is not a public field, method or constructor of the class
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration describe(Member member, String text) {
        requireNonNull(member, "member");
        requireNonNull(text, "text");
        requireOpen();
        options.describe(member, text);
        return this;
    }

    /// Makes visible the methods and constructors whose parameters have generic types that erasure makes unsafe,
    /// such as `add(E)` of a `List<E>`, and makes writable the fields of such types. By default they are hidden
    /// (fields read-only), since a script could otherwise pass a value of the wrong type through the erased
    /// parameter; a host whose generic API accepts any value opts in with this option.
    ///
    /// The option applies to every value scripts see as this class, instances of its subclasses included: if
    /// `Box<E>` allows erased parameters and `StringBox extends Box<String>` is declared too, a script can widen a
    /// `StringBox` to `Box` and store any value in it. So opting in on a class accepts heap pollution for its whole
    /// hierarchy. Through a subclass's own type, the members it inherits with such parameters are visible only if
    /// its declaration allows them too.
    ///
    /// @return this declaration
    /// @throws IllegalStateException if the configuration call has returned
    /// @since 0.1.0
    public ClassDeclaration allowErasedParameters() {
        requireOpen();
        options.allowErasedParameters();
        return this;
    }

    private void requireOpen() {
        if (!open) {
            throw new IllegalStateException("a class declaration can only be used during its configuration call");
        }
    }

    private static void requireElements(Object[] elements, String parameter) {
        requireNonNull(elements, parameter);
        for (var index = 0; index < elements.length; index++) {
            requireNonNull(elements[index], parameter + "[" + index + "]");
        }
    }
}
