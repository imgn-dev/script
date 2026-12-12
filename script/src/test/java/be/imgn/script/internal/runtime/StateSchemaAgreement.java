package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.ModuleStateSchema.MethodRef;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Checks that a module's state schema (milestone 7 design 7.3) says what its installation holds (plan risk 4):
/// the script test runner calls it after each module section it installs, beside [VmInvariants].
///
/// - each variable's cells are the installation's cells, by linkage name, of the kind its scalars need, and no
///   other cell exists; the module's linkage asks for exactly those cells; a variable has an initialiser method
///   exactly when the schema says so;
/// - each named function, each lambda with a value form and each handler has its method, of its descriptor, in
///   the module class; each function or lambda constant and lambda slot of the module's own linkage, and each
///   declared handler, is in the table with the same method, and a lambda slot's capture layout is the
///   schema's;
/// - identities are unique in the table, and the installation holds the compiled module's schema.
public final class StateSchemaAgreement {

    private StateSchemaAgreement() {}

    /// Checks the module `compiled`, installed in `runtime`, as the class comment says.
    ///
    /// @throws AssertionError if the schema disagrees with the installation
    public static void check(VmRuntime runtime, CompilationResult compiled) {
        var module = runtime.module(compiled.moduleName());
        if (module == null) {
            throw new AssertionError("module '" + compiled.moduleName() + "' is not installed");
        }
        var violations = new ArrayList<String>();
        if (!module.schema().equals(compiled.stateSchema())) {
            violations.add("the installation does not hold the compiled module's state schema");
        }
        violations.addAll(violations(module, compiled, module.schema()));
        if (!violations.isEmpty()) {
            throw new AssertionError("the state schema of module '" + compiled.moduleName()
                    + "' disagrees with its installation:\n  " + String.join("\n  ", violations));
        }
    }

    /// Returns how `schema` disagrees with `module`, the installation of `compiled`, one line per difference.
    static List<String> violations(InstalledModule module, CompilationResult compiled, ModuleStateSchema schema) {
        var violations = new ArrayList<String>();
        var methods = methodsOf(module);
        checkVariables(module.links(), schema, methods, violations);
        checkVariableLinkage(compiled.linkage(), schema, violations);
        checkMethods(schema, methods, violations);
        checkFunctionLinkage(module.name(), compiled.linkage(), schema, violations);
        checkUniqueIdentities(schema, violations);
        return violations;
    }

    private static void checkVariables(
            ModuleLinks links, ModuleStateSchema schema, Map<String, Set<String>> methods, List<String> violations) {
        var layouts = new Layouts();
        var cellCount = 0;
        for (var variable : schema.variables()) {
            var scalars = layouts.layoutOf(variable.type()).scalars();
            if (scalars.size() != variable.cellNames().size()) {
                violations.add("variable '" + variable.name() + "' has " + scalars.size() + " scalars but "
                        + variable.cellNames().size() + " cell names");
                continue;
            }
            var compound = Layouts.isCompound(variable.type());
            for (var index = 0; index < scalars.size(); index++) {
                var name = variable.cellNames().get(index);
                var scalarName =
                        compound ? variable.name() + "$" + scalars.get(index).path() : variable.name();
                if (!name.equals(scalarName)) {
                    violations.add("cell " + index + " of variable '" + variable.name() + "' is named '" + name
                            + "', its scalar '" + scalarName + "'");
                }
                checkCell(links, name, Cells.newCell(scalars.get(index).type()).getClass(), violations);
            }
            cellCount += scalars.size();
            var initializer = ScriptStacks.VARIABLE_INITIALIZER_PREFIX + variable.name();
            if (variable.hasInitializer() != methods.containsKey(initializer)) {
                violations.add("variable '" + variable.name() + "' has an initialiser method: "
                        + methods.containsKey(initializer) + ", the schema says " + variable.hasInitializer());
            }
        }
        if (links.cellCount() != cellCount) {
            violations.add("the installation has " + links.cellCount() + " cells, the schema " + cellCount);
        }
    }

    private static void checkCell(ModuleLinks links, String name, Class<?> expectedClass, List<String> violations) {
        if (!links.hasCell(name)) {
            violations.add("the installation has no cell '" + name + "'");
            return;
        }
        var cellClass = links.cell(name).getClass();
        if (cellClass != expectedClass) {
            violations.add("cell '" + name + "' is a " + cellClass.getSimpleName() + ", the schema needs a "
                    + expectedClass.getSimpleName());
        }
    }

    /// Checks that the module's linkage asks for exactly the cells the schema names.
    private static void checkVariableLinkage(
            List<LinkageRequest> linkage, ModuleStateSchema schema, List<String> violations) {
        var linked = new LinkedHashSet<String>();
        for (var request : linkage) {
            if (request instanceof LinkageRequest.ModuleVariable variable) {
                linked.add(variable.name());
            }
        }
        var named = new LinkedHashSet<String>();
        for (var variable : schema.variables()) {
            named.addAll(variable.cellNames());
        }
        if (!linked.equals(named)) {
            violations.add("the linkage asks for the cells " + linked + ", the schema names " + named);
        }
    }

