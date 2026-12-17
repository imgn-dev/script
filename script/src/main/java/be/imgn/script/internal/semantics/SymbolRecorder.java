package be.imgn.script.internal.semantics;

import be.imgn.script.SourceLocation;
import be.imgn.script.SymbolInfo;
import be.imgn.script.SyntaxNode;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.syntax.NameSpans;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.EventSignature;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.StructSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/// Records what the names of a module's source refer to while the binders check it, for an editor (milestone 9
/// design 6.2): each name the binders resolve and each name a declaration declares, by the offset where the name
/// starts; the names declared, which completion offers where they are visible; and the receiver of each member
/// access, whose members completion offers after its `.`.
///
/// A name recorded twice keeps its first record. A name the binders resolve to nothing, or to the erroneous symbol of
/// a reported import, is not recorded.
public final class SymbolRecorder {

    /// What a coroutine function's type starts with, as its declaration writes it (milestone 10 design 8).
    private static final String COROUTINE_PREFIX = "coroutine ";

    private final SourceText source;
    private final List<Token> tokens;
    private final String moduleName;
    private final GlobalScope globals;

    /// The symbol of each name, by the offset where the name starts.
    private final TreeMap<Integer, SymbolInfo> symbols = new TreeMap<>();

    /// The names the module declares, in the order they are declared.
    private final List<Declared> declarations = new ArrayList<>();

    /// The receiver of each member access, by the offset where the member's name starts.
    private final TreeMap<Integer, Receiver> receivers = new TreeMap<>();

    /// Creates the recorder of the module `moduleName`, whose source is `source`, lexed as `tokens`, compiled
    /// against `globals`.
    public SymbolRecorder(SourceText source, List<Token> tokens, String moduleName, GlobalScope globals) {
        this.source = source;
        this.tokens = List.copyOf(tokens);
        this.moduleName = moduleName;
        this.globals = globals;
    }

    /// Returns the symbol whose name covers `offset`, or `null` if no recorded name does.
    public @Nullable SymbolInfo symbolAt(int offset) {
        var entry = symbols.floorEntry(offset);
        if (entry == null || offset >= entry.getValue().reference().endOffset()) {
            return null;
        }
        return entry.getValue();
    }

    /// Returns what completes the name being written at `offset` (milestone 9 design 6.2), where the source's
    /// syntax tree is `tree`, as `Completions` lists it.
    public List<SymbolInfo> completionsAt(int offset, SyntaxNode tree) {
        return new Completions(this, tree).at(offset);
    }

    /// Returns the receiver of the member access whose name starts at `offset`, or `null` if none does.
    @Nullable
    Receiver receiverAt(int offset) {
        return receivers.get(offset);
    }

    /// Returns the names the module declares, in the order they are declared.
    List<Declared> declarations() {
        return List.copyOf(declarations);
    }

    /// Returns the source the names are in.
    SourceText source() {
        return source;
    }

    /// Returns the definitions the module is compiled against.
    GlobalScope globals() {
        return globals;
    }

    /// Returns the name of the module.
    String moduleName() {
        return moduleName;
    }

    /// Returns the tokens of the source.
    List<Token> tokens() {
        return tokens;
    }

    /// Returns the span of the last token in `span` whose text is the last segment of `name`, the span of a name
    /// that a binder knows only within a larger construct: a type through its module, a pattern's path.
    SourceSpan nameIn(SourceSpan span, String name) {
        var lastSegment = name.substring(name.lastIndexOf('.') + 1);
        return NameSpans.lastIn(tokens, span, lastSegment);
    }

    /// Returns the span of the first token in `span` whose text is `name`: the name of a type as written, before
    /// its type arguments, whose span covers them.
    SourceSpan firstNameIn(SourceSpan span, String name) {
        return NameSpans.firstIn(tokens, span, name);
    }

    /// Records that the name at `span` refers to `symbol`.
    void symbol(SourceSpan span, Symbol symbol) {
        var info = infoOf(symbol, span);
        if (info != null) {
            symbols.putIfAbsent(span.start(), info);
        }
    }

    /// Records that the name at `span` declares `symbol`, and that completion offers it: everywhere for a name of
    /// the module's top level or of an import (`moduleLevel`), and from its declaration to the end of the
    /// construct that declares it for any other.
    void declaration(SourceSpan span, Symbol symbol, boolean moduleLevel) {
        var info = infoOf(symbol, span);
        if (info != null) {
            symbols.putIfAbsent(span.start(), info);
            declarations.add(new Declared(info, moduleLevel));
        }
    }

