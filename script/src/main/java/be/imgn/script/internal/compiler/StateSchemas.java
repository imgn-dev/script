package be.imgn.script.internal.compiler;

import be.imgn.script.internal.layout.LayoutDescription;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.vm.DeepLayoutFingerprint;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.ModuleStateSchema.FieldDefault;
import be.imgn.script.internal.vm.ModuleStateSchema.TypeLayout;
import be.imgn.script.internal.vm.ModuleStateSchema.Variable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
                table.handlers(checked, syntax));
    }

    /// Returns the module variables `module` declares, in declaration order.
    private static List<Variable> variablesOf(
            BoundModule module, Set<String> initialized, DeepLayoutFingerprint fingerprints) {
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
    private static List<String> cellNamesOf(ModuleVariableSymbol variable, Layouts layouts) {
        if (!Layouts.isCompound(variable.type())) {
            return List.of(variable.name());
        }
        var names = new ArrayList<String>();
        for (var scalar : layouts.layoutOf(variable.type()).scalars()) {
            names.add(variable.name() + PATH_SEPARATOR + scalar.path());
        }
        return names;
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
}
