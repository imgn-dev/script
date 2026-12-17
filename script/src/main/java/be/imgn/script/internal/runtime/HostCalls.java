package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.ExportedFunction;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.StructType;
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
        if (!ModuleNames.isSegment(functionName)) {
            throw new IllegalArgumentException("'" + functionName
                    + "' is not the name of a script function: it must be an identifier and not a keyword");
        }
    }

    /// Returns a new call site for each exported function `exportedFunctions` lists of the unit `loader` defines for
    /// the module `moduleName`, by function name, each targeting the function's method (design 5.1), or for a
    /// function taking or returning structs, its host bridge `f$host` (milestone 4 design 8.3). The call site of a
    /// function whose signature has another compound type or a counted type targets the function's own method,
    /// whose scalars the host's values are converted to and from (design 5.19). A function the host cannot call,
    /// a coroutine or one with a type that cannot cross, gets no call site.
    static Map<String, ExportedCall> exportedCalls(
            ScriptClassLoader loader, String moduleName, List<ExportedFunction> exportedFunctions) {
        var functionsByMethod = new HashMap<String, ExportedFunction>();
        var calls = new HashMap<String, ExportedCall>();
        for (var function : exportedFunctions) {
            var typeThatCannotCross = function.typeThatCannotCross();
            if (typeThatCannotCross != null) {
                calls.put(function.name(), new ExportedCall.NotCallable(function, typeThatCannotCross));
            } else {
                functionsByMethod.put(function.methodName(), function);
            }
        }
        try {
            // Initialised now, which runs nothing since a module class has no static initialiser, so that the handles
            // of its methods carry no initialisation barrier, which their first call would replace by allocating.
            var moduleClass = Class.forName(ModuleClassEmitter.classNameOf(moduleName), true, loader);
            for (var method : moduleClass.getDeclaredMethods()) {
                // The public methods of a module class are its exported functions, their host bridges and its
                // initialiser (ModuleClassEmitter).
                var function = functionsByMethod.get(method.getName());
                if (Modifier.isPublic(method.getModifiers()) && function != null) {
                    var callSite =
                            new MutableCallSite(MethodHandles.publicLookup().unreflect(method));
                    calls.put(
                            function.name(),
                            new ExportedCall.Callable(function, callSite, function.typeWithoutRecord() != null));
                }
            }
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated module class is not loadable: " + moduleName, exception);
        }
        return calls;
    }

    /// Returns `call` if the host can call it.
    ///
    /// @throws IllegalArgumentException if it is a coroutine function, which only script code starts, or its
    ///     signature has a type that the host can neither pass nor receive, even converted (design 5.19)
    static ExportedCall.Callable callable(ExportedCall call) {
        return switch (call) {
            case ExportedCall.Callable callable -> callable;
            case ExportedCall.NotCallable(var function, var type)
            when type == CoroutineType.COROUTINE ->
                throw new IllegalArgumentException(
                        "function '" + function.name() + "' is a coroutine: start it from script code");
            case ExportedCall.NotCallable(var function, var type) -> {
                var reason = type instanceof StructType ? "has no record" : "cannot cross to the host";
                throw new IllegalArgumentException("function '" + function.name()
                        + "' cannot be called from the host: its type '" + type.displayName() + "' " + reason
                        + "; call it with Vm.console(), or see the VM's state with Vm.inspect()");
            }
        };
    }

    /// Returns an instance of the host interface `functionalInterface`, whose method is `method`, that calls the
    /// exported function `call` of the module `moduleName` through a host entry into the VM whose state
    /// is `entryState` (design 5.1). Its reference arguments of a non-null type are checked for `null`
    /// before the call enters script code.
    ///
    /// @throws IllegalArgumentException if the method's parameter types are not exactly the function's, or its
    ///     return type is neither the function's nor `void`; for a struct, the function's type is its
    ///     primary record
    static <F> F typedEntryPoint(
            String moduleName,
            ExportedCall.Callable call,
            Class<F> functionalInterface,
            Method method,
            HostEntryState entryState) {
        var functionName = call.function().name();
        var functionType = call.callSite().type();
        var methodType = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        var discardsResult = methodType.returnType() == void.class;
        var matches = methodType.parameterList().equals(functionType.parameterList())
                && (discardsResult || methodType.returnType() == functionType.returnType());
        if (!matches) {
            var through = "cannot call function '" + functionName + "' of module '" + moduleName + "', "
                    + describe(call) + ", through " + functionalInterface.getName() + ": ";
            var otherRecord = otherRecordOf(call, methodType);
            if (otherRecord != null) {
                throw new IllegalArgumentException(through + otherRecord);
            }
            var accepted = functionType.returnType() == void.class
                    ? functionType.toString()
                    : functionType + " or " + functionType.changeReturnType(void.class);
            throw new IllegalArgumentException(
                    through + "its method " + method.getName() + " is " + methodType + ", and it must be " + accepted);
        }
        var entry = withNullChecks(
                moduleName,
                call,
                HostEntry.wrap(
                        call.callSite().dynamicInvoker(), entryState, EntryPoint.function(moduleName, functionName)));
        if (discardsResult) {
            entry = MethodHandles.dropReturn(entry);
        }
        return PreparedProxy.prepared(functionalInterface, method, entry);
    }

    /// Returns what a host interface method of the type `methodType`, of the arity of the exported function `call`,
    /// passes or receives in place of a struct's primary record, the first in parameter order, then its result
    /// (milestone 4 design 8.3): `parameter 1 ('p') of type 'vec3' must be its primary record com.example.Position,
    /// not com.example.Other`; `null` if it has another arity or passes each primary record.
    private static @Nullable String otherRecordOf(ExportedCall.Callable call, MethodType methodType) {
        var function = call.function();
        var functionType = call.callSite().type();
        if (methodType.parameterCount() != functionType.parameterCount()) {
            return null;
        }
        for (var index = 0; index < functionType.parameterCount(); index++) {
            var type = function.parameterTypes().get(index);
            var primaryRecord = functionType.parameterType(index);
            if (type instanceof StructType && methodType.parameterType(index) != primaryRecord) {
                var parameter = "parameter " + (index + 1) + " ('"
                        + function.parameterNames().get(index) + "')";
                return otherRecord(parameter, type, primaryRecord, methodType.parameterType(index));
            }
        }
        var result = methodType.returnType();
        var primaryRecord = functionType.returnType();
        if (function.returnType() instanceof StructType && result != primaryRecord && result != void.class) {
            return otherRecord("the result", function.returnType(), primaryRecord, result);
        }
        return null;
    }

    private static String otherRecord(String what, Type type, Class<?> primaryRecord, Class<?> other) {
        return what + " of type '" + type.displayName() + "' must be its primary record " + primaryRecord.getName()
                + ", not " + other.getName();
    }

    /// Calls the exported function `call` of the module `moduleName` with `arguments`, boxed, through a host entry
    /// into the VM whose state is `entryState` (design 5.1); returns its result boxed, or `null` for a
    /// function without a value.
    ///
    /// @throws NullPointerException if an argument is `null` and its parameter's type is not nullable
    /// @throws IllegalArgumentException if the number of arguments differs from the function's, or an argument is
    ///     not a value of its parameter's type: of the exact boxed class of a built-in type, an instance of a
    ///     declared class, or of a struct's primary record (milestone 4 design 8.3)
    static @Nullable Object call(
            String moduleName, ExportedCall.Callable call, @Nullable Object[] arguments, HostEntryState entryState) {
        var function = call.function();
        var arity = function.parameterTypes().size();
        if (arguments.length != arity) {
            throw new IllegalArgumentException("function '" + function.name() + "' of module '" + moduleName + "', "
                    + describe(call) + ", takes " + arity
                    + (arity == 1 ? " argument" : " arguments")
                    + ", not " + arguments.length);
        }
        for (var index = 0; index < arity; index++) {
            var argument = "argument " + (index + 1);
            var type = function.parameterTypes().get(index);
            // The call site of a function taking a struct targets its bridge, which takes the primary record.
            var recordClass = type instanceof StructType
                    ? call.callSite().type().parameterType(index).asSubclass(Record.class)
                    : null;
            HostTypes.requireValue(
                    type, recordClass, arguments[index], argument, argument + " of function '" + function.name() + "'");
        }
        // asType boxes the result, and turns no value into null.
        var boxedCall = HostEntry.wrap(
                        call.callSite().dynamicInvoker(), entryState, EntryPoint.function(moduleName, function.name()))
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
    /// type (`string`, a declared class or a struct, which its bridge takes as its primary record) checked
    /// for `null` first. The class of a non-null argument needs no check: the interface method that passes it has
    /// the parameter's class as its type.
    private static MethodHandle withNullChecks(String moduleName, ExportedCall.Callable call, MethodHandle entry) {
        var function = call.function();
        var checked = entry;
        for (var index = 0; index < function.parameterTypes().size(); index++) {
            var parameterType = function.parameterTypes().get(index);
            if (parameterType == BuiltinType.STRING
                    || parameterType instanceof JavaClassType
                    || parameterType instanceof StructType) {
                var message = "argument " + (index + 1) + " ('"
                        + function.parameterNames().get(index)
                        + "') of function '" + function.name() + "' of module '" + moduleName + "' is null, but its "
                        + "type '" + parameterType.displayName() + "' is not nullable";
                checked = withNullCheck(checked, index, message);
            }
        }
        return checked;
    }

    /// Returns `target` with its argument `index`, a reference, checked for `null` first: a `null` throws a
    /// [NullPointerException] with `message` before anything runs.
    static MethodHandle withNullCheck(MethodHandle target, int index, String message) {
        var parameterClass = target.type().parameterType(index);
        var nullCheck = MethodHandles.insertArguments(REQUIRE_NON_NULL_ARGUMENT, 0, message)
                .asType(MethodType.methodType(parameterClass, parameterClass));
        return MethodHandles.filterArguments(target, index, nullCheck);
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

    /// Returns how messages show the signature of the exported function `call`: `fn(i32, Hero?) -> i32`, a struct
    /// with the primary record its bridge takes or returns, `fn(vec3 (com.example.Position)) -> f32`.
    private static String describe(ExportedCall.Callable call) {
        var function = call.function();
        return new FunctionSignature(
                        function.parameterTypes(),
                        function.returnType(),
                        call.callSite().type())
                .describe();
    }

    /// An exported function of an installed module, as the host sees it.
    sealed interface ExportedCall {

        /// The function's name and signature.
        ExportedFunction function();

        /// A function the host calls through the VM's call site (design 5.1), never through the module class
        /// directly.
        ///
        /// @param callSite its call site, targeting the function's method, or its host bridge for a function
        ///     taking or returning structs (milestone 4 design 8.3)
        /// @param scalarised whether the call site targets the function's own method although its signature has
        ///     a compound type that is not a struct with a primary record, or a counted type: the host's values
        ///     are then converted to and from its scalars (design 5.19)
        record Callable(ExportedFunction function, MutableCallSite callSite, boolean scalarised)
                implements ExportedCall {}

        /// A function the host cannot call: a coroutine function, which only script code starts (milestone 10
        /// design 2.5), or one whose signature has a type that cannot cross even converted (design 5.19). It
        /// has no call site.
        ///
        /// @param compoundType `Coroutine`, the type of the handle a coroutine's start returns, or the
        ///     first type of the signature that cannot cross
        record NotCallable(ExportedFunction function, Type compoundType) implements ExportedCall {}
    }
}