    /// Records that the name at `span` refers to `field` of `owner`, of its variant `variant` if not `null`.
    void field(SourceSpan span, FieldSymbol field, TypeSymbol owner, @Nullable VariantSymbol variant) {
        add(span, fieldInfo(field, owner, variant, span));
    }

    /// Returns the description of `field` of `owner`, of its variant `variant` if not `null`, named at `span`.
    SymbolInfo fieldInfo(FieldSymbol field, TypeSymbol owner, @Nullable VariantSymbol variant, SourceSpan span) {
        var key = variant == null ? owner.name() : ModuleInterface.memberKey(owner.name(), variant.name());
        return new SymbolInfo(
                field.name(),
                SymbolInfo.Kind.FIELD,
                field.type().displayName(),
                source.locationOf(span),
                definitionIn(owner, field.span(), ModuleInterface.memberKey(key, field.name())),
                moduleOf(owner));
    }

    /// Records that the name at `span` refers to `variant` of `owner`.
    void variant(SourceSpan span, VariantSymbol variant, SumTypeSymbol owner) {
        add(span, variantInfo(variant, owner, span));
    }

    /// Returns the description of `variant` of `owner`, named at `span`.
    SymbolInfo variantInfo(VariantSymbol variant, SumTypeSymbol owner, SourceSpan span) {
        return new SymbolInfo(
                variant.name(),
                SymbolInfo.Kind.VARIANT,
                owner.displayName(),
                source.locationOf(span),
                definitionIn(owner, variant.span(), ModuleInterface.memberKey(owner.name(), variant.name())),
                moduleOf(owner));
    }

    /// Records that the name at `span`, the last segment of `path`, refers to the global definition `definition`.
    void global(SourceSpan span, String path, DefinitionRecord definition) {
        var info = globalInfo(path, definition, span);
        if (info != null) {
            add(span, info);
        }
    }

    /// Returns the description of the global definition `definition` at `path`, named at `span`, or `null` for a
    /// publication, which is bound through its symbol.
    @Nullable
    SymbolInfo globalInfo(String path, DefinitionRecord definition, SourceSpan span) {
        var reference = source.locationOf(span);
        return switch (definition.signature()) {
            case VariableSignature variable ->
                hostInfo(path, SymbolInfo.Kind.GLOBAL_VARIABLE, variable.type().displayName(), reference);
            case ConstantSignature constant ->
                hostInfo(path, SymbolInfo.Kind.CONSTANT, constant.type().displayName(), reference);
            case FunctionSignature function ->
                hostInfo(
                        path,
                        SymbolInfo.Kind.HOST_FUNCTION,
                        new FunctionType(function.parameterTypes(), function.returnType()).displayName(),
                        reference);
            case HostArraySignature hostArray ->
                hostInfo(path, SymbolInfo.Kind.HOST_ARRAY, hostArray.type().displayName(), reference);
            case ClassSignature(var declaredClass) -> javaClassInfo(declaredClass, span);
            case StructSignature(var struct) -> hostInfo(path, SymbolInfo.Kind.STRUCT, struct.displayName(), reference);
            default -> null;
        };
    }

    private static SymbolInfo hostInfo(String path, SymbolInfo.Kind kind, String type, SourceLocation reference) {
        return new SymbolInfo(path, kind, type, reference, null, null);
    }

    /// Records that the name at `span` refers to the declared Java class `declaredClass`.
    void javaClass(SourceSpan span, DeclaredClass declaredClass) {
        add(span, javaClassInfo(declaredClass, span));
    }

    SymbolInfo javaClassInfo(DeclaredClass declaredClass, SourceSpan span) {
        var name = declaredClass.scriptName();
        return new SymbolInfo(name, SymbolInfo.Kind.JAVA_CLASS, name, source.locationOf(span), null, null);
    }

    /// Records that the name at `span` refers to `member`, a field or a method of a declared Java class.
    void javaMember(SourceSpan span, JavaMember member) {
        add(span, javaMemberInfo(member, span));
    }

