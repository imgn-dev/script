package be.imgn.script.internal.compiler;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.LambdaForm;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.syntax.EventHandler;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.vm.DeepLayoutFingerprint;
import be.imgn.script.internal.vm.ModuleStateSchema.Capture;
import be.imgn.script.internal.vm.ModuleStateSchema.Handler;
import be.imgn.script.internal.vm.ModuleStateSchema.Lambda;
import be.imgn.script.internal.vm.ModuleStateSchema.MethodRef;
import be.imgn.script.internal.vm.ModuleStateSchema.NamedFunction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Builds the function table of a module's state schema (milestone 7 design 7.3): its named functions, methods
/// and operators, every lambda literal and its declared handlers, each with its identity (milestone 6 design
/// 1.6), its function type, its method and its deep layout fingerprint.
final class FunctionTable {

    /// Joins a capture's name and a scalar's path in the name of a capture scalar, as lowering names it.
    private static final String PATH_SEPARATOR = "$";

    private final String moduleName;
    private final DeepLayoutFingerprint fingerprints;
    private final Layouts layouts = new Layouts();

    FunctionTable(String moduleName, DeepLayoutFingerprint fingerprints) {
        this.moduleName = moduleName;
        this.fingerprints = fingerprints;
    }

    /// Returns the module initialiser, then the named functions, methods and operators of `module`, in source
    /// order.
    List<NamedFunction> namedFunctions(BoundModule module) {
        var functions = new ArrayList<NamedFunction>();
        functions.add(initializer());
        for (var function : module.functions()) {
            var symbol = function.symbol();
            if (symbol.eventPath() == null) {
                var type = new FunctionType(symbol.parameterTypes(), symbol.returnType());
                functions.add(new NamedFunction(
                        CanonicalSyntax.identityOf(moduleName, symbol),
                        type,
                        symbol.exported(),
                        methodOf(symbol),
                        signatureFingerprint(type)));
            }
        }
        return functions;
    }

    /// Returns the module initialiser, the enclosing function of the lambdas written at the top level, in the
    /// constants and in the fields' defaults (milestone 6 design 1.6).
    private NamedFunction initializer() {
        var type = new FunctionType(List.of(), BuiltinType.UNIT);
        return new NamedFunction(
                FunctionIdentity.function(moduleName, ScriptStacks.INITIALIZER_FUNCTION_NAME),
                type,
                false,
                new MethodRef(ScriptStacks.INITIALIZER_METHOD_NAME, ModuleClassEmitter.initializerType()),
                signatureFingerprint(type));
    }

    /// Returns every lambda literal of `module`, in source order.
    List<Lambda> lambdas(BoundModule module) {
        var lambdas = new ArrayList<Lambda>();
        for (var lambda : module.lambdas()) {
            var captures = new ArrayList<Capture>();
            for (var capture : lambda.captures()) {
                captures.add(new Capture(
                        capture.variable().name(), capture.variable().type()));
            }
            var captureLayout = captureLayoutOf(captures);
            lambdas.add(new Lambda(
                    CanonicalSyntax.identityOf(moduleName, lambda),
                    lambda.type(),
                    captures,
                    captureLayout,
                    valueMethodOf(lambda),
                    fingerprints.ofFunction(lambda.type(), captures, captureLayout)));
        }
        return lambdas;
    }

    /// Returns the declared handlers of `module`, in source order, whose syntax `syntax` holds.
    List<Handler> handlers(BoundModule module, ModuleSyntax syntax) {
        var handlerSyntax = handlerSyntaxOf(syntax);
        var handlers = new ArrayList<Handler>();
        for (var function : module.functions()) {
            var symbol = function.symbol();
            var eventPath = symbol.eventPath();
            if (eventPath != null) {
                var type = new FunctionType(symbol.parameterTypes(), BuiltinType.UNIT);
                var written = Objects.requireNonNull(
                        handlerSyntax.get(handlerKey(eventPath, symbol.handlerOrdinal())), "the handler's syntax");
                handlers.add(new Handler(
                        CanonicalSyntax.identityOf(moduleName, symbol),
                        eventPath,
                        type,
                        CanonicalSyntax.handlerFingerprintOf(moduleName, symbol.parameterTypes(), written),
                        methodOf(symbol),
                        signatureFingerprint(type)));
            }
        }
        return handlers;
    }

    /// Returns the syntax of each declared handler of `syntax`, by event path and ordinal among the module's
    /// handlers of the event, numbered from 1 in source order as the checker numbers them. Only looked up.
    private static Map<String, EventHandler> handlerSyntaxOf(ModuleSyntax syntax) {
        var ordinals = new HashMap<String, Integer>();
        var handlers = new HashMap<String, EventHandler>();
        for (var item : syntax.items()) {
            if (item instanceof EventHandler handler) {
                var ordinal = ordinals.merge(handler.path(), 1, Integer::sum);
                handlers.put(handlerKey(handler.path(), ordinal), handler);
            }
        }
        return handlers;
    }

    private static String handlerKey(String eventPath, int ordinal) {
        return eventPath + "#" + ordinal;
    }

    private static MethodRef methodOf(FunctionSymbol symbol) {
        return new MethodRef(symbol.methodName(), ModuleClassEmitter.methodTypeOf(symbol));
    }

    /// Returns the method a value of `lambda` calls, or `null` if it has no value form: an inlined lambda is
    /// compiled into its member's loop, and a direct one is called with its captures as parameters.
    private static @Nullable MethodRef valueMethodOf(LambdaSymbol lambda) {
        var form = lambda.form();
        if (form == LambdaForm.INLINED || form == LambdaForm.DIRECT) {
            return null;
        }
        return new MethodRef(lambda.methodName(), ModuleClassEmitter.valueCallTypeOf(lambda.type()));
    }

    private long signatureFingerprint(FunctionType type) {
        return fingerprints.ofFunction(type, List.of(), new CaptureShape(List.of(), List.of(), List.of(), List.of()));
    }

    /// Returns the physical layout of `captures` (milestone 6 design 2.1), as lowering lays a value's captures
    /// out: each capture as its scalars, in capture order, each scalar taking the next entry of the array of
    /// its kind, named after the capture and the scalar's path; a counted scalar is a counted reference
    /// capture.
    private CaptureShape captureLayoutOf(List<Capture> captures) {
        var intNames = new ArrayList<String>();
        var floatNames = new ArrayList<String>();
        var longNames = new ArrayList<String>();
        var referenceNames = new ArrayList<String>();
        var counted = new ArrayList<Integer>();
        for (var capture : captures) {
            var compound = Layouts.isCompound(capture.type());
            for (var scalar : layouts.layoutOf(capture.type()).scalars()) {
                var name = compound ? capture.name() + PATH_SEPARATOR + scalar.path() : capture.name();
                if (scalar.type() instanceof CountedType) {
                    counted.add(referenceNames.size());
                }
                namesOf(scalar.kind(), intNames, floatNames, longNames, referenceNames)
                        .add(name);
            }
        }
        return new CaptureShape(intNames, floatNames, longNames, referenceNames, counted);
    }

    private static List<String> namesOf(
            ScalarKind kind,
            List<String> intNames,
            List<String> floatNames,
            List<String> longNames,
            List<String> referenceNames) {
        return switch (kind) {
            case INT -> intNames;
            case FLOAT -> floatNames;
            case LONG -> longNames;
            case REFERENCE -> referenceNames;
        };
    }
}
