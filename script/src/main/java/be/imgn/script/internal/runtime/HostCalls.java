package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.ExportedFunction;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The host's calls into exported script functions (design 5): the call site of each exported function, created at
/// installation, and the two ways of calling through it, a typed entry point and a boxed call. Both enter script
/// code through a host entry ([HostEntry]), so a stack overflow in the call becomes a trap, and both check the
/// host's arguments first, so that no `null` reaches script code under a type that excludes it (milestone 3 design
/// 1.3).
public final class HostCalls {

    private static final MethodType BOXED_CALL_TYPE = MethodType.methodType(Object.class, Object[].class);

    private static final MethodHandle REQUIRE_NON_NULL_ARGUMENT;

    static {
        try {
            REQUIRE_NON_NULL_ARGUMENT = MethodHandles.lookup()
                    .findStatic(
                            HostCalls.class,
                            "requireNonNullArgument",
                            MethodType.methodType(Object.class, String.class, Object.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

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

    /// Returns a new call site for each exported function `exportedFunctions` lists of the unit `loader` defines for
    /// the module `moduleName`, by function name, each targeting the function's method (design 5.1). A function
    /// whose signature has a compound type (milestone 4 design 8.3) gets no call site: the host cannot call it.
    static Map<String, ExportedCall> exportedCalls(
            ScriptClassLoader loader, String moduleName, List<ExportedFunction> exportedFunctions) {
        var functionsByName = new HashMap<String, ExportedFunction>();
        var calls = new HashMap<String, ExportedCall>();
        for (var function : exportedFunctions) {
            var compoundType = firstCompoundType(function);
            if (compoundType == null) {
                functionsByName.put(function.name(), function);
            } else {
                calls.put(function.name(), new ExportedCall.NotCallable(function, compoundType));
            }
        }
        try {
            var moduleClass = loader.loadClass(ModuleClassEmitter.classNameOf(moduleName));
            for (var method : moduleClass.getDeclaredMethods()) {
                // The public methods of a module class are its exported functions and its initialiser
                // (ModuleClassEmitter).
                var function = functionsByName.get(method.getName());
                if (Modifier.isPublic(method.getModifiers()) && function != null) {
                    var callSite =
                            new MutableCallSite(MethodHandles.publicLookup().unreflect(method));
                    calls.put(method.getName(), new ExportedCall.Callable(function, callSite));
                }
            }
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated module class is not loadable: " + moduleName, exception);
        }
        return calls;
    }

    /// Returns the first compound type of the signature of `function`, in parameter order, then its result, or
    /// `null` when it has none.
    private static @Nullable Type firstCompoundType(ExportedFunction function) {
        for (var type : function.parameterTypes()) {
            if (Layouts.isCompound(type)) {
                return type;
            }
        }
        return Layouts.isCompound(function.returnType()) ? function.returnType() : null;
    }

    /// Returns `call` if the host can call it.
    ///
    /// @throws IllegalArgumentException if its function has a compound type, which the host cannot pass or receive
    static ExportedCall.Callable callable(ExportedCall call) {
        return switch (call) {
            case ExportedCall.Callable callable -> callable;
            case ExportedCall.NotCallable(var function, var type) ->
                throw new IllegalArgumentException("function '" + function.name()
                        + "' cannot be called from the host: its type '" + type.displayName() + "' has no record");
        };
    }

    /// Returns an instance of the host interface `functionalInterface`, whose method is `method`, that calls the
    /// exported function `call` of the module `moduleName` through a host entry into the VM whose return
    /// registers are `registers` (design 5.1). Its reference arguments of a non-null type are checked for `null`
    /// before the call enters script code.
    ///
    /// @throws IllegalArgumentException if the method's parameter types are not exactly the function's, or its
    ///     return type is neither the function's nor `void`
    static <F> F typedEntryPoint(
            String moduleName,
            ExportedCall.Callable call,
            Class<F> functionalInterface,
            Method method,
            ReturnRegisters registers) {
        var functionName = call.function().name();
        var functionType = call.callSite().type();
        var methodType = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        var discardsResult = methodType.returnType() == void.class;
        var matches = methodType.parameterList().equals(functionType.parameterList())
                && (discardsResult || methodType.returnType() == functionType.returnType());
        if (!matches) {
            var accepted = functionType.returnType() == void.class
                    ? functionType.toString()
                    : functionType + " or " + functionType.changeReturnType(void.class);
            throw new IllegalArgumentException("cannot call function '" + functionName + "' of module '" + moduleName
                    + "', " + describe(call.function()) + ", through " + functionalInterface.getName()
                    + ": its method " + method.getName() + " is " + methodType + ", and it must be " + accepted);
        }
        var entry =
                withNullChecks(moduleName, call, HostEntry.wrap(call.callSite().dynamicInvoker(), registers));
        if (discardsResult) {
            entry = MethodHandles.dropReturn(entry);
        }
        return MethodHandleProxies.asInterfaceInstance(functionalInterface, entry);
    }

    /// Calls the exported function `call` of the module `moduleName` with `arguments`, boxed, through a host entry
    /// into the VM whose return registers are `registers` (design 5.1); returns its result boxed, or `null` for a
    /// function without a value.
    ///
    /// @throws NullPointerException if an argument is `null` and its parameter's type is not nullable
    /// @throws IllegalArgumentException if the number of arguments differs from the function's, or an argument is
    ///     not a value of its parameter's type: of the exact boxed class of a built-in type, or an instance of a
    ///     declared class
    static @Nullable Object call(
            String moduleName, ExportedCall.Callable call, @Nullable Object[] arguments, ReturnRegisters registers) {
        var function = call.function();
        var arity = function.parameterTypes().size();
        if (arguments.length != arity) {
            throw new IllegalArgumentException("function '" + function.name() + "' of module '" + moduleName + "', "
                    + describe(function) + ", takes " + arity
                    + (arity == 1 ? " argument" : " arguments")
                    + ", not " + arguments.length);
        }
        for (var index = 0; index < arity; index++) {
            var argument = "argument " + (index + 1);
            HostTypes.requireValue(
                    function.parameterTypes().get(index),
                    arguments[index],
                    argument,
                    argument + " of function '" + function.name() + "'");
        }
        // asType boxes the result, and turns no value into null.
        var boxedCall = HostEntry.wrap(call.callSite().dynamicInvoker(), registers)
                .asSpreader(Object[].class, arity)
                .asType(BOXED_CALL_TYPE)
                .bindTo(arguments);
        // A proxy calls the handle without the engine's Java code catching Throwable, as invoking it directly would
        // require. The arguments are bound, so a Supplier<?> fits: a proxy of the raw Function class could become a
        // Function<Object[], Object> only through an unchecked conversion.
        Supplier<?> supplier = MethodHandleProxies.asInterfaceInstance(Supplier.class, boxedCall);
        return supplier.get();
    }

    /// Returns `entry`, a handle calling the exported function `call`, with each argument of a non-null reference
    /// type (`string` or a declared class) checked for `null` first. The class of a non-null argument needs no
    /// check: the interface method that passes it has the parameter's class as its type.
    private static MethodHandle withNullChecks(String moduleName, ExportedCall.Callable call, MethodHandle entry) {
        var function = call.function();
        var checked = entry;
        for (var index = 0; index < function.parameterTypes().size(); index++) {
            var parameterType = function.parameterTypes().get(index);
            if (parameterType == BuiltinType.STRING || parameterType instanceof JavaClassType) {
                var message = "argument " + (index + 1) + " ('"
                        + function.parameterNames().get(index)
                        + "') of function '" + function.name() + "' of module '" + moduleName + "' is null, but its "
                        + "type '" + parameterType.displayName() + "' is not nullable";
                var parameterClass = entry.type().parameterType(index);
                var nullCheck = MethodHandles.insertArguments(REQUIRE_NON_NULL_ARGUMENT, 0, message)
                        .asType(MethodType.methodType(parameterClass, parameterClass));
                checked = MethodHandles.filterArguments(checked, index, nullCheck);
            }
        }
        return checked;
    }

    // [#requireNonNullArgument(String, Object)] is package-private, not private, because only its method handle uses
    // it.

    /// Returns `argument`, an argument of a typed entry point.
    ///
    /// @throws NullPointerException with `message` if it is `null`
    static Object requireNonNullArgument(String message, @Nullable Object argument) {
        if (argument == null) {
            throw new NullPointerException(message);
        }
        return argument;
    }

    /// Returns how messages show the signature of the exported function `function`: `fn(i32, Hero?) -> i32`.
    private static String describe(ExportedFunction function) {
        return new FunctionSignature(function.parameterTypes(), function.returnType()).describe();
    }

    /// An exported function of an installed module, as the host sees it.
    sealed interface ExportedCall {

        /// The function's name and signature.
        ExportedFunction function();

        /// A function the host calls through the VM's call site (design 5.1), never through the module class
        /// directly.
        ///
        /// @param callSite its call site, targeting the function's method
        record Callable(ExportedFunction function, MutableCallSite callSite) implements ExportedCall {}

        /// A function whose signature has a compound type (milestone 4 design 8.3), which the host can neither pass
        /// nor receive: it has no call site.
        ///
        /// @param compoundType the first compound type of its signature, in parameter order, then its result
        record NotCallable(ExportedFunction function, Type compoundType) implements ExportedCall {}
    }
}
