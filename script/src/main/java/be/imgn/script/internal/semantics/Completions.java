package be.imgn.script.internal.semantics;

import be.imgn.script.SymbolInfo;
import be.imgn.script.SyntaxNode;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.semantics.SymbolRecorder.Receiver;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.syntax.TokenKind;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// Lists what an editor offers to complete at a position of a module (milestone 9 design 6.2), from what the
/// binders recorded while they checked it.
///
/// After `receiver.`, it lists the members of the receiver: a value's fields and methods, a sum type's variants, a
/// module's exports, a namespace's definitions, a Java class's static members, a predeclared type's or namespace's
/// constants and functions. The member's name must be written, if only in part: a source that stops at the `.`
/// does not parse as a member access, so an editor completes `receiver.` by analysing it with a placeholder name
/// after the `.`. Anywhere else, it lists the names visible there: the locals declared before it in the constructs
/// around it, the module's own declarations and imports, the global scope's top-level definitions and namespaces,
/// and the predeclared names, a name hiding those of the same name after it in that order.
final class Completions {

    /// The constructs whose locals are visible only inside them.
    private static final Set<SyntaxNode.Kind> SCOPE_KINDS = EnumSet.of(
            SyntaxNode.Kind.BLOCK,
            SyntaxNode.Kind.MATCH_ARM,
            SyntaxNode.Kind.IF_ARM,
            SyntaxNode.Kind.LAMBDA,
            SyntaxNode.Kind.FUNCTION_DECLARATION,
            SyntaxNode.Kind.OPERATOR_DECLARATION,
            SyntaxNode.Kind.EVENT_HANDLER,
            SyntaxNode.Kind.FOR_STATEMENT,
            SyntaxNode.Kind.WHILE_STATEMENT);

    private static final String FILLED = "filled";

    private final SymbolRecorder symbols;

    /// The spans of the constructs whose locals are visible only inside them, in no particular order.
    private final List<SourceSpan> scopes;

    Completions(SymbolRecorder symbols, SyntaxNode tree) {
        this.symbols = symbols;
        this.scopes = scopesIn(tree);
    }

    /// Returns what completes the name being written at `offset`, each with the name being written as its
    /// reference (an empty one at `offset` when none is).
    List<SymbolInfo> at(int offset) {
        var tokens = symbols.tokens();
        var index = identifierIndexAt(tokens, offset);
        var reference =
                index < 0 ? SourceSpan.emptyAt(offset) : tokens.get(index).span();
        if (index > 0 && tokens.get(index - 1).kind() == TokenKind.DOT) {
            var receiver = symbols.receiverAt(reference.start());
            return receiver == null ? List.of() : membersOf(receiver, reference);
        }
        if (index < 0 && offset > 0 && tokenEndingAt(tokens, offset) == TokenKind.DOT) {
            return List.of();
        }
        return visibleAt(reference);
    }

    /// Returns the index of the identifier that `offset` is in or at the end of, or `-1` if there is none.
    private static int identifierIndexAt(List<Token> tokens, int offset) {
        for (var index = 0; index < tokens.size(); index++) {
            var span = tokens.get(index).span();
            if (span.start() >= offset) {
                return -1;
            }
            if (offset <= span.end() && isName(tokens.get(index))) {
                return index;
            }
        }
        return -1;
    }

    private static boolean isName(Token token) {
        return token.kind() == TokenKind.IDENTIFIER;
    }

    private static @Nullable TokenKind tokenEndingAt(List<Token> tokens, int offset) {
        for (var token : tokens) {
            if (token.span().end() == offset && token.span().start() < offset) {
                return token.kind();
            }
        }
        return null;
    }

    private List<SymbolInfo> visibleAt(SourceSpan reference) {
        var byName = new LinkedHashMap<String, SymbolInfo>();
        addLocals(reference, byName);
        for (var declared : symbols.declarations()) {
            if (declared.moduleLevel()) {
                add(byName, withReference(declared.info(), reference));
            }
        }
        addGlobals(reference, byName);
        var builtInRandom = symbols.globals().builtInRandom();
        for (var name : PredeclaredNames.names().stream()
                .filter(name -> builtInRandom || !name.name().equals(PredeclaredNames.RANDOM))
                .sorted(Comparator.comparing(PredeclaredNames.PredeclaredName::name))
                .toList()) {
            add(byName, symbols.builtinInfo(name.name(), PredeclaredNames.editorTypeOf(name), reference));
        }
        return List.copyOf(byName.values());
    }

