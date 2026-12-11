package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.TypeDeclarationBinder.DeclaredDefault;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Folds the top-level constants and the fields' defaults of a module on demand (milestone 4 design 1.8): each one
/// when it is first needed, by a use of the constant or by a construction that omits the field, and each once.
///
/// A constant may construct a struct and so use its defaults, and a default may use any constant of the module, so
/// they can depend on each other in a cycle. The declarations being folded are kept in a stack: reaching one of
/// them again is a cycle (E0281), reported once, on the member of the cycle that is resolved first (constants
/// before defaults, each in source order), with the path from it back to itself. Every member of the cycle then
/// folds to an error value, so that nothing more is reported about it.
///
/// [#resolveAll()] folds every declaration, constants first, so that after it no fold is left for function bodies
/// and top-level statements. A use before the declaration in top-level code is still E0225 (design 2), which
/// [ExpressionBinder] reports before asking for the value.
final class ConstantResolution {

    /// How E0226 names a field's default: `the default of field 'Point.x' is not a constant expression`.
    private static final String FIELD_DEFAULT = "default of field";

    private final BindingContext context;
    private final ExpressionBinder expressions;

    /// Every declaration to fold, in resolution order: the constants in source order, then the defaults in
    /// declaration order.
    private final List<Declaration> declarations = new ArrayList<>();

    private final IdentityHashMap<ConstantSymbol, Declaration> constants = new IdentityHashMap<>();
    private final IdentityHashMap<FieldSymbol, Declaration> defaults = new IdentityHashMap<>();

    /// The declarations folded, with or without an error. Only looked up, never iterated.
    private final Set<Declaration> resolved = Collections.newSetFromMap(new IdentityHashMap<>());

    /// The members of the cycles found. Only looked up, never iterated.
    private final Set<Declaration> cyclic = Collections.newSetFromMap(new IdentityHashMap<>());

    /// The declarations being folded, outermost first: each depends on the next.
    private final List<Declaration> inProgress = new ArrayList<>();

