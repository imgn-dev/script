package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A function declared by the module (design 4), or a method of one of its types (milestone 4 design 1.5), whose
/// first parameter is `self`, or an operator definition of one of its types (design 5), named as
/// [OverloadableOperator] says; or a function of another module, which the module reaches through an import
/// (milestone 6 design 6.6) or through the global path the other module published it at (milestone 6 design
/// 7.2); or a declared event handler of the module (milestone 6 design 9.2), which nothing calls by name.
/// Compared by identity, like every symbol.
///
/// A function whose header had a syntax error has an unknown signature: its calls are not checked, and have the error
/// type, so that they report nothing more.
public final class FunctionSymbol implements Symbol, ValueFunction {

    /// The prefix of a declared handler's name, which its event's path follows.
    public static final String HANDLER_NAME_PREFIX = "on ";

    /// What separates a type's name from its method's in the name of the method in the module class.
    private static final String METHOD_SEPARATOR = "$";

    /// The prefix of a declared handler's method's name, `on` being a keyword (milestone 6 design 9.2).
    private static final String HANDLER_METHOD_PREFIX = "on$";

    private final String name;
    private final List<Type> parameterTypes;
    private final Type returnType;
    private final boolean exported;
    private final boolean signatureKnown;
    private final SourceSpan nameSpan;
    private final @Nullable TypeSymbol owner;
    private final @Nullable String module;
    private final @Nullable String globalPath;

    /// The path of the event a declared handler handles (milestone 6 design 9.2), or `null` for any other
    /// function.
    private final @Nullable String eventPath;

    /// A handler's ordinal among its module's handlers of the same event, from 1; 0 for any other function.
    private final int handlerOrdinal;

    /// Creates the symbol of a function of the module; `returnType` is [BuiltinType#UNIT] for a function that
    /// returns no value.
    public FunctionSymbol(
            String name,
            List<Type> parameterTypes,
            Type returnType,
            boolean exported,
            boolean signatureKnown,
            SourceSpan nameSpan) {
        this(name, parameterTypes, returnType, exported, signatureKnown, nameSpan, null);
    }

    /// Creates the symbol of a function declared where `declaredIn` says, a function of a module or a method of
    /// one of its types, whose parameter types then start with the type of `self`; `returnType` is
    /// [BuiltinType#UNIT] for a function that returns no value. `declaredIn` is `null` for a function that
    /// lowering makes, which only its own module calls.
    public FunctionSymbol(
            String name,
            List<Type> parameterTypes,
            Type returnType,
            boolean exported,
            boolean signatureKnown,
            SourceSpan nameSpan,
            @Nullable DeclaredIn declaredIn) {
        this.name = name;
        this.parameterTypes = List.copyOf(parameterTypes);
        this.returnType = returnType;
        this.exported = exported;
        this.signatureKnown = signatureKnown;
        this.nameSpan = nameSpan;
        this.owner = declaredIn == null ? null : declaredIn.owner();
        this.module = declaredIn == null ? null : declaredIn.module();
        this.globalPath = null;
        this.eventPath = null;
        this.handlerOrdinal = 0;
    }

    /// Creates the symbol through which other modules and snippets reach the function a module published at the
    /// global path `path` (milestone 6 design 7.2), whose signature is `parameterTypes` and `returnType`, and
    /// which the module `module` owns when they are compiled. Its calls go through the path's call site and its
    /// value is the path's (design 1.4), so that both follow a replacement (design 7.3).
    private FunctionSymbol(String path, List<Type> parameterTypes, Type returnType, String module) {
        this.name = path;
        this.parameterTypes = List.copyOf(parameterTypes);
        this.returnType = returnType;
        this.exported = true;
        this.signatureKnown = true;
        this.nameSpan = SourceSpan.emptyAt(0);
        this.owner = null;
        this.module = module;
        this.globalPath = path;
        this.eventPath = null;
        this.handlerOrdinal = 0;
    }