    /// Adds the locals visible at `reference`, the innermost first: those declared before it in a construct around
    /// it.
    private void addLocals(SourceSpan reference, Map<String, SymbolInfo> byName) {
        var locals = new ArrayList<SymbolInfo>();
        for (var declared : symbols.declarations()) {
            var declaration = declared.info().reference().startOffset();
            if (!declared.moduleLevel() && declaration < reference.start() && isVisibleAt(declaration, reference)) {
                locals.add(declared.info());
            }
        }
        locals.sort(
                Comparator.comparingInt((SymbolInfo info) -> info.reference().startOffset())
                        .reversed());
        for (var local : locals) {
            add(byName, withReference(local, reference));
        }
    }

    /// Returns whether a local declared at `declaration` is visible at `reference`: whether the innermost construct
    /// around its declaration is around `reference` too.
    private boolean isVisibleAt(int declaration, SourceSpan reference) {
        SourceSpan innermost = null;
        for (var scope : scopes) {
            if (scope.start() <= declaration
                    && declaration < scope.end()
                    && (innermost == null || scope.end() - scope.start() < innermost.end() - innermost.start())) {
                innermost = scope;
            }
        }
        return innermost == null || (innermost.start() <= reference.start() && reference.end() <= innermost.end());
    }

    private void addGlobals(SourceSpan reference, Map<String, SymbolInfo> byName) {
        var namespaces = new TreeSet<String>();
        var definitions = new ArrayList<SymbolInfo>();
        for (var definition : symbols.globals().definitions()) {
            var path = definition.path();
            var dot = path.indexOf('.');
            if (dot >= 0) {
                namespaces.add(path.substring(0, dot));
                continue;
            }
            var info = definitionInfo(definition, reference);
            if (info != null) {
                definitions.add(info);
            }
        }
        definitions.sort(Comparator.comparing(SymbolInfo::name));
        for (var definition : definitions) {
            add(byName, definition);
        }
        for (var namespace : namespaces) {
            add(byName, symbols.namespaceInfo(namespace, reference));
        }
    }

    /// Returns the description of the global definition `definition`, named at `reference`: a host's, or a
    /// module's publication.
    private @Nullable SymbolInfo definitionInfo(DefinitionRecord definition, SourceSpan reference) {
        var owner = definition.module();
        var path = definition.path();
        Symbol published = switch (definition.signature()) {
            case ScriptFunctionSignature function
            when owner != null ->
                FunctionSymbol.published(path, function.parameterTypes(), function.returnType(), owner);
            case PublishedSignature(var export) when owner != null -> ModuleImports.symbolOf(owner, export);
            default -> null;
        };
        return published == null
                ? symbols.globalInfo(path, definition, reference)
                : symbols.infoOf(published, reference);
    }

    private List<SymbolInfo> membersOf(Receiver receiver, SourceSpan reference) {
        var members = switch (receiver) {
            case Receiver.OfValue(var type) -> membersOfValue(type, reference);
            case Receiver.OfSumType(var sum) -> variantsOf(sum, reference);
            case Receiver.OfModule(var moduleInterface) -> exportsOf(moduleInterface, reference);
            case Receiver.OfNamespace(var path) -> namespaceMembersOf(path, reference);
            case Receiver.OfEvents(var path) -> eventMembersOf(path, reference);
            case Receiver.OfClass(var declaredClass) -> javaMembersOf(declaredClass, true, reference);
            case Receiver.OfPredeclared(var name) -> predeclaredMembersOf(name, reference);
        };
        return List.copyOf(members);
    }

    private List<SymbolInfo> membersOfValue(Type type, SourceSpan reference) {
        var members = new ArrayList<SymbolInfo>();
        addDeclaredMembers(type, reference, members);
        addBuiltinMembers(type, reference, members);
        if (NullableType.nonNullBase(type) instanceof JavaClassType(var declaredClass)) {
            members.addAll(javaMembersOf(declaredClass, false, reference));
        }
        return members;
    }