    ConstantResolution(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Adds a top-level constant to fold; every constant is added before any default.
    void addConstant(ConstantDeclaration declaration, ConstantSymbol symbol) {
        var constant = new TopLevelConstant(declaration, symbol, declarations.size());
        declarations.add(constant);
        constants.put(symbol, constant);
    }

    /// Adds the defaults of the fields to fold, in declaration order.
    void addDefaults(List<DeclaredDefault> declaredDefaults) {
        for (var declared : declaredDefaults) {
            var fieldDefault = new FieldDefault(declared, declarations.size());
            declarations.add(fieldDefault);
            defaults.put(declared.field(), fieldDefault);
        }
    }

    /// Folds every declaration not folded yet, in resolution order.
    void resolveAll() {
        for (var declaration : declarations) {
            resolveDeclaration(declaration);
        }
    }

    /// Folds `constant` if it is a top-level constant not folded yet; its value is then in its symbol, or none
    /// after an error or a cycle.
    void resolve(ConstantSymbol constant) {
        var declaration = constants.get(constant);
        if (declaration != null) {
            resolveDeclaration(declaration);
        }
    }

    /// Folds the default of `field` if it has one not folded yet; its value is then in the field, or none after an
    /// error or a cycle.
    void resolveDefault(FieldSymbol field) {
        var declaration = defaults.get(field);
        if (declaration != null) {
            resolveDeclaration(declaration);
        }
    }

    private void resolveDeclaration(Declaration declaration) {
        if (resolved.contains(declaration)) {
            return;
        }
        var position = inProgress.indexOf(declaration);
        if (position >= 0) {
            reportCycle(List.copyOf(inProgress.subList(position, inProgress.size())));
            return;
        }
        inProgress.add(declaration);
        // A module variable named by the declaration being bound belongs to it, not to this one.
        var enclosingUse = context.takeUndeclaredModuleVariableUse();
        try {
            // A declaration is bound at the top level, even when another's lambda names it.
            context.atModuleLevel(() -> {
                switch (declaration) {
                    case TopLevelConstant constant -> bindConstant(constant);
                    case FieldDefault fieldDefault -> bindDefault(fieldDefault);
                }
                return Boolean.TRUE;
            });
        } finally {
            inProgress.removeLast();
            resolved.add(declaration);
            context.restoreUndeclaredModuleVariableUse(enclosingUse);
        }
    }

    /// Binds and folds a constant's initialiser, as top-level code, where E0225 applies.
    private void bindConstant(TopLevelConstant constant) {
        var constants = expressions.statements().constants();
        context.outsideFieldDefault(() -> constants.bindInitializer(constant.declaration(), constant.symbol()));
        if (cyclic.contains(constant)) {
            constant.symbol().resolve(BuiltinType.ERROR, null);
        }
    }

    /// Binds and folds a field's default: it must be assignable to the field's type and fold to a constant, or be
    /// `null` for a nullable field.
    private void bindDefault(FieldDefault fieldDefault) {
        var value = foldDefault(fieldDefault.declared());
        fieldDefault.declared().field().resolveDefault(cyclic.contains(fieldDefault) ? null : value);
    }

    /// Returns the folded default of a field, or `null` after reporting why it has none; a default with an error
    /// gives `null` silently.
    private @Nullable BoundExpression foldDefault(DeclaredDefault declared) {
        var field = declared.field();
        var syntax = declared.value();
        var value = context.withFieldDefault(true, () -> expressions.bindAs(syntax, field.type()));
        if (context.takeUndeclaredModuleVariableUse()) {
            context.report(DiagnosticCode.NOT_CONSTANT, syntax.span(), FIELD_DEFAULT, declared.qualifiedName(), "");
            return null;
        }
        if (value.type().isError() || field.type().isError()) {
            return null;
        }
        if (value instanceof BoundExpression.NullLiteral nullLiteral) {
            return nullLiteral;
        }
        return switch (context.folder().fold(value)) {
            case ConstantFolder.Value folded -> ConstantFolder.expressionOf(folded.value(), value.span());
            case ConstantFolder.Failure failure -> {
                expressions
                        .statements()
                        .constants()
                        .reportFailure(failure, syntax.span(), field.span(), FIELD_DEFAULT, declared.qualifiedName());
                yield null;
            }
        };
    }

    /// Reports the cycle `members`, each depending on the next and the last on the first, unless one of them is
    /// already in a cycle reported: then they all depend on an erroneous value. Either way every member becomes
    /// erroneous.
    private void reportCycle(List<Declaration> members) {
        var alreadyErroneous = false;
        for (var member : members) {
            alreadyErroneous |= cyclic.contains(member);
        }
        cyclic.addAll(members);
        if (alreadyErroneous) {
            return;
        }
        var first = 0;
        for (var index = 1; index < members.size(); index++) {
            if (members.get(index).order() < members.get(first).order()) {
                first = index;
            }
        }
        var steps = new StringJoiner(", then ");
        var stepCount = Math.max(members.size() - 1, 1);
        for (var step = 1; step <= stepCount; step++) {
            steps.add(members.get((first + step) % members.size()).step());
        }
        var reported = members.get(first);
        context.report(DiagnosticCode.CONSTANT_CYCLE, reported.nameSpan(), reported.subject(), steps.toString());
    }

    /// A declaration that folds to a constant value.
    private sealed interface Declaration {

        /// Returns its position in resolution order.
        int order();

        /// Returns where its name is written, where a cycle through it is reported.
        SourceSpan nameSpan();

        /// Returns how E0281 names it as the subject of a cycle: `base`, `Config.size`.
        String subject();

        /// Returns how E0281 names it as a step of a cycle's path: `'base'`, `the default of 'Config.size'`.
        String step();
    }

    /// A constant declared at the top level of the module.
    private record TopLevelConstant(ConstantDeclaration declaration, ConstantSymbol symbol, int order)
            implements Declaration {

        @Override
        public SourceSpan nameSpan() {
            return declaration.nameSpan();
        }

        @Override
        public String subject() {
            return declaration.name();
        }

        @Override
        public String step() {
            return "'" + declaration.name() + "'";
        }
    }

    /// The default of a field.
    private record FieldDefault(DeclaredDefault declared, int order) implements Declaration {

        @Override
        public SourceSpan nameSpan() {
            return declared.field().span();
        }

        @Override
        public String subject() {
            return declared.qualifiedName();
        }

        @Override
        public String step() {
            return "the default of '" + declared.qualifiedName() + "'";
        }
    }
}
