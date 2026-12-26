package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.patterns.PatternAnalysis;
import be.imgn.script.internal.patterns.PatternResults;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.PredeclaredNames.PredeclaredName;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.EngineEvents;
import be.imgn.script.internal.vm.EventSignature;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.RestrictedScope;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The state the statement and expression binders share while they check one module: the diagnostics, the current
/// scope, whether the code being bound can be reached, the enclosing loops, the constant folder, and the global scope
/// with the definitions resolved in it.
final class BindingContext {

    private final DiagnosticBag diagnostics;
    private final GlobalScope globals;

    /// The global definitions resolved so far, by path, with the start of their first use in the source. The binders
    /// do not visit the source in order (constants first, function bodies last), so the order of the dependencies,
    /// source order (design 4.2), comes from the positions.
    private final Map<String, FirstUse> dependencies = new HashMap<>();

    private final TypeResolver types;

    /// The names the module's imports bind (milestone 6 design 6.2).
    private final ModuleImports imports;

    /// The definitions modules published into the global scope that the module or snippet uses (milestone 6
    /// design 7.2).
    private final PublishedNames publishedNames;

    /// The layouts of the types of this compilation (milestone 4 design 7.1).
    private final Layouts layouts = new Layouts();

    private final ConstantFolder folder = new ConstantFolder(layouts);
    private Deque<EnclosingLoop> loops = new ArrayDeque<>();
    /// The scope of the module's own top-level names, inside the scope of the engine's struct types.
    private final Scope moduleScope;

    private Scope scope;
    private boolean reachable = true;
    private @Nullable FunctionSymbol currentFunction;

    /// The captures of the lambdas whose bodies are being bound, innermost first (milestone 6 design 1.3).
    private Deque<LambdaCaptures> lambdas = new ArrayDeque<>();

    /// Every lambda of the module, in the order their bodies were completed.
    private final List<LambdaSymbol> boundLambdas = new ArrayList<>();

    /// The syntax of every lambda in [#boundLambdas], by identity: looked up only, never iterated.
    private final Set<Expression.Lambda> boundSyntax = Collections.newSetFromMap(new IdentityHashMap<>());

    /// While top-level constants are folded: the names of the module variables, which are declared afterwards.
    private Set<String> undeclaredModuleVariables = Set.of();

    /// Whether a field's default is being bound: like a function, it may use a top-level constant declared after
    /// it (milestone 4 design 1.8).
    private boolean bindingFieldDefault;

    /// Whether a constant's initialiser named one of [#undeclaredModuleVariables] since it was last checked.
    private boolean undeclaredModuleVariableNamed;

    /// How many blocks and `if`s used as values enclose the code being bound; a `break` or `continue` may not leave
    /// one (design 5.4).
    private int valueDepth;

    /// Whether E0289 is reported (milestone 5 plan refinement 6).
    private final boolean aliasWriteCheck;

    /// Whether the code being bound is a snippet's (milestone 6 design 6.8).
    private boolean inSnippet;

    /// The place each `for var` alias of the code being bound is the element of. Only looked up, never
    /// iterated.
    private final IdentityHashMap<LocalVariable, ElementPlace> aliasPlaces = new IdentityHashMap<>();

    /// The names of the module's own top-level `let` and `const` declarations that it does not export, whose uses
    /// [#recordName(String, SourceSpan)] notes for W0009.
    private Set<String> watchedNames = Set.of();

    /// The symbols of [#watchedNames] that a name resolved to so far, local or not. Only looked up, never iterated.
    private final Set<Symbol> usedSymbols = Collections.newSetFromMap(new IdentityHashMap<>());

    /// Where each name resolved and each declaration go for an editor (milestone 9 design 6.2); `null` when
    /// compiling, which costs a binder one test of it per name.
    private final @Nullable SymbolRecorder symbols;

    BindingContext(DiagnosticBag diagnostics, GlobalScope globals) {
        this(diagnostics, globals, ScriptStacks.SNIPPET_NAME, true);
    }

    /// Creates the context of binding the module or snippet `moduleName` ([ScriptStacks#SNIPPET_NAME] for a
    /// snippet) against `globals`.
    BindingContext(DiagnosticBag diagnostics, GlobalScope globals, String moduleName, boolean aliasWriteCheck) {
        this(diagnostics, globals, moduleName, aliasWriteCheck, null);
    }