    /// Adds the fields and the methods of `type` if it is a struct or a sum type: those it declares, then those of
    /// a built-in struct.
    private void addDeclaredMembers(Type type, SourceSpan reference, List<SymbolInfo> members) {
        var declared = TypeSymbol.of(type);
        if (declared instanceof StructSymbol struct) {
            for (var field : struct.fields()) {
                members.add(symbols.fieldInfo(field, struct, null, reference));
            }
        }
        if (declared != null) {
            for (var method : declared.methods()) {
                addIfPresent(members, symbols.infoOf(method, reference));
            }
        }
        for (var name : VectorOperators.methodNamesOf(type)) {
            var method = VectorOperators.method(type, name);
            if (method != null) {
                var methodType = new FunctionType(method.parameterTypes(), method.resultType());
                members.add(symbols.builtinInfo(name, methodType.displayName(), reference));
            }
        }
    }

    /// Adds the members the language gives values of `type`: those of a collection, of a `string` or an `f32`, of a
    /// subscription, or of a coroutine's handle.
    private void addBuiltinMembers(Type type, SourceSpan reference, List<SymbolInfo> members) {
        if (type instanceof CollectionType collection) {
            for (var member : CollectionMember.values()) {
                if (CollectionMember.lookup(collection, member.memberName()) == member) {
                    var memberType = CollectionBinder.memberTypeOf(member, collection);
                    members.add(symbols.builtinInfo(member.memberName(), memberType, reference));
                }
            }
        }
        for (var member : BuiltinTable.membersOf(type)) {
            members.add(symbols.builtinInfo(member.name(), MemberResolver.editorTypeOf(member), reference));
        }
        if (type == SubscriptionType.SUBSCRIPTION) {
            var cancel = BoundExpression.SubscriptionMember.CANCEL.methodName();
            var cancelType = new FunctionType(List.of(), BuiltinType.UNIT);
            members.add(symbols.builtinInfo(cancel, cancelType.displayName(), reference));
        }
        if (type == CoroutineType.COROUTINE) {
            var done = BoundExpression.CoroutineMember.DONE.memberName();
            members.add(symbols.builtinInfo(done, BuiltinType.BOOL.displayName(), reference));
            var cancel = BoundExpression.CoroutineMember.CANCEL.memberName();
            var cancelType = new FunctionType(List.of(), BuiltinType.UNIT);
            members.add(symbols.builtinInfo(cancel, cancelType.displayName(), reference));
        }
    }

    private List<SymbolInfo> variantsOf(SumTypeSymbol sum, SourceSpan reference) {
        var variants = new ArrayList<SymbolInfo>();
        for (var variant : sum.variants()) {
            variants.add(symbols.variantInfo(variant, sum, reference));
        }
        return variants;
    }

    private List<SymbolInfo> exportsOf(ModuleInterface moduleInterface, SourceSpan reference) {
        var exports = new ArrayList<SymbolInfo>();
        for (var export : moduleInterface.exports()) {
            var symbol = ModuleImports.symbolOf(moduleInterface.moduleName(), export);
            addIfPresent(exports, symbols.infoOf(symbol, reference));
        }
        return exports;
    }

    /// Returns the definitions and the namespaces directly under the global namespace `path`, sorted by name.
    private List<SymbolInfo> namespaceMembersOf(String path, SourceSpan reference) {
        var prefix = path + ".";
        var members = new ArrayList<SymbolInfo>();
        var namespaces = new TreeSet<String>();
        for (var definition : symbols.globals().definitions()) {
            var childPath = definition.path();
            if (!childPath.startsWith(prefix)) {
                continue;
            }
            var dot = childPath.indexOf('.', prefix.length());
            if (dot >= 0) {
                namespaces.add(childPath.substring(0, dot));
                continue;
            }
            addIfPresent(members, symbols.globalInfo(childPath, definition, reference));
        }
        for (var namespace : namespaces) {
            members.add(symbols.namespaceInfo(namespace, reference));
        }
        members.sort(Comparator.comparing(Completions::lastSegmentOf));
        return members;
    }