    /// Returns the description of `member`, a field or a method of a declared Java class, named at `span`.
    SymbolInfo javaMemberInfo(JavaMember member, SourceSpan span) {
        var type = switch (member) {
            case JavaField field -> JavaTypes.resultType(field.type());
            case JavaMethod method -> {
                var parameterTypes = new ArrayList<Type>();
                for (var parameter : method.parameters()) {
                    parameterTypes.add(JavaTypes.parameterType(parameter));
                }
                yield new FunctionType(parameterTypes, JavaTypes.callType(method));
            }
        };
        return new SymbolInfo(
                member.name(), SymbolInfo.Kind.JAVA_MEMBER, type.displayName(), source.locationOf(span), null, null);
    }

    /// Records that the name at `span` refers to the event `event`.
    void event(SourceSpan span, EventSignature event) {
        add(span, eventInfo(event, span));
    }

    /// Returns the description of `event`, named at `span`.
    SymbolInfo eventInfo(EventSignature event, SourceSpan span) {
        var type = new FunctionType(event.parameterTypes(), BuiltinType.UNIT);
        return new SymbolInfo(
                EventBinder.NAMESPACE + "." + event.path(),
                SymbolInfo.Kind.EVENT,
                type.displayName(),
                source.locationOf(span),
                null,
                null);
    }

    /// Records that the name at `span` is `name`, of the type written `type`, which the language defines.
    void builtin(SourceSpan span, String name, String type) {
        add(span, builtinInfo(name, type, span));
    }

    /// Records that the name at `span` is the global namespace `path`.
    void namespace(SourceSpan span, String path) {
        add(span, namespaceInfo(path, span));
    }

    /// Returns the description of the global namespace `path`, named at `span`.
    SymbolInfo namespaceInfo(String path, SourceSpan span) {
        return new SymbolInfo(path, SymbolInfo.Kind.NAMESPACE, path, source.locationOf(span), null, null);
    }
    /// Returns the description of `name`, of the type written `type`, which the language defines, named at `span`.
    SymbolInfo builtinInfo(String name, String type, SourceSpan span) {
        return new SymbolInfo(name, SymbolInfo.Kind.BUILTIN, type, source.locationOf(span), null, null);
    }

    /// Records that the member access whose name is at `span` has the receiver `receiver`.
    void members(SourceSpan span, Receiver receiver) {
        receivers.putIfAbsent(span.start(), receiver);
    }

    private void add(SourceSpan span, SymbolInfo info) {
        symbols.putIfAbsent(span.start(), info);
    }

    /// Returns the description of `symbol`, named at `span`, or `null` for a symbol that stands for nothing: a
    /// hidden local, or what a reported import binds.
    @Nullable
    SymbolInfo infoOf(Symbol symbol, SourceSpan span) {
        var reference = source.locationOf(span);
        return switch (symbol) {
            case LocalVariable local -> localInfo(local, reference);
            case FunctionSymbol function -> functionInfo(function, reference);
            case ConstantSymbol constant -> constantInfo(constant, reference);
            case ModuleVariableSymbol variable -> {
                var exporter = variable.importedFrom();
                yield new SymbolInfo(
                        variable.name(),
                        SymbolInfo.Kind.MODULE_VARIABLE,
                        variable.type().displayName(),
                        reference,
                        exporter == null
                                ? here(NameSpans.firstIn(tokens, variable.declarationSpan(), variable.name()))
                                : foreign(exporter, variable.name()),
                        exporter == null ? moduleName : exporter);
            }
            case TypeSymbol type ->
                new SymbolInfo(
                        type.name(),
                        type instanceof StructSymbol ? SymbolInfo.Kind.STRUCT : SymbolInfo.Kind.ENUM,
                        type.displayName(),
                        reference,
                        definitionIn(type, type.span(), type.name()),
                        moduleOf(type));
            case ModuleSymbol module -> moduleInfo(module, reference);
        };
    }

    private @Nullable SymbolInfo localInfo(LocalVariable local, SourceLocation reference) {
        if (local.isHidden()) {
            return null;
        }
        var kind =
                local.kind() == LocalVariable.LocalKind.PARAMETER ? SymbolInfo.Kind.PARAMETER : SymbolInfo.Kind.LOCAL;
        return new SymbolInfo(
                local.name(), kind, local.type().displayName(), reference, here(local.declarationSpan()), null);
    }

