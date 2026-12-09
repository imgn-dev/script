package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.ModuleNames;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The host's calls into exported script functions (design 5): the call site of each exported function, created at
/// installation, and the two ways of calling through it, a typed entry point and a boxed call. Both enter script
/// code through a host entry ([HostEntry]), so a stack overflow in the call becomes a trap.
public final class HostCalls {

    private static final MethodType BOXED_CALL_TYPE = MethodType.methodType(Object.class, Object[].class);

    private HostCalls() {}

    /// Checks that `functionName` can name a script function, before anything is looked up: the generated methods
    /// of a module class, such as `$initialize` and `$init$score`, have names that are not identifiers, so the host
    /// can never reach them.
    ///
    /// @throws IllegalArgumentException if it cannot
    public static void validateFunctionName(String functionName) {
        // A function's name follows the rule of a module's: an identifier that is not a keyword.
        if (!ModuleNames.isValid(functionName)) {
            throw new IllegalArgumentException("'" + functionName
                    + "' is not the name of a script function: it must be an identifier and not a keyword");
        }
    }

    /// Returns a new call site for each exported function of the unit `loader` defines for the module `moduleName`,
    /// by function name, each targeting the function's method (design 5.1).
    static Map<String, MutableCallSite> exportedCallSites(ScriptClassLoader loader, String moduleName) {
        var callSites = new HashMap<String, MutableCallSite>();
        try {
            var moduleClass = loader.loadClass(ModuleClassEmitter.classNameOf(moduleName));
            for (var method : moduleClass.getDeclaredMethods()) {
                // The public methods of a module class are its exported functions and its initialiser
                // (ModuleClassEmitter).
                if (Modifier.isPublic(method.getModifiers()) && !ScriptStacks.isInitializerMethod(method.getName())) {
                    var function = MethodHandles.publicLookup().unreflect(method);
                    callSites.put(method.getName(), new MutableCallSite(function));
                }
            }
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated module class is not loadable: " + moduleName, exception);
        }
        return callSites;
    }

    /// Returns an instance of the host interface `functionalInterface`, whose method is `method`, that calls the
    /// exported function `functionName` of the module `moduleName` through `callSite` (design 5.1).
    ///
    /// @throws IllegalArgumentException if the method's parameter types are not exactly the function's, or its
    ///     return type is neither the function's nor `void`
    static <F> F typedEntryPoint(
            String moduleName,
            String functionName,
            MutableCallSite callSite,
            Class<F> functionalInterface,
            Method method) {
        var functionType = callSite.type();
        var methodType = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        var discardsResult = methodType.returnType() == void.class;
        var matches = methodType.parameterList().equals(functionType.parameterList())
                && (discardsResult || methodType.returnType() == functionType.returnType());
        if (!matches) {
            var accepted = functionType.returnType() == void.class
                    ? functionType.toString()
                    : functionType + " or " + functionType.changeReturnType(void.class);
            throw new IllegalArgumentException("cannot call function '" + functionName + "' of module '" + moduleName
                    + "', " + describe(functionName, functionType) + ", through " + functionalInterface.getName()
                    + ": its method " + method.getName() + " is " + methodType + ", and it must be " + accepted);
        }
        var entry = HostEntry.wrap(callSite.dynamicInvoker());
        if (discardsResult) {
            entry = MethodHandles.dropReturn(entry);
        }
        return MethodHandleProxies.asInterfaceInstance(functionalInterface, entry);
    }

    /// Calls the exported function `functionName` of the module `moduleName` through `callSite` with `arguments`,
    /// boxed (design 5.1); returns its result boxed, or `null` for a function without a value.
    ///
    /// @throws IllegalArgumentException if the number of arguments differs from the function's, or an argument is
    ///     not of the exact boxed class of its parameter's type
    static @Nullable Object call(String moduleName, String functionName, MutableCallSite callSite, Object[] arguments) {
        var functionType = callSite.type();
        var arity = functionType.parameterCount();
        if (arguments.length != arity) {
            throw new IllegalArgumentException("function '" + functionName + "' of module '" + moduleName + "', "
                    + describe(functionName, functionType) + ", takes " + arity
                    + (arity == 1 ? " argument" : " arguments")
                    + ", not " + arguments.length);
        }
        for (var index = 0; index < arity; index++) {
            HostTypes.requireValueOf(
                    HostTypes.fromClass(functionType.parameterType(index)),
                    arguments[index],
                    "argument " + (index + 1) + " of function '" + functionName + "'");
        }
        // asType boxes the result, and turns no value into null.
        var call = HostEntry.wrap(callSite.dynamicInvoker())
                .asSpreader(Object[].class, arity)
                .asType(BOXED_CALL_TYPE)
                .bindTo(arguments);
        // A proxy calls the handle without the engine's Java code catching Throwable, as invoking it directly would
        // require. The arguments are bound, so a Supplier<?> fits: a proxy of the raw Function class could become a
        // Function<Object[], Object> only through an unchecked conversion.
        Supplier<?> supplier = MethodHandleProxies.asInterfaceInstance(Supplier.class, call);
        return supplier.get();
    }

    /// Returns how messages show the signature of the exported function of JVM type `type`: `fn(i32) -> i32`.
    private static String describe(String functionName, MethodType type) {
        return HostFunctions.signatureOf(functionName, type).describe();
    }
}