    /// Creates the context of binding the module `moduleName` against `globals`, reporting each name it resolves
    /// and each declaration to `symbols` if not `null` (milestone 9 design 6.2).
    BindingContext(
            DiagnosticBag diagnostics,
            GlobalScope globals,
            String moduleName,
            boolean aliasWriteCheck,
            @Nullable SymbolRecorder symbols) {
        this.symbols = symbols;
        this.diagnostics = diagnostics;
        this.aliasWriteCheck = aliasWriteCheck;
        this.globals = globals;
        // The engine struct types are types of every module and snippet (milestone 4 design 8.1), in a scope around
        // the module's, so that a type of the module hides one of the same name.
        // Around them, the definitions modules published into the global scope (milestone 6 design 7.2), which
        // every name of the module or snippet hides.
        this.publishedNames = new PublishedNames(globals);
        var engineScope = Scope.over(publishedNames);
        // A struct the engine's declaration rules hide from the module is not one of its types (design 5.8).
        for (var struct : globals.javaClasses().structRecords().engineStructs()) {
            if (globals.lookup(struct.name()) != null) {
                engineScope.declare(struct);
            }
        }
        // The imported names are found after the module's own and before the global scope (milestone 6 design
        // 6.3); they hide the engine's struct types too.
        this.imports = new ModuleImports(diagnostics, globals, moduleName, engineScope, symbols);
        this.types = new TypeResolver(diagnostics, globals, imports, publishedNames, symbols);
        this.moduleScope = new Scope(imports.scope());
        this.scope = moduleScope;
        // The built-in structs are types of every module and snippet, found where a module's own types are
        // (milestone 4 design 6.1).
        for (var struct : BuiltinStructs.all()) {
            scope.declare(struct);
        }
    }

    /// Returns the fingerprint of each publication of another module the code bound uses, in the order of first
    /// use (milestone 6 design 6.5, 7.2).
    List<DefinitionFingerprint> publicationUses() {
        return publishedNames.uses(this::resolvesTo);
    }

    /// Returns whether the path of `use` still names its symbol at the top level of the module bound: a name the
    /// module or an import declares hides it.
    private boolean resolvesTo(PublishedNames.Use use) {
        return moduleScope.lookup(use.fingerprint().key()) == use.symbol();
    }

    /// Reports `name`, written at `span`, as unknown with `code` (E0201 or E0229), or, when a module of the batch
    /// being compiled publishes its first segment but this module does not import it, with E0310 (milestone 6
    /// design 6.4), whose fix is that import.
    void reportUnknown(DiagnosticCode code, SourceSpan span, String name) {
        var dot = name.indexOf('.');
        var first = dot < 0 ? name : name.substring(0, dot);
        var publisher = globals.unorderedPublisher(first);
        if (publisher == null) {
            report(code, span, name);
        } else {
            report(DiagnosticCode.PUBLISHED_IN_BATCH, span, first, publisher, publisher);
        }
    }

    /// Returns whether the predeclared name `name` exists on the engine compiled for: every one but `random` on an
    /// engine without the built-in random generator, whose name stays reserved.
    boolean isAvailable(PredeclaredName name) {
        return globals.builtInRandom() || !name.name().equals(PredeclaredNames.RANDOM);
    }

    /// Returns whether the clock of the engine compiled for counts ticks, so that `wait n ticks;` is allowed.
    boolean clockInTicks() {
        return globals.ticksPerSecond() > 0;
    }

    /// Returns whether the predeclared name `name`, written at `span`, does not exist on the engine compiled for,
    /// after reporting it (E0314).
    boolean reportedUnavailable(PredeclaredName name, SourceSpan span) {
        if (isAvailable(name)) {
            return false;
        }
        report(DiagnosticCode.BUILT_IN_RANDOM_UNAVAILABLE, span);
        return true;
    }

    /// Returns the names the module's imports bind.
    ModuleImports imports() {
        return imports;
    }

    /// Returns the export that `expression` names through an imported module (milestone 6 design 6.2): `m.x`,
    /// where `m` is a module an import binds and no local hides; an erroneous symbol after reporting that `m`
    /// exports no `x` (E0302); `null` if `expression` is not such a member.
    @Nullable
    Symbol exportNamedBy(Expression expression) {
        if (ExpressionBinder.withoutParentheses(expression) instanceof Expression.MemberAccess access
                && ExpressionBinder.withoutParentheses(access.receiver()) instanceof Expression.NameExpression name
                && scope.lookup(name.name()) instanceof ModuleSymbol module) {
            var export = imports.export(module, access.name(), access.nameSpan());
            recordSymbol(name.span(), module);
            recordSymbol(access.nameSpan(), export);
            recordModuleMembers(access.nameSpan(), module);
            return export;
        }
        return null;
    }

    /// Returns the struct or sum type `expression` names: a type of the module, or one imported by name or
    /// through its module; `null` if it names none.
    @Nullable
    TypeSymbol typeNamedBy(Expression expression) {
        var unwrapped = ExpressionBinder.withoutParentheses(expression);
        if (unwrapped instanceof Expression.NameExpression name) {
            if (scope.lookup(name.name()) instanceof TypeSymbol type) {
                recordSymbol(name.span(), type);
                return type;
            }
            return null;
        }
        return exportNamedBy(unwrapped) instanceof TypeSymbol type ? type : null;
    }

    /// Returns whether `type` is declared by another module than the one being bound.
    boolean isForeign(TypeSymbol type) {
        return imports.isForeign(type);
    }

