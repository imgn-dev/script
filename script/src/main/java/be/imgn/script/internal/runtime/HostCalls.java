package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.ExportedFunction;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.host.HostForms;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullableType;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    /// a coroutine or one with a type that cannot cross, gets no call site. A call site takes and returns the Java
    /// types of the engine's classes `javaClasses`, which the method holds as [Object] if the host opened them
    /// through a lookup (design 5.15).
    static Map<String, ExportedCall> exportedCalls(
            ScriptClassLoader loader,
            String moduleName,
            List<ExportedFunction> exportedFunctions,
            JavaClasses javaClasses) {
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
                    var handle = MethodHandles.publicLookup().unreflect(method);
                    var callSite = new MutableCallSite(handle.asType(javaTypeOf(handle.type(), function, javaClasses)));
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

    /// Returns `methodType`, the type of the method the call site of `function` targets, with each class the host
    /// opened through a lookup, which the method holds as [Object] (design 5.15), in place of its carrier: a
    /// declared class, or a struct's primary record in `javaClasses`. The method of a function the host calls
    /// through conversions takes scalars, and keeps its type.
    private static MethodType javaTypeOf(MethodType methodType, ExportedFunction function, JavaClasses javaClasses) {
        if (function.typeWithoutRecord() != null) {
            return methodType;
        }
        var type =
                methodType.changeReturnType(javaClassOf(function.returnType(), methodType.returnType(), javaClasses));
        for (var index = 0; index < methodType.parameterCount(); index++) {
            var parameterClass =
                    javaClassOf(function.parameterTypes().get(index), methodType.parameterType(index), javaClasses);
            type = type.changeParameterType(index, parameterClass);
        }
        return type;
    }

    /// Returns the Java class of a value of `type` that generated code holds as `carrier`.
    private static Class<?> javaClassOf(Type type, Class<?> carrier, JavaClasses javaClasses) {
        if (carrier != Object.class) {
            return carrier;
        }
        return switch (type) {
            case JavaClassType(var declaredClass) -> declaredClass.javaClass();
            case NullableType(var base) -> javaClassOf(base, carrier, javaClasses);
            case StructType(var symbol) ->
                javaClasses
                        .structRecords()
                        .primaryRecord(symbol)
                        .<Class<?>>map(StructRecord::record)
                        .orElse(carrier);
            default -> carrier;
        };
    }

    /// Returns `call` if the host can call it.
    ///
    /// @throws IllegalArgumentException if it is a coroutine function, which only script code starts, or its
    ///     signature has a type that the host can neither pass nor receive, even converted (design 5.19)
    static ExportedCall.Callable callable(ExportedCall call) {
        return switch (call) {
            case ExportedCall.Callable callable -> callable;
            case ExportedCall.NotCallable(var function, var type) ->
                throw new IllegalArgumentException(notCallable(function, type));
        };
    }

    /// Returns why the host cannot call `function`: it is a coroutine function, whose handle's type is `type`, or
    /// `type` is the first type of its signature that cannot cross.
    private static String notCallable(ExportedFunction function, Type type) {
        if (type == CoroutineType.COROUTINE) {
            return "function '" + function.name() + "' is a coroutine: start it from script code";
        }
        var reason = type instanceof StructType ? "has no record" : "cannot cross to the host";
        return "function '" + function.name() + "' cannot be called from the host: its type '" + type.displayName()
                + "' " + reason + "; call it with Vm.console(), or see the VM's state with Vm.inspect()";
    }

    /// Returns why the host cannot take the exported function `functionName` of `functions`, those of the module
    /// `moduleName` compiled for the engine whose classes and records `forms` converts, through the host interface
    /// `functionalInterface`, as [#mismatch(String, ExportedFunction, Class, Method, HostForms, boolean)] tells it,
    /// with an exact result if `exactResult`; empty if it can. A compiled module answers with it before any VM
    /// installs it (design 5.19).
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, or `functions` has no
    ///     function `functionName`
    public static Optional<String> functionMismatch(
            String moduleName,
            List<ExportedFunction> functions,
            String functionName,
            Class<?> functionalInterface,
            HostForms forms,
            boolean exactResult) {
        var method = HostInterfaces.functionalMethod(
                functionalInterface, forms.classes().lookups());
        for (var function : functions) {
            if (function.name().equals(functionName)) {
                return Optional.ofNullable(
                        mismatch(moduleName, function, functionalInterface, method, forms, exactResult));
            }
        }
        throw noExportedFunction(moduleName, functionName);
    }

    /// Returns the error of a module that has no exported function `functionName`.
    static IllegalArgumentException noExportedFunction(String moduleName, String functionName) {
        return new IllegalArgumentException(
                "module '" + moduleName + "' has no exported function '" + functionName + "'");
    }

    /// Returns why the host cannot take the exported function `function` of the module `moduleName` through
    /// `method`, the method of the host interface `functionalInterface` (design 5.5, 5.19), or `null` if it can:
    /// the rules of `Vm.function`, which throws this text, and of `CompiledModule.functionMismatch`, which returns
    /// it. The host cannot call a coroutine function, nor one with a type that cannot cross. The method takes as
    /// many parameters as the function, and returns `void`, or a value if the function has one. Its types are
    /// those the interface gives them ([HostInterfaces#parameterTypes(Class, Method)]). A function whose types the
    /// typed paths carry (scalars, Java classes, structs with a primary record) needs each parameter to be exactly
    /// its JVM type (`int` for `i32`, the primary record for a struct), and the result too unless it is `void`; any
    /// other needs each to have a form as the method declares it ([HostForms]). With `exactResult`, the rules of
    /// `CompiledModule.exactFunctionMismatch`, the result must also reach the host whole: a `void` method takes no
    /// function with a value, and the result's form neither reads `null` ([HostForm#readsNull()]) nor loses one
    /// ([HostForm#dropsNull()]).
    static @Nullable String mismatch(
            String moduleName,
            ExportedFunction function,
            Class<?> functionalInterface,
            Method method,
            HostForms forms,
            boolean exactResult) {
        var typeThatCannotCross = function.typeThatCannotCross();
        if (typeThatCannotCross != null) {
            return notCallable(function, typeThatCannotCross);
        }
        var difference = difference(function, functionalInterface, method, forms, exactResult);
        return difference == null
                ? null
                : "cannot call function '" + function.name() + "' of module '" + moduleName + "' through "
                        + functionalInterface.getName() + ": " + difference;
    }

    /// Returns what differs between the signature of `function`, which the host can call, and that of `method`,
    /// or `null` if nothing does.
    private static @Nullable String difference(
            ExportedFunction function,
            Class<?> functionalInterface,
            Method method,
            HostForms forms,
            boolean exactResult) {
        var arity = function.parameterTypes().size();
        var count = method.getParameterCount();
        if (count != arity) {
            return "its method " + method.getName() + " takes " + count + (count == 1 ? " parameter" : " parameters")
                    + ", and the function " + arity;
        }
        var returnsVoid = method.getReturnType() == void.class;
        var hasValue = function.returnType() != BuiltinType.UNIT;
        if (!returnsVoid && !hasValue) {
            return "its method " + method.getName() + " returns a value, and the function none";
        }
        if (returnsVoid && hasValue && exactResult) {
            return "its method " + method.getName() + " returns void, and the function a value of type '"
                    + function.returnType().displayName() + "', which it would drop";
        }
        var parameterTypes = HostInterfaces.parameterTypes(functionalInterface, method);
        var resultType = HostInterfaces.returnType(functionalInterface, method);
        var typeDifference = function.typeWithoutRecord() == null
                ? typedDifference(function, parameterTypes, resultType, hostMethodType(function, forms.classes()))
                : convertedDifference(function, parameterTypes, resultType, forms);
        return typeDifference != null || returnsVoid || !exactResult
                ? typeDifference
                : inexactResult(function, resultType, forms);
    }

    /// Returns which parameter or result of `method`, of the arity of `function`, is not exactly of the JVM type
    /// `hostType` of the function's host call site, or `null` if none; its types are `parameterTypes` and
    /// `resultType`, as the interface sees them.
    private static @Nullable String typedDifference(
            ExportedFunction function,
            List<java.lang.reflect.Type> parameterTypes,
            java.lang.reflect.Type resultType,
            MethodType hostType) {
        for (var index = 0; index < hostType.parameterCount(); index++) {
            var parameterClass = HostForms.rawClassOf(parameterTypes.get(index));
            if (parameterClass != hostType.parameterType(index)) {
                return parameterName(function, index)
                        + mustBe(function.parameterTypes().get(index), hostType.parameterType(index), parameterClass);
            }
        }
        var result = HostForms.rawClassOf(resultType);
        return result == void.class || result == hostType.returnType()
                ? null
                : "the result" + mustBe(function.returnType(), hostType.returnType(), result);
    }

    /// Returns which parameter or result of `function`, whose Java types are `parameterTypes` and `resultType`,
    /// has no form as the method declares it ([HostForms]), with the reason, or `null` if none.
    private static @Nullable String convertedDifference(
            ExportedFunction function,
            List<java.lang.reflect.Type> parameterTypes,
            java.lang.reflect.Type resultType,
            HostForms forms) {
        try {
            forms.ofEach(
                    function.parameterTypes(),
                    parameterTypes,
                    HostForms.Direction.TO_SCRIPT,
                    index -> parameterName(function, index));
            if (resultType != void.class) {
                forms.ofEach(
                        List.of(function.returnType()),
                        List.of(resultType),
                        HostForms.Direction.TO_HOST,
                        _ -> "the result");
            }
            return null;
        } catch (IllegalArgumentException exception) {
            return exception.getMessage();
        }
    }

    /// Returns how the result of `function`, which crosses as `resultType`, would not reach the host whole: a
    /// form that can be or hold `null`, or that loses a `null`; `null` if it reaches it whole.
    private static @Nullable String inexactResult(
            ExportedFunction function, java.lang.reflect.Type resultType, HostForms forms) {
        var form = forms.of(function.returnType(), resultType, HostForms.Direction.TO_HOST);
        var what = "the result of type '" + function.returnType().displayName() + "' ";
        if (form.readsNull()) {
            return what + "can be or hold null as " + resultType.getTypeName();
        }
        if (form.dropsNull()) {
            return what + "loses a null as " + resultType.getTypeName()
                    + ": its Some(null) crosses as an empty Optional";
        }
        return null;
    }

    private static String mustBe(Type type, Class<?> hostClass, Class<?> other) {
        return " of type '" + type.displayName() + "' must be "
                + (type instanceof StructType ? "its primary record " : "") + hostClass.getName() + ", not "
                + other.getName();
    }

    /// Returns how messages name parameter `index` of `function`: `parameter 1 ('defs')`.
    static String parameterName(ExportedFunction function, int index) {
        return "parameter " + (index + 1) + " ('" + function.parameterNames().get(index) + "')";
    }

    /// Returns the JVM type of the host call site of `function`, whose types the typed paths carry, on an engine
    /// whose classes and records are `classes` (design 5.5): the type of its method, or of its host bridge, which
    /// takes and returns the primary record of each struct (milestone 4 design 8.3).
    private static MethodType hostMethodType(ExportedFunction function, JavaClasses classes) {
        var parameterClasses = new ArrayList<Class<?>>();
        for (var type : function.parameterTypes()) {
            parameterClasses.add(hostClassOf(type, classes));
        }
        return MethodType.methodType(hostClassOf(function.returnType(), classes), parameterClasses);
    }

    private static Class<?> hostClassOf(Type type, JavaClasses classes) {
        return switch (type) {
            case StructType(var symbol) ->
                classes.structRecords().recordsOf(symbol).getFirst().record();
            case NullableType(var base) -> FunctionSignature.jvmClassOf(base);
            default -> FunctionSignature.jvmClassOf(type);
        };
    }

    /// Returns an instance of the host interface `functionalInterface`, whose method is `method`, that calls the
    /// exported function `call` of the module `moduleName` through a host entry into the VM whose state
    /// is `entryState` (design 5.1). Its reference arguments of a non-null type are checked for `null`
    /// before the call enters script code. The method matches the function's signature
    /// ([#mismatch(String, ExportedFunction, Class, Method, HostForms, boolean)]).
    static <F> F typedEntryPoint(
            String moduleName,
            ExportedCall.Callable call,
            Class<F> functionalInterface,
            Method method,
            HostEntryState entryState) {
        var entry = withNullChecks(
                moduleName,
                call,
                HostEntry.wrap(
                        call.callSite().dynamicInvoker(),
                        entryState,
                        EntryPoint.function(moduleName, call.function().name())));
        if (method.getReturnType() == void.class) {
            entry = MethodHandles.dropReturn(entry);
        }
        // A method of a generic interface takes and returns the erasures of the types the function has.
        entry = entry.asType(MethodType.methodType(method.getReturnType(), method.getParameterTypes()));
        return PreparedProxy.prepared(functionalInterface, method, entry);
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