    private static void checkMethods(
            ModuleStateSchema schema, Map<String, Set<String>> methods, List<String> violations) {
        for (var function : schema.functions()) {
            checkMethod(function.identity().displayText(), function.method(), methods, violations);
        }
        for (var lambda : schema.lambdas()) {
            var valueMethod = lambda.valueMethod();
            if (valueMethod != null) {
                checkMethod(lambda.identity().displayText(), valueMethod, methods, violations);
            }
        }
        for (var handler : schema.handlers()) {
            checkMethod(handler.identity().displayText(), handler.method(), methods, violations);
        }
    }

    private static void checkMethod(
            String function, MethodRef method, Map<String, Set<String>> methods, List<String> violations) {
        var descriptors = methods.getOrDefault(method.name(), Set.of());
        if (!descriptors.contains(method.descriptor().descriptorString())) {
            violations.add("the module class has no method " + method.name()
                    + method.descriptor().descriptorString() + " for '" + function + "'; it has "
                    + method.name() + " " + descriptors);
        }
    }

    /// Checks each function entry of the module's own linkage against the table.
    private static void checkFunctionLinkage(
            String moduleName, List<LinkageRequest> linkage, ModuleStateSchema schema, List<String> violations) {
        for (var request : linkage) {
            switch (request) {
                case LinkageRequest.FunctionConstant function
                when function.module().equals(moduleName) -> checkFunctionConstant(function, schema, violations);
                case LinkageRequest.LambdaConstant lambda
                when lambda.identity().module().equals(moduleName) ->
                    checkLambda(
                            lambda.identity(),
                            new MethodRef(lambda.methodName(), lambda.descriptor()),
                            null,
                            schema,
                            violations);
                case LinkageRequest.FunctionSlotEntry slot ->
                    checkLambda(
                            slot.identity(),
                            new MethodRef(slot.methodName(), slot.descriptor()),
                            slot.captures(),
                            schema,
                            violations);
                case LinkageRequest.DeclaredHandler handler -> checkHandler(handler, schema, violations);
                default -> {
                    // Not a function of the module.
                }
            }
        }
    }

    private static void checkFunctionConstant(
            LinkageRequest.FunctionConstant request, ModuleStateSchema schema, List<String> violations) {
        var identity = ModuleLinks.identityOf(request);
        var method = new MethodRef(request.methodName(), request.descriptor());
        for (var function : schema.functions()) {
            if (function.identity().equals(identity)) {
                if (!function.method().equals(method) || function.exported() != request.exported()) {
                    violations.add("function '" + identity.displayText() + "' is linked as " + method
                            + ", exported " + request.exported() + "; the schema has " + function.method()
                            + ", exported " + function.exported());
                }
                return;
            }
        }
        violations.add("the table has no function '" + identity.displayText() + "', which the module links");
    }

    /// Checks a lambda of the module's linkage: a constant (`captures` `null`, so none) or a slot.
    private static void checkLambda(
            FunctionIdentity identity,
            MethodRef method,
            @Nullable CaptureShape captures,
            ModuleStateSchema schema,
            List<String> violations) {
        for (var lambda : schema.lambdas()) {
            if (lambda.identity().equals(identity)) {
                if (!method.equals(lambda.valueMethod())) {
                    violations.add("lambda '" + identity.displayText() + "' is linked as " + method
                            + "; the schema has " + lambda.valueMethod());
                }
                var expected =
                        captures == null ? new CaptureShape(List.of(), List.of(), List.of(), List.of()) : captures;
                if (!lambda.captureLayout().equals(expected)) {
                    violations.add("lambda '" + identity.displayText() + "' captures as " + expected
                            + "; the schema has " + lambda.captureLayout());
                }
                return;
            }
        }
        violations.add("the table has no lambda '" + identity.displayText() + "', which the module links");
    }

    private static void checkHandler(
            LinkageRequest.DeclaredHandler request, ModuleStateSchema schema, List<String> violations) {
        var method = new MethodRef(request.methodName(), request.descriptor());
        for (var handler : schema.handlers()) {
            if (handler.identity().equals(request.identity())) {
                if (!handler.method().equals(method) || !handler.eventPath().equals(request.eventPath())) {
                    violations.add("handler '" + request.identity().displayText() + "' is linked as " + method
                            + "; the schema has " + handler.method());
                }
                return;
            }
        }
        violations.add("the table has no handler '" + request.identity().displayText() + "'");
    }

    private static void checkUniqueIdentities(ModuleStateSchema schema, List<String> violations) {
        var identities = new ArrayList<FunctionIdentity>();
        schema.functions().forEach(function -> identities.add(function.identity()));
        schema.lambdas().forEach(lambda -> identities.add(lambda.identity()));
        schema.handlers().forEach(handler -> identities.add(handler.identity()));
        var seen = new HashSet<FunctionIdentity>();
        for (var identity : identities) {
            if (!seen.add(identity)) {
                violations.add("the table lists '" + identity.displayText() + "' twice");
            }
        }
    }

    /// Returns the descriptors of the methods the module class declares, by name. Only looked up.
    private static Map<String, Set<String>> methodsOf(InstalledModule module) {
        var moduleClass =
                FunctionConstants.moduleLookup(module.loader(), module.name()).lookupClass();
        var methods = new HashMap<String, Set<String>>();
        for (var method : moduleClass.getDeclaredMethods()) {
            var type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
            methods.computeIfAbsent(method.getName(), _ -> new HashSet<>()).add(type.toMethodDescriptorString());
        }
        return methods;
    }
}