    /// Returns the name of the module being bound, or [ScriptStacks#SNIPPET_NAME] for a snippet in the global scope;
    /// a snippet in a module's scope is bound under that module's name.
    String moduleName() {
        return imports.moduleName();
    }

    /// Returns whether E0289 is reported: always, except in a test of the borrow checker.
    boolean aliasWriteCheck() {
        return aliasWriteCheck;
    }

    /// Records that the code being bound is a snippet's, where a lambda is never scoped (milestone 6 design
    /// 6.8). In a context that has just checked a module, the snippet is bound in that module's top-level scope
    /// (milestone 9 design 5.2), and nothing the module's binding recorded is the snippet's: its global
    /// dependencies, its lambdas, the publications it used and whether its top-level code completes.
    void enterSnippet() {
        inSnippet = true;
        dependencies.clear();
        boundLambdas.clear();
        boundSyntax.clear();
        publishedNames.forgetUses();
        reachable = true;
    }

    /// Returns whether the code being bound is a snippet's.
    boolean inSnippet() {
        return inSnippet;
    }

    /// Returns whether the code being bound is a lambda's body.
    boolean inLambda() {
        return !lambdas.isEmpty();
    }

    /// Records that `alias` is the element of the `for var` loop over `place`, for the body of that loop.
    void bindAlias(LocalVariable alias, ElementPlace place) {
        aliasPlaces.put(alias, place);
    }

    /// Returns the place of the `for var` loop whose alias is `variable`, or `null` if `variable` is no alias
    /// of the code being bound.
    @Nullable
    ElementPlace placeOfAlias(LocalVariable variable) {
        return aliasPlaces.get(variable);
    }

    /// Returns the global definition of `path`, used at `span`, recording it as a dependency of the module unless the
    /// engine defines it (design 4.2: an engine's definitions cannot change), or `null` if there is none. An editor
    /// records the use too.
    @Nullable
    DefinitionRecord resolveGlobal(String path, SourceSpan span) {
        var definition = globals.lookup(path);
        if (definition != null && !definition.engineLevel()) {
            var use = new FirstUse(new Dependency(path, definition.signature()), span.start());
            dependencies.merge(path, use, (first, second) -> first.start() <= second.start() ? first : second);
        }
        if (definition != null) {
            recordGlobal(span, path, definition);
        } else if (symbols != null && globals.isNamespace(path)) {
            symbols.namespace(symbols.nameIn(span, path), path);
        }
        return definition;
    }

    /// Returns whether `path` is a definition or a namespace of the global scope, without recording a dependency.
    boolean isGlobalPath(String path) {
        return globals.lookup(path) != null || globals.isNamespace(path);
    }

    /// Returns the global definition of `path` without recording a dependency, or `null` if there is none: what a
    /// publication of the module at that path would conflict with (milestone 6 design 7.2), even one the engine's
    /// declaration rules hide from the module (design 5.8).
    @Nullable
    DefinitionRecord globalDefinitionAt(String path) {
        return unrestricted().lookup(path);
    }

    /// Returns the global scope without the engine's declaration rules (design 5.8).
    private GlobalScope unrestricted() {
        return globals instanceof RestrictedScope restricted ? restricted.unrestricted() : globals;
    }

    /// Returns whether `path` is a namespace of the global scope, even one the engine's declaration rules hide from
    /// the module: what a publication of the module at that path would conflict with.
    boolean isNamespaceForPublication(String path) {
        return unrestricted().isNamespace(path);
    }

    /// Returns the name of the module the host permits to replace the function at `path` (milestone 6 design 7.3),
    /// or `null` if it permits none.
    @Nullable
    String replacementPermission(String path) {
        return globals.replacementPermission(path);
    }

    /// Returns the name of another module of the batch being compiled that publishes `path` too, or `null`.
    @Nullable
    String otherPublisherInBatch(String path) {
        return globals.otherPublisherInBatch(path, moduleName());
    }

    /// Returns whether `path` is a namespace of the global scope.
    boolean isGlobalNamespace(String path) {
        return globals.isNamespace(path);
    }

    /// Returns whether `path` is a declared Java class of the global scope (milestone 3 design 1.4).
    boolean isGlobalClass(String path) {
        return globalClass(path) != null;
    }

    /// Returns the declared Java class whose script name is `path`, or `null` if `path` is not one.
    @Nullable
    DeclaredClass globalClass(String path) {
        var definition = globals.lookup(path);
        return definition != null && definition.signature() instanceof ClassSignature(var declaredClass)
                ? declaredClass
                : null;
    }

    /// Returns whether `path` is a constant of the global scope, without recording a dependency.
    boolean isGlobalConstant(String path) {
        var definition = globals.lookup(path);
        return definition != null && definition.signature() instanceof ConstantSignature;
    }

    /// Returns the events of the engine (milestone 6 design 9.1), reached through `events`.
    EngineEvents events() {
        return globals.events();
    }

    /// Returns the Java classes of the engine, with the members scripts can use (milestone 3 design 2).
    JavaClasses javaClasses() {
        return globals.javaClasses();
    }

