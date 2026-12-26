package be.imgn.script.internal.compiler;

import be.imgn.script.internal.layout.LayoutDescription;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.CoroutineFrameLayout;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.vm.DeepLayoutFingerprint;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.ModuleStateSchema.Coroutine;
import be.imgn.script.internal.vm.ModuleStateSchema.FieldDefault;
import be.imgn.script.internal.vm.ModuleStateSchema.TypeLayout;
import be.imgn.script.internal.vm.ModuleStateSchema.Variable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/// Computes the state schema of a compiled module (milestone 7 design 7.3): its variables, its types with their
/// fields' defaults, its function table ([FunctionTable]) and their deep layout fingerprints
/// ([DeepLayoutFingerprint]), from the checked module, its syntax and its lowered form, so that it says what
/// the module class holds.
final class StateSchemas {

    /// Joins a variable's name and a scalar's path in the name of a scalar cell, as lowering names it.
    private static final String PATH_SEPARATOR = "$";

    private StateSchemas() {}

    /// Returns the state schema of the module `moduleName`, checked as `checked` from `syntax` and lowered as
    /// `lowered`, whose types have the layouts `layouts`, in declaration order.
    static ModuleStateSchema of(
            String moduleName,
            BoundModule checked,
            ModuleSyntax syntax,
            BoundModule lowered,
            List<LayoutDescription> layouts) {
        var fingerprints = new DeepLayoutFingerprint();
        var table = new FunctionTable(moduleName, fingerprints);
        return new ModuleStateSchema(
                moduleName,
                variablesOf(checked, initializedVariables(lowered), fingerprints),
                typesOf(checked.types(), layouts, fingerprints),
                table.namedFunctions(checked),
                table.lambdas(checked),
                table.handlers(checked, syntax),
                coroutinesOf(moduleName, lowered));
    }

    /// Returns the module variables `module` declares, in declaration order.
    static List<Variable> variablesOf(BoundModule module, Set<String> initialized, DeepLayoutFingerprint fingerprints) {
        var layouts = new Layouts();
        var variables = new ArrayList<Variable>();
        for (var statement : module.statements()) {
            if (statement instanceof BoundStatement.ModuleVariableDeclaration declaration) {
                var variable = declaration.variable();
                variables.add(new Variable(
                        variable.name(),
                        variable.type(),
                        variable.mutable(),
                        initialized.contains(variable.name()),
                        cellNamesOf(variable, layouts),
                        fingerprints.ofType(variable.type())));
            }
        }
        return variables;
    }

    /// Returns the linkage names of the cells of `variable` (milestone 4 design 7.6): its name for a scalar
    /// type, or one per scalar of its layout, `name$path`.
    static List<String> cellNamesOf(ModuleVariableSymbol variable, Layouts layouts) {
        if (!Layouts.isCompound(variable.type())) {
            return List.of(variable.name());
        }
        var names = new ArrayList<String>();
        for (var scalar : layouts.layoutOf(variable.type()).scalars()) {
            names.add(variable.name() + PATH_SEPARATOR + scalar.path());
        }
        return List.copyOf(names);
    }

    /// Returns the names of the module variables that have an initialiser method in `lowered`: a scalar one
    /// whose declaration lowering kept, or a compound one whose initialiser became the function `$init$name`.
    /// A declaration whose initialiser cannot complete keeps only the initialiser, inline.
    private static Set<String> initializedVariables(BoundModule lowered) {
        var names = new HashSet<String>();
        for (var statement : lowered.statements()) {
            if (statement instanceof BoundStatement.ModuleVariableDeclaration declaration) {
                names.add(declaration.variable().name());
            }
        }
        var prefix = ScriptStacks.VARIABLE_INITIALIZER_PREFIX;
        for (var function : lowered.functions()) {
            var name = function.symbol().name();
            if (name.startsWith(prefix)) {
                names.add(name.substring(prefix.length()));
            }
        }
        return names;
    }