    /// Returns `raise` and `subscribe` of the event at `path` after `events`, or the events and the namespaces of
    /// events directly under `path` (under `events` itself when it is empty), sorted by name.
    private List<SymbolInfo> eventMembersOf(String path, SourceSpan reference) {
        var events = symbols.globals().events();
        var event = path.isEmpty() ? null : events.lookup(path);
        var members = new ArrayList<SymbolInfo>();
        if (event != null) {
            var handlerType = new FunctionType(event.parameterTypes(), BuiltinType.UNIT);
            var subscribeType = new FunctionType(List.of(handlerType), SubscriptionType.SUBSCRIPTION);
            members.add(symbols.builtinInfo(EventBinder.RAISE, handlerType.displayName(), reference));
            members.add(symbols.builtinInfo(EventBinder.SUBSCRIBE, subscribeType.displayName(), reference));
            return members;
        }
        var prefix = path.isEmpty() ? "" : path + ".";
        var namespaces = new TreeSet<String>();
        for (var candidate : events.all()) {
            var childPath = candidate.path();
            if (!childPath.startsWith(prefix)) {
                continue;
            }
            var dot = childPath.indexOf('.', prefix.length());
            if (dot >= 0) {
                namespaces.add(childPath.substring(0, dot));
            } else {
                members.add(symbols.eventInfo(candidate, reference));
            }
        }
        for (var namespace : namespaces) {
            members.add(symbols.namespaceInfo(EventBinder.NAMESPACE + "." + namespace, reference));
        }
        members.sort(Comparator.comparing(Completions::lastSegmentOf));
        return members;
    }

    /// Returns the fields and the methods of `declaredClass`, static ones or instance ones as `statics` says, one
    /// per name.
    private List<SymbolInfo> javaMembersOf(DeclaredClass declaredClass, boolean statics, SourceSpan reference) {
        var model = symbols.globals().javaClasses().model(declaredClass);
        var members = new ArrayList<SymbolInfo>();
        for (JavaField field : model.fields().values()) {
            if (field.isStatic() == statics) {
                members.add(symbols.javaMemberInfo(field, reference));
            }
        }
        for (var overloads : model.methods().values()) {
            var first = overloads.stream()
                    .filter(method -> method.isStatic() == statics)
                    .findFirst();
            first.ifPresent(method -> members.add(symbols.javaMemberInfo(method, reference)));
        }
        members.sort(Comparator.comparing(SymbolInfo::name));
        return members;
    }

    /// Returns the constants and the functions of the predeclared type or namespace `name`, sorted by name.
    private List<SymbolInfo> predeclaredMembersOf(String name, SourceSpan reference) {
        var members = new ArrayList<SymbolInfo>();
        for (var constant : BuiltinTable.constantNamesOf(name)) {
            var type = BuiltinTable.constantType(BuiltinTable.constant(name, constant));
            members.add(symbols.builtinInfo(name + "." + constant, type.displayName(), reference));
        }
        for (var function : BuiltinTable.namespaceFunctionNamesOf(name)) {
            var form = BuiltinTable.namespaceFunction(name, function).getFirst();
            members.add(symbols.builtinInfo(name + "." + function, MemberResolver.editorTypeOf(form), reference));
        }
        if (name.equals(CollectionBinder.ARRAY) || name.equals(CollectionBinder.LIST)) {
            var type = "fn(i32, T) -> " + name + "<T>";
            members.add(symbols.builtinInfo(name + "." + FILLED, type, reference));
        }
        if (name.equals(BuiltinStructs.QUAT.name())) {
            var method = VectorOperators.fromAxisAngle();
            var type = new FunctionType(method.parameterTypes(), method.resultType());
            members.add(
                    symbols.builtinInfo(name + "." + VectorOperators.FROM_AXIS_ANGLE, type.displayName(), reference));
        }
        members.sort(Comparator.comparing(Completions::lastSegmentOf));
        return members;
    }

    private static String lastSegmentOf(SymbolInfo info) {
        var name = info.name();
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private static void add(Map<String, SymbolInfo> byName, SymbolInfo info) {
        byName.putIfAbsent(info.name(), info);
    }

    private static void addIfPresent(List<SymbolInfo> infos, @Nullable SymbolInfo info) {
        if (info != null) {
            infos.add(info);
        }
    }

    private SymbolInfo withReference(SymbolInfo info, SourceSpan reference) {
        return new SymbolInfo(
                info.name(),
                info.kind(),
                info.type(),
                symbols.source().locationOf(reference),
                info.definition().orElse(null),
                info.module().orElse(null));
    }

    /// Returns the spans of the constructs of `tree` whose locals are visible only inside them.
    private static List<SourceSpan> scopesIn(SyntaxNode tree) {
        var scopes = new ArrayList<SourceSpan>();
        var pending = new ArrayDeque<SyntaxNode>();
        pending.push(tree);
        while (!pending.isEmpty()) {
            var node = pending.pop();
            if (SCOPE_KINDS.contains(node.kind())) {
                var location = node.location();
                scopes.add(new SourceSpan(location.startOffset(), location.endOffset()));
            }
            node.children().forEach(pending::push);
        }
        return scopes;
    }
}