    /// Returns whether `name` is looked up in the global scope: no local, constant, function or module variable of
    /// the module has that name (design 3.1), even one not declared yet.
    boolean reachesGlobalScope(String name) {
        return scope.lookup(name) == null && !undeclaredModuleVariables.contains(name);
    }

    /// Returns the global definitions resolved so far, in the order of their first use in the source.
    List<Dependency> dependencies() {
        var resolved = dependencies.values().stream()
                .sorted(Comparator.comparingInt(FirstUse::start))
                .map(FirstUse::dependency)
                .toList();
        if (!inSnippet) {
            return resolved;
        }
        // A snippet, in the global scope or a module's, which records no fingerprints of its own, depends on each
        // publication it uses as on a host
        // definition, but by the publication's fingerprint: a compiled snippet runs only where the path has the
        // definition it was compiled against, the layouts its signature reaches included, in any VM.
        var all = new ArrayList<>(resolved);
        all.addAll(publishedNames.dependencies(this::resolvesTo));
        return List.copyOf(all);
    }

    /// Returns whether `constant` is a constant of `enumClass`, a declared Java enum, that scripts can see: an enum
    /// constant that the class's declaration does not hide.
    boolean isVisibleEnumConstant(DeclaredClass enumClass, String constant) {
        var field = javaClasses().model(enumClass).field(constant);
        return field.isPresent() && field.get().isStatic() && isEnumConstant(enumClass.javaClass(), constant);
    }

    /// Returns the names of the constants of `enumClass`, a declared Java enum, that scripts can see and write, in
    /// declaration order. A constant whose name is not an identifier of the language or is a keyword cannot be
    /// written in a pattern, so it counts as hidden: a `match` needs a catch-all for it, and never asks for a case
    /// no script could write (milestone 4 design 4.6). It reads the declared fields, which does not initialise the
    /// class.
    List<String> visibleEnumConstants(DeclaredClass enumClass) {
        var constants = new ArrayList<String>();
        for (var field : enumClass.javaClass().getDeclaredFields()) {
            var name = field.getName();
            if (field.isEnumConstant()
                    && Lexer.isIdentifier(name)
                    && !Lexer.isKeyword(name)
                    && isVisibleEnumConstant(enumClass, name)) {
                constants.add(name);
            }
        }
        return constants;
    }