    /// Creates the symbol of the declared handler of ordinal `ordinal` of the event `eventPath` in the module
    /// `module` (milestone 6 design 9.2), whose parameters are of `parameterTypes`, written at `pathSpan`. It
    /// returns nothing, and has no name to call it by: its name is how stack frames show it, `on entityHit`.
    private FunctionSymbol(
            String module, String eventPath, int ordinal, List<Type> parameterTypes, SourceSpan pathSpan) {
        this.name = HANDLER_NAME_PREFIX + eventPath;
        this.parameterTypes = List.copyOf(parameterTypes);
        this.returnType = BuiltinType.UNIT;
        this.exported = false;
        this.signatureKnown = true;
        this.nameSpan = pathSpan;
        this.owner = null;
        this.module = module;
        this.globalPath = null;
        this.eventPath = eventPath;
        this.handlerOrdinal = ordinal;
    }

    /// Returns the symbol of the declared handler of ordinal `ordinal`, from 1, among the handlers of the event
    /// `eventPath` the module `module` declares, whose parameters are of `parameterTypes`, written at
    /// `pathSpan` (milestone 6 design 9.2).
    static FunctionSymbol handler(
            String module, String eventPath, int ordinal, List<Type> parameterTypes, SourceSpan pathSpan) {
        return new FunctionSymbol(module, eventPath, ordinal, parameterTypes, pathSpan);
    }

    /// Returns the symbol of the function published at the global path `path`, of the signature
    /// `parameterTypes` and `returnType`, owned by the module `module` (milestone 6 design 7.2).
    static FunctionSymbol published(String path, List<Type> parameterTypes, Type returnType, String module) {
        return new FunctionSymbol(path, parameterTypes, returnType, module);
    }

    @Override
    public String name() {
        return name;
    }

    public List<Type> parameterTypes() {
        return parameterTypes;
    }

    public Type returnType() {
        return returnType;
    }

    public boolean exported() {
        return exported;
    }

    public boolean signatureKnown() {
        return signatureKnown;
    }

    public SourceSpan nameSpan() {
        return nameSpan;
    }

    /// Returns the name of the module that declares it, or `null` for a function that lowering made (milestone 6
    /// design 6.6): a function of another module is called through its script call site, never by its class.
    public @Nullable String module() {
        return module;
    }

    /// Returns the global path through which this symbol reaches a function a module published (milestone 6
    /// design 7.2), or `null` for a function reached by its own name or through an import.
    public @Nullable String globalPath() {
        return globalPath;
    }

    /// Returns the path of the event this declared handler handles, or `null` if it is not a handler.
    public @Nullable String eventPath() {
        return eventPath;
    }

    /// Returns this declared handler's ordinal among its module's handlers of the same event, from 1; 0 if it
    /// is not a handler.
    public int handlerOrdinal() {
        return handlerOrdinal;
    }

    /// Returns the type whose method this is, or `null` for a function of the module.
    public @Nullable TypeSymbol owner() {
        return owner;
    }

    /// Returns how diagnostics name it without its type: its name, or `operator +` for an operator.
    public String displayName() {
        return owner == null ? name : OverloadableOperator.displayNameOf(name);
    }

    /// Returns how diagnostics and stack traces name it: `dollars` for a function, `Money.dollars` for a method,
    /// `Money.operator +` for an operator.
    public String qualifiedName() {
        var type = owner;
        return type == null ? name : type.name() + "." + displayName();
    }

    /// Returns the name of its method in the module class: its name, `Money$dollars` for a method or an
    /// operator of a type, or `on$player$enteredArea$1` for the first handler of `player.enteredArea`.
    public String methodName() {
        var path = eventPath;
        if (path != null) {
            return HANDLER_METHOD_PREFIX + path.replace('.', '$') + METHOD_SEPARATOR + handlerOrdinal;
        }
        var type = owner;
        return type == null ? name : type.name() + METHOD_SEPARATOR + name;
    }

    @Override
    public String toString() {
        return "fn " + qualifiedName();
    }

    /// Where a function is declared: the module that declares it, and the type whose method it is, if it is one.
    ///
    /// @param module the name of the module
    /// @param owner the type whose method it is; `null` for a function of the module
    public record DeclaredIn(String module, @Nullable TypeSymbol owner) {}
}