    /// Returns the types `types` with their layouts `layouts`, in the same order, and a struct's defaults.
    private static List<TypeLayout> typesOf(
            List<Type> types, List<LayoutDescription> layouts, DeepLayoutFingerprint fingerprints) {
        var typeLayouts = new ArrayList<TypeLayout>();
        for (var index = 0; index < types.size(); index++) {
            var type = types.get(index);
            typeLayouts.add(new TypeLayout(type, layouts.get(index), defaultsOf(type), fingerprints.ofType(type)));
        }
        return typeLayouts;
    }

    /// Returns the defaults of the fields of `type` that have one, in field order; none for a sum type.
    private static List<FieldDefault> defaultsOf(Type type) {
        var defaults = new ArrayList<FieldDefault>();
        if (type instanceof StructType(var symbol)) {
            for (var field : symbol.fields()) {
                var value = field.defaultValue();
                if (value != null) {
                    defaults.add(new FieldDefault(field.name(), value));
                }
            }
        }
        return defaults;
    }

    /// Returns the coroutine functions of `lowered`, the module `moduleName` lowered, in source order, each with
    /// its frame as lowering laid it out (milestone 10 design 6.1).
    private static List<Coroutine> coroutinesOf(String moduleName, BoundModule lowered) {
        var coroutines = new ArrayList<Coroutine>();
        for (var function : lowered.functions()) {
            var frame = function.frame();
            if (frame == null) {
                continue;
            }
            var symbol = function.symbol();
            var positions = new IdentityHashMap<CoroutineFrameLayout.FrameVariable, Integer>();
            var variables = new ArrayList<ModuleStateSchema.FrameVariable>();
            for (var variable : frame.variables()) {
                positions.put(variable, positions.size());
            }
            for (var variable : frame.variables()) {
                variables.add(new ModuleStateSchema.FrameVariable(
                        variable.name(), variable.variable().type(), variable.role(), heldPosition(frame, variable)));
            }
            var states = new ArrayList<ModuleStateSchema.FrameState>();
            for (var state : frame.states()) {
                var liveSet = new ArrayList<Integer>();
                state.liveSet().forEach(variable -> liveSet.add(positions.get(variable)));
                var callee = state.callee();
                states.add(new ModuleStateSchema.FrameState(
                        state.form(),
                        callee == null ? null : coroutineIdentityOf(Objects.requireNonNull(callee.module()), callee),
                        liveSet,
                        state.line(),
                        state.until()));
            }
            coroutines.add(new Coroutine(
                    coroutineIdentityOf(moduleName, symbol),
                    new FunctionType(symbol.parameterTypes(), symbol.returnType()),
                    frame.fingerprint(),
                    variables,
                    states,
                    frame.shape(),
                    declarationLine(lowered, symbol)));
        }
        return coroutines;
    }

    /// Returns the source line of the name of `function`, a coroutine function `lowered` declares.
    private static int declarationLine(BoundModule lowered, FunctionSymbol function) {
        var declaration = Objects.requireNonNull(function.coroutineDeclaration(), "coroutineDeclaration");
        return lowered.source().lineOf(declaration.nameSpan().start());
    }

    /// Returns the identity of the resume slot of `function`, a coroutine function of module `moduleName`.
    private static FunctionIdentity coroutineIdentityOf(String moduleName, FunctionSymbol function) {
        var identity = CanonicalSyntax.identityOf(moduleName, function);
        return FunctionIdentity.coroutine(identity.module(), identity.name());
    }

    /// Returns the position among the frame variables of `frame` of the held collection of `variable`, a loop's
    /// counter, or -1 for any other variable.
    private static int heldPosition(CoroutineFrameLayout frame, CoroutineFrameLayout.FrameVariable variable) {
        var held = variable.held();
        if (held == null) {
            return -1;
        }
        var variables = frame.variables();
        for (var position = 0; position < variables.size(); position++) {
            if (variables.get(position).variable() == held) {
                return position;
            }
        }
        throw new IllegalStateException("the held collection of " + variable.name() + " is no frame variable");
    }
}