    /// Returns whether `javaClass` declares the enum constant `name`. It reads the declared fields, which does not
    /// initialise the class.
    private static boolean isEnumConstant(Class<?> javaClass, String name) {
        for (var field : javaClass.getDeclaredFields()) {
            if (field.isEnumConstant() && field.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /// Analyses the patterns of every `match` and `if let` of `roots`, the statements of a module or snippet
    /// (milestone 4 design 4.6), reporting their problems, and returns the results.
    PatternResults analysePatterns(List<BoundStatement> roots) {
        return PatternAnalysis.analyse(roots, this::visibleEnumConstants, javaClasses(), diagnostics);
    }

    void report(DiagnosticCode code, SourceSpan span, Object... arguments) {
        diagnostics.report(code, span, arguments);
    }

    /// Reports a diagnostic unless the same one was reported at the same place already.
    void reportOnce(DiagnosticCode code, SourceSpan span, Object... arguments) {
        diagnostics.reportOnce(code, span, arguments);
    }

    /// Returns the source text `span` covers, for a diagnostic that quotes it.
    String sourceText(SourceSpan span) {
        return diagnostics.textOf(span);
    }

    /// Reports that `place` cannot be assigned because it is what `description` says: `cannot assign to 'x' because
    /// it is a 'let' variable` (E0216).
    void reportNotAssignable(SourceSpan span, String place, String description) {
        report(DiagnosticCode.NOT_ASSIGNABLE, span, "assign to", place, "it is " + description);
    }

    /// Reports that `place`, written at `span`, is read-only and cannot be assigned or changed (E0240).
    void reportReadOnly(SourceSpan span, String place) {
        report(DiagnosticCode.READ_ONLY_ASSIGNED, span, place, "it is read-only");
    }

    /// Reports that `place`, written at `span`, is rooted at a variable of the module `moduleName`, which only
    /// that module assigns or changes (E0240, milestone 6 design 6.1).
    void reportOtherModules(SourceSpan span, String place, String moduleName) {
        report(DiagnosticCode.READ_ONLY_ASSIGNED, span, place, "it belongs to module '" + moduleName + "'");
    }

    ConstantFolder folder() {
        return folder;
    }

    Scope scope() {
        return scope;
    }

    /// Declares `symbol`, whose name is written at `nameSpan`, in the current scope.
    void declare(Symbol symbol, SourceSpan nameSpan) {
        scope.declare(symbol);
        if (symbols != null) {
            symbols.declaration(symbols.nameIn(nameSpan, symbol.name()), symbol, scope == moduleScope);
        }
    }

    /// Returns whether an editor's analysis records what the names refer to, for a binder whose recording costs
    /// more than a call.
    boolean recordsSymbols() {
        return symbols != null;
    }

    /// Records for an editor what `name`, written at `span` or last in it, refers to in the current scope, or as a
    /// predeclared name if the scope declares none; a local that a lambda captures is recorded as the local itself.
    /// Notes, for W0009, a use of one of the module's `let` and `const` declarations it does not export.
    void recordName(String name, SourceSpan span) {
        if (watchedNames.contains(name)) {
            var symbol = scope.lookup(name);
            if (symbol != null) {
                usedSymbols.add(symbol);
            }
        }
        var recorder = symbols;
        if (recorder != null) {
            recordNameIn(recorder, name, span);
        }
    }

    /// Records to `recorder` what `name`, written at `span` or last in it, refers to, as [#recordName] says.
    private void recordNameIn(SymbolRecorder recorder, String name, SourceSpan span) {
        var nameSpan = recorder.nameIn(span, name);
        var symbol = scope.lookup(name);
        if (symbol != null) {
            recorder.symbol(nameSpan, symbol);
            return;
        }
        var predeclared = PredeclaredNames.lookup(name);
        if (predeclared != null && isAvailable(predeclared)) {
            recorder.builtin(nameSpan, name, PredeclaredNames.editorTypeOf(predeclared));
        }
    }

    /// Records for an editor that the first name written in `span` refers to the imported `module`.
    void recordModuleIn(SourceSpan span, ModuleSymbol module) {
        if (symbols != null) {
            symbols.symbol(symbols.firstNameIn(span, module.name()), module);
        }
    }

    /// Records for an editor the declarations of the members of `type`, a type of the module: its fields, or its
    /// variants and their fields, its methods and its operator definitions.
    void recordMemberDeclarations(TypeSymbol type) {
        if (symbols == null) {
            return;
        }
        if (type instanceof StructSymbol struct) {
            for (var field : struct.fields()) {
                symbols.field(field.span(), field, type, null);
            }
        } else if (type instanceof SumTypeSymbol sum) {
            for (var variant : sum.variants()) {
                symbols.variant(variant.span(), variant, sum);
                for (var field : variant.fields()) {
                    symbols.field(field.span(), field, type, variant);
                }
            }
        }
        for (var method : type.methods()) {
            symbols.symbol(method.nameSpan(), method);
        }
        for (var operator : type.operators()) {
            symbols.symbol(operator.function().nameSpan(), operator.function());
        }
    }

    /// Records for an editor that the name written at `span` refers to `symbol`.
    void recordSymbol(SourceSpan span, Symbol symbol) {
        if (symbols != null) {
            symbols.symbol(span, symbol);
        }
    }

    /// Records for an editor that the name `name`, written somewhere in `span`, refers to `symbol`.
    void recordSymbolIn(SourceSpan span, String name, Symbol symbol) {
        if (symbols != null) {
            symbols.symbol(symbols.nameIn(span, name), symbol);
        }
    }

    /// Records for an editor that the name written at `span` refers to `field` of `owner`, of its variant
    /// `variant` if not `null`.
    void recordField(SourceSpan span, FieldSymbol field, TypeSymbol owner, @Nullable VariantSymbol variant) {
        if (symbols != null) {
            symbols.field(span, field, owner, variant);
        }
    }

    /// Records for an editor that the name `variant`, written somewhere in `span`, refers to that variant of
    /// `owner`.
    void recordVariant(SourceSpan span, VariantSymbol variant, SumTypeSymbol owner) {
        if (symbols != null) {
            symbols.variant(symbols.nameIn(span, variant.name()), variant, owner);
        }
    }

    /// Records for an editor that the last segment of `path`, written somewhere in `span`, refers to the global
    /// definition `definition`.
    void recordGlobal(SourceSpan span, String path, DefinitionRecord definition) {
        if (symbols != null) {
            symbols.global(symbols.nameIn(span, path), path, definition);
        }
    }

    /// Records for an editor that the name written at `span` refers to the declared Java class `declaredClass`.
    void recordJavaClass(SourceSpan span, DeclaredClass declaredClass) {
        if (symbols != null) {
            symbols.javaClass(symbols.nameIn(span, declaredClass.scriptName()), declaredClass);
        }
    }

    /// Records for an editor that the name written at `span`, or last in it, refers to `member` of a declared Java
    /// class.
    void recordJavaMember(SourceSpan span, JavaMember member) {
        if (symbols != null) {
            symbols.javaMember(symbols.nameIn(span, member.name()), member);
        }
    }

    /// Records for an editor that the last name written in `span` refers to the event `event`.
    void recordEvent(SourceSpan span, EventSignature event) {
        if (symbols != null) {
            symbols.event(symbols.nameIn(span, event.path()), event);
        }
    }

    /// Records for an editor that the name written at `span` is `name`, of the type written `type`, which the
    /// language defines.
    void recordBuiltin(SourceSpan span, String name, String type) {
        if (symbols != null) {
            symbols.builtin(span, name, type);
        }
    }

    /// Records for an editor that the member named at `span` is looked up on a value of type `type`.
    void recordValueMembers(SourceSpan span, Type type) {
        if (symbols != null) {
            symbols.members(span, new SymbolRecorder.Receiver.OfValue(type));
        }
    }

    /// Records for an editor that the member named at `span` is looked up in the sum type `type`.
    void recordSumTypeMembers(SourceSpan span, SumTypeSymbol type) {
        if (symbols != null) {
            symbols.members(span, new SymbolRecorder.Receiver.OfSumType(type));
        }
    }

    /// Records for an editor that the member named at `span` is looked up in the imported `module`.
    void recordModuleMembers(SourceSpan span, ModuleSymbol module) {
        var moduleInterface = module.moduleInterface();
        if (symbols != null && moduleInterface != null) {
            symbols.members(span, new SymbolRecorder.Receiver.OfModule(moduleInterface));
        }
    }

    /// Records for an editor that the member named at `span` is looked up in the global namespace `path`.
    void recordNamespaceMembers(SourceSpan span, String path) {
        if (symbols != null) {
            symbols.members(span, new SymbolRecorder.Receiver.OfNamespace(path));
        }
    }

    /// Records for an editor that the name written at `span` is the global namespace `path`.
    void recordNamespace(SourceSpan span, String path) {
        if (symbols != null) {
            symbols.namespace(span, path);
        }
    }

    /// Records for an editor that the member named at `span` is looked up under `events`, at `path` after it.
    void recordEventMembers(SourceSpan span, String path) {
        if (symbols != null) {
            symbols.members(span, new SymbolRecorder.Receiver.OfEvents(path));
        }
    }

    /// Records for an editor that the member named at `span` is a static member of `declaredClass`.
    void recordClassMembers(SourceSpan span, DeclaredClass declaredClass) {
        if (symbols != null) {
            symbols.members(span, new SymbolRecorder.Receiver.OfClass(declaredClass));
        }
    }

    /// Records for an editor that the member named at `span` is looked up in the predeclared `name`.
    void recordPredeclaredMembers(SourceSpan span, String name) {
        if (symbols != null) {
            symbols.members(span, new SymbolRecorder.Receiver.OfPredeclared(name));
        }
    }

    void enterScope() {
        scope = new Scope(scope);
    }

    void exitScope() {
        var parent = scope.parent();
        if (scope == moduleScope || parent == null) {
            throw new IllegalStateException("exited the module scope");
        }
        scope = parent;
    }

    boolean isAtTopLevel() {
        return scope == moduleScope;
    }

    boolean reachable() {
        return reachable;
    }

    void setReachable(boolean reachable) {
        this.reachable = reachable;
    }

    /// Starts binding the body of `function`: its code is reachable, and no loop or value encloses it. Returns the
    /// reachability of the top-level code, for [#exitFunction(boolean)].
    boolean enterFunction(FunctionSymbol function) {
        currentFunction = function;
        var topLevelReachable = reachable;
        reachable = true;
        return topLevelReachable;
    }

    void exitFunction(boolean topLevelReachable) {
        currentFunction = null;
        reachable = topLevelReachable;
    }

    /// Returns the function, method, operator or lambda whose body contains the code being bound directly, or
    /// `null` in the module initialiser's code: top-level code, constants and the fields' defaults (milestone 6
    /// design 1.6).
    @Nullable
    ValueFunction enclosingFunction() {
        var lambda = lambdas.peek();
        return lambda != null ? lambda.lambda() : currentFunction;
    }

    /// Returns the function a `return` of the code being bound returns from: the innermost lambda's, or the
    /// function's; `null` in top-level code.
    @Nullable
    FunctionSymbol returnTarget() {
        var lambda = lambdas.peek();
        return lambda != null ? lambda.lambda().signature() : currentFunction;
    }

    /// Starts binding the body of the lambda whose captures `captures` collects (milestone 6 design 1.2 rule
    /// 3): a new scope, which captures what is found beyond it, holding its parameters; its code reachable, in
    /// no loop and no value, so that `break` and `continue` cannot leave it. Returns what [#exitLambda] restores.
    EnclosingState enterLambda(LambdaCaptures captures) {
        var enclosing = new EnclosingState(scope, loops, valueDepth, reachable);
        lambdas.push(captures);
        scope = new Scope(scope, captures);
        loops = new ArrayDeque<>();
        valueDepth = 0;
        reachable = true;
        return enclosing;
    }

    /// Ends binding a lambda's body, which [#enterLambda] started, recording the lambda once complete: `null`
    /// after a failure.
    void exitLambda(EnclosingState enclosing, @Nullable LambdaSymbol lambda) {
        lambdas.pop();
        restore(enclosing);
        if (lambda != null) {
            if (!boundSyntax.add(lambda.syntax())) {
                throw new IllegalStateException("a lambda is bound twice: " + lambda);
            }
            boundLambdas.add(lambda);
        }
    }

    /// Returns what `binder` binds at the top level of the module, outside every function, block and lambda, whatever
    /// is
    /// being bound: a top-level constant or a field's default, which [ConstantResolution] may bind while it binds
    /// another's lambda.
    <T> T atModuleLevel(Supplier<T> binder) {
        var enclosing = new EnclosingState(scope, loops, valueDepth, reachable);
        var enclosingLambdas = lambdas;
        var enclosingFunction = currentFunction;
        currentFunction = null;
        scope = moduleScope;
        loops = new ArrayDeque<>();
        lambdas = new ArrayDeque<>();
        valueDepth = 0;
        try {
            return binder.get();
        } finally {
            lambdas = enclosingLambdas;
            currentFunction = enclosingFunction;
            restore(enclosing);
        }
    }

    private void restore(EnclosingState enclosing) {
        scope = enclosing.scope();
        loops = enclosing.loops();
        valueDepth = enclosing.valueDepth();
        reachable = enclosing.reachable();
    }

    /// Returns every lambda of the module bound so far, in source order.
    List<LambdaSymbol> lambdas() {
        var lambdas = new ArrayList<>(boundLambdas);
        lambdas.sort(Comparator.comparingInt(lambda -> lambda.span().start()));
        return lambdas;
    }

    /// Watches the uses of `names`, those of the module's top-level `let` and `const` declarations that it does not
    /// export, for [#reportUnused(String, SourceSpan)].
    void watchUses(Set<String> names) {
        watchedNames = Set.copyOf(names);
    }

    /// Reports W0009 at `nameSpan` unless a name resolved to the module's own `name`, a watched `let` or `const`, or
    /// the module has errors: code that failed to parse or bind may hold the use.
    void reportUnused(String name, SourceSpan nameSpan) {
        var symbol = moduleScope.lookupHere(name);
        if (!diagnostics.hasErrors()
                && (symbol instanceof ConstantSymbol || symbol instanceof ModuleVariableSymbol)
                && !usedSymbols.contains(symbol)) {
            report(DiagnosticCode.UNUSED_DEFINITION, nameSpan, name);
        }
    }

    /// Starts folding the top-level constants of a module whose variables have these names. The variables are
    /// declared afterwards, so a constant's initialiser naming one is not constant (E0226) rather than unknown.
    void startFoldingConstants(Set<String> moduleVariableNames) {
        undeclaredModuleVariables = Set.copyOf(moduleVariableNames);
    }

    /// Ends folding the top-level constants: the module variables are about to be declared.
    void endFoldingConstants() {
        undeclaredModuleVariables = Set.of();
        undeclaredModuleVariableNamed = false;
    }

    /// Returns whether `name` is a module variable that is not declared yet, which only a top-level constant's
    /// initialiser can name; if so, notes it for [#takeUndeclaredModuleVariableUse()].
    boolean noteUndeclaredModuleVariable(String name) {
        var isUndeclaredVariable = undeclaredModuleVariables.contains(name);
        undeclaredModuleVariableNamed |= isUndeclaredVariable;
        return isUndeclaredVariable;
    }

    /// Notes again that an undeclared module variable was named, when `named`: what the last call of
    /// [#takeUndeclaredModuleVariableUse()] took before [ConstantResolution] bound another declaration inside the
    /// one being bound.
    void restoreUndeclaredModuleVariableUse(boolean named) {
        undeclaredModuleVariableNamed |= named;
    }

    /// Returns whether an undeclared module variable was named since the last call, and forgets it.
    boolean takeUndeclaredModuleVariableUse() {
        var named = undeclaredModuleVariableNamed;
        undeclaredModuleVariableNamed = false;
        return named;
    }

    /// Returns whether a use at `use` of a top-level name declared at `declaration` comes before its declaration
    /// in top-level code, which may use a top-level constant or module variable only after its declaration;
    /// functions and field defaults may use it anywhere (design 2, milestone 4 design 1.8), and so may a snippet in
    /// the module's scope, which runs once the module is installed (milestone 9 design 5.2): its positions are
    /// in another source.
    boolean isUsedBeforeDeclaration(SourceSpan use, SourceSpan declaration) {
        return currentFunction == null && !bindingFieldDefault && !inSnippet && use.start() < declaration.end();
    }

    /// Runs `binder` as the binding of a constant's initialiser, outside any field's default, then restores what
    /// was being bound.
    void outsideFieldDefault(Runnable binder) {
        withFieldDefault(false, () -> {
            binder.run();
            return Boolean.TRUE;
        });
    }

    /// Returns what `binder` binds as a field's default when `fieldDefault`, or as a constant's initialiser
    /// otherwise, then restores what was being bound: [ConstantResolution] binds one inside the other.
    <T> T withFieldDefault(boolean fieldDefault, Supplier<T> binder) {
        var enclosing = bindingFieldDefault;
        bindingFieldDefault = fieldDefault;
        try {
            return binder.get();
        } finally {
            bindingFieldDefault = enclosing;
        }
    }

    void enterValue() {
        valueDepth++;
    }

    void exitValue() {
        valueDepth--;
    }

    void enterLoop(LoopTarget target) {
        loops.push(new EnclosingLoop(target, valueDepth));
    }

    void exitLoop() {
        loops.pop();
    }

    /// Returns the innermost loop, or `null` outside any loop.
    @Nullable
    EnclosingLoop innermostLoop() {
        return loops.peek();
    }

    /// Returns whether the code being bound is part of a block, `if` or `match` used as a value.
    boolean inValue() {
        return valueDepth > 0;
    }

    /// Returns whether a jump to `loop` would leave a block or `if` used as a value.
    boolean jumpLeavesValue(EnclosingLoop loop) {
        return valueDepth > loop.valueDepth();
    }

    /// Resolves a type as written; reports and returns the error type for one that cannot be written there.
    Type resolveType(TypeSyntax type) {
        return types.resolve(type);
    }

    /// Returns the resolver of the types written in the module, in which the module declares its types.
    TypeResolver types() {
        return types;
    }

    /// Returns the layouts of the types of this compilation.
    Layouts layouts() {
        return layouts;
    }

    /// Checks that a name can be declared in the current scope: not predeclared, not already declared in this same
    /// scope, and not the name of a type of the module or of the engine, which no local may hide (milestone 4
    /// design 1.1). Returns whether it can. Shadowing a parameter is allowed, with a warning (design 2).
    boolean checkDeclarable(String name, SourceSpan nameSpan) {
        if (PredeclaredNames.lookup(name) != null) {
            report(DiagnosticCode.BUILT_IN_NAME_REDEFINED, nameSpan, name);
            return false;
        }
        if (scope.lookupHere(name) != null || scope.lookup(name) instanceof TypeSymbol) {
            report(DiagnosticCode.ALREADY_DEFINED, nameSpan, name);
            return false;
        }
        if (scope.lookup(name) instanceof LocalVariable outer && outer.kind() == LocalVariable.LocalKind.PARAMETER) {
            report(DiagnosticCode.PARAMETER_SHADOWED, nameSpan, name);
        }
        return true;
    }

    /// Checks that a type of the module can be named `name`: not predeclared, and not the name of another top-level
    /// name of the module. Returns whether it can. A type of the module hides an engine struct type of the same
    /// name (milestone 4 design 8.1).
    boolean checkTypeDeclarable(String name, SourceSpan nameSpan) {
        if (PredeclaredNames.lookup(name) != null) {
            report(DiagnosticCode.BUILT_IN_NAME_REDEFINED, nameSpan, name);
            return false;
        }
        if (moduleScope.lookupHere(name) != null) {
            report(DiagnosticCode.ALREADY_DEFINED, nameSpan, name);
            return false;
        }
        return true;
    }

    /// Returns `expression`, or an erroneous expression after reporting that it has no value when it is of the unit
    /// type, or that its value is a Java primitive that is not a script type (milestone 3 design 4.5): an argument
    /// form (`i32.toShort(x)`) used elsewhere than as a Java argument (E0250), or the value of a Java call or field
    /// read (E0245).
    BoundExpression requireValue(BoundExpression expression) {
        if (expression.type() == BuiltinType.UNIT) {
            report(DiagnosticCode.NO_VALUE, expression.span());
            return new BoundExpression.ErrorExpression(expression.span());
        }
        var argumentForm = JavaConversionForm.argumentFormOf(expression);
        if (argumentForm != null) {
            report(DiagnosticCode.ARGUMENT_FORM_MISPLACED, expression.span(), argumentForm.qualifiedName());
            return new BoundExpression.ErrorExpression(expression.span());
        }
        if (expression.type() instanceof JavaPrimitiveType(var kind)) {
            report(DiagnosticCode.JAVA_PRIMITIVE_VALUE, expression.span(), kind.javaName(), kind.conversionForms());
            return new BoundExpression.ErrorExpression(expression.span());
        }
        return expression;
    }

    /// Returns `expression`, or an erroneous expression after reporting that its type is not assignable to the
    /// `expected` type (milestone 3 design 3.2). An expression of the error type passes silently.
    BoundExpression requireType(BoundExpression expression, Type expected) {
        var value = requireValue(expression);
        var type = value.type();
        if (type.isError() || expected.isError() || Assignability.isAssignable(type, expected)) {
            return value;
        }
        report(DiagnosticCode.TYPE_MISMATCH, value.span(), expected.displayName(), type.displayName());
        return new BoundExpression.ErrorExpression(value.span());
    }

    /// A loop enclosing the code being bound.
    ///
    /// @param target the loop's target
    /// @param valueDepth the value depth at the loop
    record EnclosingLoop(LoopTarget target, int valueDepth) {}

    /// What a lambda's body, or a top-level declaration bound inside one, sets aside of the code around it.
    record EnclosingState(Scope scope, Deque<EnclosingLoop> loops, int valueDepth, boolean reachable) {}

    private record FirstUse(Dependency dependency, int start) {}
}
