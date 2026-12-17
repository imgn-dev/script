package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.ExportedFunction;
import be.imgn.script.internal.host.BoxedScalars;
import be.imgn.script.internal.host.HostForm;
import be.imgn.script.internal.host.HostForms;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Type;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Calls from the host of exported functions whose signatures hold types the typed paths of design 5.5 and 5.16 do
/// not cover (design 5.19): collections, `Option`s, enums without fields, structs with records nested in them. The
/// host's arguments are written into the scalars of the function's own method, collections into new storages the
/// call holds; the function runs through its host call site, which targets that method, inside a host entry that
/// reads its result's return registers right after it returns; the result is then read into new Java objects and
/// its storages released.
final class ConvertedCalls {

    private static final MethodHandle READ_RESULT;
    private static final MethodHandle TO_HOST;
    private static final MethodHandle RELEASE_ARGUMENTS;
    private static final MethodHandle WRITE_ARGUMENTS;
    private static final MethodType BOXED_CALL_TYPE = MethodType.methodType(Object.class, Object[].class);

    static {
        try {
            var lookup = MethodHandles.lookup();
            READ_RESULT = lookup.findVirtual(
                    ResultRegisters.class, "read", MethodType.methodType(BoxedScalars.class, Object.class));
            TO_HOST = lookup.findVirtual(
                    ResultReader.class, "toHost", MethodType.methodType(Object.class, BoxedScalars.class));
            RELEASE_ARGUMENTS = lookup.findStatic(
                    ConvertedCalls.class,
                    "releaseArguments",
                    MethodType.methodType(Object.class, Throwable.class, Object.class, Object[].class));
            WRITE_ARGUMENTS = lookup.findVirtual(
                    ArgumentWriter.class, "write", MethodType.methodType(Object[].class, Object[].class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private ConvertedCalls() {}

    /// Returns an instance of the host interface `functionalInterface`, whose method is `method`, that calls the
    /// exported function `call` of the module `moduleName`, whose host call site targets its own method, through a
    /// host entry into the VM whose state is `entryState`: each argument crossing as the method's parameter type
    /// declares it, the result as its return type does, or discarded for `void`.
    ///
    /// @throws IllegalArgumentException if the method's arity is not the function's, a parameter or the result
    ///     cannot cross as the method declares it, or the method returns a value of a function that has none
    static <F> F typedEntryPoint(
            String moduleName,
            HostCalls.ExportedCall.Callable call,
            Class<F> functionalInterface,
            Method method,
            HostEntryState entryState,
            HostForms forms,
            HostForm.Shapes shapes) {
        HostWarmUp.ensureDone();
        var function = call.function();
        var through = "cannot call function '" + function.name() + "' of module '" + moduleName + "' through "
                + functionalInterface.getName() + ": ";
        var arity = function.parameterTypes().size();
        if (method.getParameterCount() != arity) {
            throw new IllegalArgumentException(through + "its method " + method.getName() + " takes "
                    + method.getParameterCount() + " parameters, and the function " + arity);
        }
        var discardsResult = method.getReturnType() == void.class;
        if (!discardsResult && function.returnType() == BuiltinType.UNIT) {
            throw new IllegalArgumentException(
                    through + "its method " + method.getName() + " returns a value, and the function none");
        }
        List<HostForm> parameterForms;
        @Nullable HostForm resultForm;
        try {
            parameterForms = forms.ofEach(
                    function.parameterTypes(),
                    List.of(method.getGenericParameterTypes()),
                    HostForms.Direction.TO_SCRIPT,
                    index -> parameterName(function, index));
            resultForm = discardsResult
                    ? null
                    : forms.ofEach(
                                    List.of(function.returnType()),
                                    List.of(method.getGenericReturnType()),
                                    HostForms.Direction.TO_HOST,
                                    _ -> "its result")
                            .getFirst();
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(through + exception.getMessage(), exception);
        }
        var handle = converted(moduleName, call, parameterForms, resultForm, entryState, forms.layouts(), shapes)
                .asCollector(Object[].class, arity)
                .asType(MethodType.methodType(method.getReturnType(), method.getParameterTypes()));
        return PreparedProxy.prepared(functionalInterface, method, handle);
    }

    /// Calls the exported function `call` of the module `moduleName`, whose host call site targets its own method,
    /// with `arguments` in their default forms, through a host entry into the VM whose state is `entryState`;
    /// returns its result in its default form ([HostForms]), or `null` for a function without a value.
    ///
    /// @throws IllegalArgumentException if the number of arguments differs from the function's, or a parameter or
    ///     the result cannot cross
    static @Nullable Object call(
            String moduleName,
            HostCalls.ExportedCall.Callable call,
            @Nullable Object[] arguments,
            HostEntryState entryState,
            HostForms forms,
            HostForm.Shapes shapes) {
        var function = call.function();
        var arity = function.parameterTypes().size();
        if (arguments.length != arity) {
            throw new IllegalArgumentException("function '" + function.name() + "' of module '" + moduleName
                    + "' takes " + arity + (arity == 1 ? " argument" : " arguments") + ", not " + arguments.length);
        }
        var objects = new ArrayList<java.lang.reflect.Type>();
        for (var index = 0; index < arity; index++) {
            objects.add(Object.class);
        }
        List<HostForm> parameterForms;
        @Nullable HostForm resultForm;
        try {
            parameterForms = forms.ofEach(
                    function.parameterTypes(),
                    objects,
                    HostForms.Direction.TO_SCRIPT,
                    index -> parameterName(function, index));
            resultForm = function.returnType() == BuiltinType.UNIT
                    ? null
                    : forms.ofEach(
                                    List.of(function.returnType()),
                                    List.<java.lang.reflect.Type>of(Object.class),
                                    HostForms.Direction.TO_HOST,
                                    _ -> "the result")
                            .getFirst();
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                    "cannot call function '" + function.name() + "' of module '" + moduleName + "': "
                            + exception.getMessage(),
                    exception);
        }
        var boxedCall = converted(moduleName, call, parameterForms, resultForm, entryState, forms.layouts(), shapes)
                .bindTo(arguments);
        // A proxy calls the handle without the engine's Java code catching Throwable, as HostCalls.call does.
        Supplier<?> supplier = MethodHandleProxies.asInterfaceInstance(Supplier.class, boxedCall);
        return supplier.get();
    }

    private static String parameterName(ExportedFunction function, int index) {
        return "parameter " + (index + 1) + " ('" + function.parameterNames().get(index) + "')";
    }

    /// Returns the handle `(Object[] arguments)Object` that writes `arguments` with `parameterForms`, calls `call`
    /// through a host entry, reads its result with `resultForm` (`null` to discard it), releases its storages and
    /// those of the arguments, and returns it.
    private static MethodHandle converted(
            String moduleName,
            HostCalls.ExportedCall.Callable call,
            List<HostForm> parameterForms,
            @Nullable HostForm resultForm,
            HostEntryState entryState,
            Layouts layouts,
            HostForm.Shapes shapes) {
        var function = call.function();
        var invoker = call.callSite().dynamicInvoker();
        var methodType = invoker.type();
        var spread =
                invoker.asSpreader(Object[].class, methodType.parameterCount()).asType(BOXED_CALL_TYPE);
        var registers = new ResultRegisters(entryState.registers(), layouts, function.returnType());
        var core = MethodHandles.filterReturnValue(spread, READ_RESULT.bindTo(registers));
        var entry = HostEntry.wrap(core, entryState, EntryPoint.function(moduleName, function.name()));
        var converted = MethodHandles.filterReturnValue(entry, TO_HOST.bindTo(new ResultReader(resultForm)));
        var guarded = MethodHandles.tryFinally(converted, RELEASE_ARGUMENTS);
        var writer =
                new ArgumentWriter(function, moduleName, parameterForms, methodType.parameterList(), layouts, shapes);
        return MethodHandles.filterArguments(guarded, 0, WRITE_ARGUMENTS.bindTo(writer));
    }

    // The methods below are package-private, not private, because only their method handles use them.

    /// Releases the storages among `scalars`, the arguments of a call, which the call held, and returns `result`
    /// (`throwable` is rethrown by the handle).
    static @Nullable Object releaseArguments(
            @Nullable Throwable throwable, @Nullable Object result, @Nullable Object[] scalars) {
        releaseStorages(scalars);
        return result;
    }

    private static void releaseStorages(@Nullable Object[] scalars) {
        for (var scalar : scalars) {
            if (scalar instanceof ColumnStorage storage) {
                ColumnStorage.release(storage);
            } else if (scalar instanceof MapStorage storage) {
                MapStorage.release(storage);
            }
        }
    }

    private static int[] consecutive(int count) {
        var slots = new int[count];
        for (var index = 0; index < count; index++) {
            slots[index] = index;
        }
        return slots;
    }

    /// The reader of a call's result from its JVM result and the return registers (design 4.1), right after the
    /// call returns: register `k` of a kind holds the `k`-th scalar of that kind after the first.
    static final class ResultRegisters {

        private final ReturnRegisters registers;
        private final List<ScalarKind> kinds;

        ResultRegisters(ReturnRegisters registers, Layouts layouts, Type type) {
            this.registers = registers;
            var kinds = new ArrayList<ScalarKind>();
            if (type != BuiltinType.UNIT) {
                for (var scalar : layouts.layoutOf(type).scalars()) {
                    kinds.add(scalar.kind());
                }
            }
            this.kinds = List.copyOf(kinds);
        }

        BoxedScalars read(@Nullable Object first) {
            var scalars = new ArrayList<@Nullable Object>(kinds.size());
            if (kinds.isEmpty()) {
                return BoxedScalars.of(scalars);
            }
            scalars.add(first);
            var next = new int[ScalarKind.values().length];
            for (var kind : kinds.subList(1, kinds.size())) {
                var register = next[kind.position()]++;
                scalars.add(
                        switch (kind) {
                            case INT -> registers.getInt(register);
                            case FLOAT -> registers.getFloat(register);
                            case LONG -> registers.getLong(register);
                            case REFERENCE -> registers.takeReference(register);
                        });
            }
            return BoxedScalars.of(scalars);
        }
    }

    /// The reader of a call's result into the host's form, which then releases the result's storages: the call's
    /// result is owned (design 4.3), and the host keeps a copy.
    static final class ResultReader {

        private final @Nullable HostForm form;

        ResultReader(@Nullable HostForm form) {
            this.form = form;
        }

        @Nullable
        Object toHost(BoxedScalars result) {
            try {
                return form == null ? null : form.read(result, consecutive(result.size()), 0);
            } finally {
                releaseStorages(result.values());
            }
        }
    }

    /// The writer of the host's arguments into the scalars of a function's method, each collection into a new
    /// storage held once, by the call.
    static final class ArgumentWriter {

        private final ExportedFunction function;
        private final String moduleName;
        private final List<HostForm> forms;
        private final List<Class<?>> scalarClasses;
        private final List<int[]> slots;
        private final HostForm.Shapes shapes;

        ArgumentWriter(
                ExportedFunction function,
                String moduleName,
                List<HostForm> forms,
                List<Class<?>> scalarClasses,
                Layouts layouts,
                HostForm.Shapes shapes) {
            this.function = function;
            this.moduleName = moduleName;
            this.forms = List.copyOf(forms);
            this.scalarClasses = List.copyOf(scalarClasses);
            this.shapes = shapes;
            var slots = new ArrayList<int[]>();
            var offset = 0;
            for (var type : function.parameterTypes()) {
                var count = layouts.layoutOf(type).scalarCount();
                var parameterSlots = new int[count];
                for (var index = 0; index < count; index++) {
                    parameterSlots[index] = offset + index;
                }
                slots.add(parameterSlots);
                offset += count;
            }
            this.slots = List.copyOf(slots);
        }

        @Nullable
        Object[] write(@Nullable Object[] arguments) {
            var scalars = BoxedScalars.neutral(scalarClasses);
            var written = false;
            try {
                for (var index = 0; index < forms.size(); index++) {
                    var what = "argument " + (index + 1) + " ('"
                            + function.parameterNames().get(index) + "') of function '" + function.name()
                            + "' of module '" + moduleName + "'";
                    forms.get(index).write(arguments[index], scalars, slots.get(index), 0, shapes, what);
                }
                written = true;
                return scalars.values();
            } finally {
                if (!written) {
                    releaseStorages(scalars.values());
                }
            }
        }
    }
}
