package be.imgn.script.internal.compiler;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.vm.DeepLayoutFingerprint;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.ModuleStateSchema.NamedFunction;
import be.imgn.script.internal.vm.ModuleStateSchema.Variable;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Checks that what a console snippet links of the module whose scope it is compiled in, as checking the module's
/// source again bound it, is what the module's installation holds (milestone 9 design 5.2): each of its types has
/// the layout fingerprint the installation's state schema records, each function the snippet calls or takes as a
/// value the method name and descriptor the schema records for its identity, and each variable whose cells it uses
/// the schema's type, layout fingerprint and cells. The snippet links the installation by these names, so a
/// difference would make it reach the wrong method or cell.
final class ModuleScopeChecks {

    private ModuleScopeChecks() {}

    /// Checks `linkage`, a console snippet's linkage list, against `installed`, the state schema of the installed
    /// module whose scope the snippet was compiled in, which checking the module's source again bound as `rebound`.
    ///
    /// @throws IllegalStateException naming the first type, function or variable that differs
    static void check(BoundModule rebound, ModuleStateSchema installed, List<LinkageRequest> linkage) {
        var moduleName = installed.moduleName();
        var fingerprints = new DeepLayoutFingerprint();
        checkTypes(rebound, installed, fingerprints);
        var reboundFunctions = new FunctionTable(moduleName, fingerprints).namedFunctions(rebound);
        var reboundVariables = StateSchemas.variablesOf(rebound, Set.of(), fingerprints);
        for (var request : linkage) {
            switch (request) {
                case LinkageRequest.ModuleMethod method
                when method.module().equals(moduleName) -> {
                    var function = withMethod(reboundFunctions, method.methodName());
                    var identity = function == null ? null : function.identity();
                    checkFunction(
                            installed,
                            identity,
                            method.methodName(),
                            method.descriptor().descriptorString());
                }
                case LinkageRequest.FunctionConstant constant
                when constant.module().equals(moduleName) -> {
                    var identity = FunctionIdentity.function(moduleName, constant.functionName());
                    checkFunction(
                            installed,
                            identity,
                            constant.methodName(),
                            constant.descriptor().descriptorString());
                }
                case LinkageRequest.ImportedVariable variable
                when variable.module().equals(moduleName) -> checkVariable(installed, reboundVariables, variable);
                default -> {
                    // Other modules' and the VM's entries are checked when the snippet is installed.
                }
            }
        }
    }

    private static void checkTypes(
            BoundModule rebound, ModuleStateSchema installed, DeepLayoutFingerprint fingerprints) {
        for (var type : rebound.types()) {
            var name = type.displayName();
            var installedType = installed.types().stream()
                    .filter(candidate -> candidate.type().displayName().equals(name))
                    .findFirst()
                    .orElse(null);
            if (installedType == null || installedType.layoutFingerprint() != fingerprints.ofType(type)) {
                throw mismatch(installed, "type '" + name + "'");
            }
        }
    }

    /// Checks that the installed module has the function `identity`, `null` if the snippet's method is no function
    /// of the module checked again, with the method `methodName` of descriptor `descriptor`.
    private static void checkFunction(
            ModuleStateSchema installed, @Nullable FunctionIdentity identity, String methodName, String descriptor) {
        var function = identity == null ? null : withIdentity(installed.functions(), identity);
        if (function == null
                || !function.method().name().equals(methodName)
                || !function.method().descriptor().descriptorString().equals(descriptor)) {
            var name = identity == null ? "method '" + methodName + "'" : "function " + identity.displayText();
            throw mismatch(installed, name);
        }
    }

    private static void checkVariable(
            ModuleStateSchema installed, List<Variable> reboundVariables, LinkageRequest.ImportedVariable request) {
        var rebound = reboundVariables.stream()
                .filter(variable -> variable.cellNames().contains(request.name()))
                .findFirst()
                .orElse(null);
        var variable = rebound == null ? null : installed.variableNamed(rebound.name());
        if (rebound == null
                || variable == null
                || variable.mutable() != rebound.mutable()
                || variable.layoutFingerprint() != rebound.layoutFingerprint()
                || !variable.cellNames().equals(rebound.cellNames())) {
            var name = rebound == null ? request.name() : rebound.name();
            throw mismatch(installed, "variable '" + name + "'");
        }
    }

    private static @Nullable NamedFunction withMethod(List<NamedFunction> functions, String methodName) {
        for (var function : functions) {
            if (function.method().name().equals(methodName)) {
                return function;
            }
        }
        return null;
    }

    private static @Nullable NamedFunction withIdentity(List<NamedFunction> functions, FunctionIdentity identity) {
        for (var function : functions) {
            if (function.identity().equals(identity)) {
                return function;
            }
        }
        return null;
    }

    private static IllegalStateException mismatch(ModuleStateSchema installed, String symbol) {
        return new IllegalStateException("the scope of module '" + installed.moduleName() + "' cannot be rebuilt: its "
                + symbol + " differs from the installed module's");
    }
}