    private SymbolInfo functionInfo(FunctionSymbol function, SourceLocation reference) {
        var owner = function.owner();
        var module = function.module();
        SourceLocation definition = null;
        if (module != null && module.equals(moduleName)) {
            definition = here(function.nameSpan());
        } else if (module != null) {
            var key = owner == null ? function.name() : ModuleInterface.memberKey(owner.name(), function.name());
            definition = foreign(module, key);
        }
        var type = new FunctionType(function.parameterTypes(), function.returnType()).displayName();
        return new SymbolInfo(
                OverloadableOperator.displayNameOf(function.name()),
                owner == null ? SymbolInfo.Kind.FUNCTION : SymbolInfo.Kind.METHOD,
                function.coroutine() ? COROUTINE_PREFIX + type : type,
                reference,
                definition,
                module);
    }

    private @Nullable SymbolInfo constantInfo(ConstantSymbol constant, SourceLocation reference) {
        if (constant.isErroneousImport()) {
            return null;
        }
        var exporter = constant.importedFrom();
        return new SymbolInfo(
                constant.name(),
                SymbolInfo.Kind.CONSTANT,
                constant.type().displayName(),
                reference,
                exporter == null
                        ? here(NameSpans.firstIn(tokens, constant.declarationSpan(), constant.name()))
                        : foreign(exporter, constant.name()),
                exporter == null ? moduleName : exporter);
    }

    private @Nullable SymbolInfo moduleInfo(ModuleSymbol module, SourceLocation reference) {
        var imported = module.moduleInterface();
        if (imported == null) {
            return null;
        }
        // A module is declared by its whole source: its definition is where that source starts.
        var start = new SourceLocation(imported.sourceName(), 1, 1, 0, 0);
        return new SymbolInfo(
                module.name(), SymbolInfo.Kind.MODULE, module.moduleName(), reference, start, module.moduleName());
    }

    /// Returns where a member or a type of `owner` is declared: at `span` in this source for a type of the module,
    /// at `key` in its module's interface for a type of another module, nowhere for a built-in or engine type.
    private @Nullable SourceLocation definitionIn(TypeSymbol owner, SourceSpan span, String key) {
        if (!(owner.origin() instanceof TypeOrigin.ModuleOrigin(var declaring))) {
            return null;
        }
        return declaring.equals(moduleName) ? here(span) : foreign(declaring, key);
    }

    private static @Nullable String moduleOf(TypeSymbol type) {
        return type.origin() instanceof TypeOrigin.ModuleOrigin(var declaring) ? declaring : null;
    }

    private SourceLocation here(SourceSpan span) {
        return source.locationOf(span);
    }

    /// Returns where the definition `key` of the installed module `module` is declared, or `null` if the
    /// definitions the module is compiled against locate none.
    private @Nullable SourceLocation foreign(String module, String key) {
        var moduleInterface = globals.moduleInterface(module);
        return moduleInterface == null ? null : moduleInterface.location(key);
    }

    /// A name the module declares, which completion offers.
    ///
    /// @param info its description, at its declaration
    /// @param moduleLevel whether it is a name of the module's top level or of an import, visible everywhere
    record Declared(SymbolInfo info, boolean moduleLevel) {}

    /// What a member access's members are looked up in, which completion lists after its `.`.
    sealed interface Receiver {

        /// A value of `type`: its fields and methods, or its built-in members.
        record OfValue(Type type) implements Receiver {}

        /// A sum type named as the receiver: its variants.
        record OfSumType(SumTypeSymbol type) implements Receiver {}

        /// An imported module: its exports.
        record OfModule(ModuleInterface moduleInterface) implements Receiver {}

        /// A namespace of the global scope, at `path`: its definitions and namespaces.
        record OfNamespace(String path) implements Receiver {}

        /// `events`, or a namespace of events or an event under it, at `path` after `events` (empty for `events`
        /// itself): its events and namespaces, or an event's `raise` and `subscribe`.
        record OfEvents(String path) implements Receiver {}

        /// A declared Java class named as the receiver: its static fields and methods.
        record OfClass(DeclaredClass declaredClass) implements Receiver {}

        /// A predeclared type or namespace named as the receiver (`math`, `i32`, `List`): its constants and
        /// functions.
        record OfPredeclared(String name) implements Receiver {}
    }
}
