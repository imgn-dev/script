package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.CharacterRange;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.constant.ConstantDescs;
import java.util.List;
import java.util.Objects;

/// Emits the code of an expression, which leaves the expression's value on the operand stack (nothing for a unit
/// expression). Dispatches by node family to the emitters of each kind of construct.
final class ExpressionEmitter {

    /// What [#positionFlags] returns for an expression that cannot trap.
    private static final int NO_POSITION = -1;

    private final EmissionContext context;
    private final StatementEmitter statements;
    private final ArithmeticEmitter arithmeticEmitter;
    private final ComparisonEmitter comparisonEmitter;
    private final LogicEmitter logicEmitter;
    private final PrintEmitter printEmitter;
    private final VariableEmitter variableEmitter;
    private final JavaEmitter javaEmitter;
    private final RegisterEmitter registerEmitter;
    private final CollectionEmitter collectionEmitter;

    ExpressionEmitter(EmissionContext context, StatementEmitter statements) {
        this.context = context;
        this.statements = statements;
        this.arithmeticEmitter = new ArithmeticEmitter(context, this);
        this.comparisonEmitter = new ComparisonEmitter(context, this);
        this.logicEmitter = new LogicEmitter(context, this);
        this.printEmitter = new PrintEmitter(context, this);
        this.variableEmitter = new VariableEmitter(context, this);
        this.javaEmitter = new JavaEmitter(context, this);
        this.registerEmitter = new RegisterEmitter(context, this);
        this.collectionEmitter = new CollectionEmitter(context, this);
    }

    VariableEmitter variables() {
        return variableEmitter;
    }

    JavaEmitter java() {
        return javaEmitter;
    }

    RegisterEmitter registers() {
        return registerEmitter;
    }

    CollectionEmitter collections() {
        return collectionEmitter;
    }

    /// Emits `expression`; one that can trap is recorded as a position of the method's code
    /// ([EmissionContext#endPosition]), so that a trap of its own code, or a frame stopped at a call of it, reports
    /// its span.
    void emit(BoundExpression expression) {
        var flags = positionFlags(expression);
        if (flags == NO_POSITION) {
            emitCode(expression);
            return;
        }
        var start = context.startPosition();
        emitCode(expression);
        context.endPosition(start, positionOf(expression), flags);
    }

    /// Returns the flags of the `CharacterRangeTable` entry of `expression`, if it can trap (design 5.6): a call,
    /// which an outer frame may stand at, is an invocation, another operation 0, `print` included; [#NO_POSITION]
    /// for an expression that cannot trap, such as a literal, a read of a local or a variable, or arithmetic that
    /// cannot overflow.
    private static int positionFlags(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Print _ -> 0;
            case BoundExpression.Invocation _ -> CharacterRange.FLAG_INVOKE;
            case BoundExpression.Binary binary -> ArithmeticEmitter.traps(binary.operator()) ? 0 : NO_POSITION;
            case BoundExpression.Unary unary -> ArithmeticEmitter.traps(unary.operator()) ? 0 : NO_POSITION;
            case BoundExpression.ColumnRead read -> read.checksIndex() ? 0 : NO_POSITION;
            case BoundExpression.Conversion _,
                    BoundExpression.JavaCallback _,
                    BoundExpression.JavaFieldRead _,
                    BoundExpression.RuntimeCall _,
                    BoundExpression.HelperCall _,
                    BoundExpression.NewStorage _,
                    BoundExpression.RecordAccessor _,
                    BoundExpression.RecordConstruction _ -> 0;
            default -> NO_POSITION;
        };
    }

    /// Returns the span a trap of `expression` reports, which starts on the line its code is attributed to: an
    /// operator's token, a Java method's call from its name on, as `javac` reports a method call, and any other
    /// expression's whole span.
    private static SourceSpan positionOf(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Binary binary -> binary.operatorSpan();
            case BoundExpression.Unary unary -> unary.operatorSpan();
            case BoundExpression.JavaCall call ->
                new SourceSpan(call.nameSpan().start(), call.span().end());
            default -> expression.span();
        };
    }

    private void emitCode(BoundExpression expression) {
        switch (expression) {
            case BoundExpression.Literal literal -> LiteralEmitter.emit(context, literal);
            case BoundExpression.Operation operation -> emitOperation(operation);
            case BoundExpression.Invocation invocation -> emitInvocation(invocation);
            case BoundExpression.ControlValue control -> emitControlValue(control);
            case BoundExpression.LocalRead read ->
                context.code()
                        .loadLocal(
                                JvmTypes.typeKindOf(read.type()),
                                context.slots().slotOf(read.variable()));
            case BoundExpression.ModuleVariableRead _,
                    BoundExpression.GlobalVariableRead _,
                    BoundExpression.HostArrayRead _ -> variableEmitter.emitVariableRead(expression);
            case BoundExpression.JavaFieldRead read -> javaEmitter.emitFieldRead(read);
            case BoundExpression.Lowered lowered -> emitLowered(lowered);
            case BoundExpression.Compound _, BoundExpression.CollectionExpression _, BoundExpression.Lambda _ ->
                throw new IllegalStateException(
                        "code generation reached an expression lowering removes: " + expression);
            case BoundExpression.ErrorExpression error ->
                throw new IllegalStateException("code generation reached an erroneous expression at " + error.span());
        }
    }

    private void emitLowered(BoundExpression.Lowered lowered) {
        switch (lowered) {
            case BoundExpression.RegisterRead read -> registerEmitter.emitRead(read);
            case BoundExpression.GlobalScalarRead read -> variableEmitter.emitRead(read);
            case BoundExpression.RecordAccessor accessor -> javaEmitter.emitRecordAccessor(accessor);
            case BoundExpression.RecordConstruction construction -> javaEmitter.emitRecordConstruction(construction);
            case BoundExpression.SwitchValue switchValue ->
                statements.controlFlow().emitSwitch(switchValue);
            case BoundExpression.RuntimeCall call -> collectionEmitter.emitRuntimeCall(call);
            case BoundExpression.EmptyStorage empty -> collectionEmitter.emitEmptyStorage(empty);
            case BoundExpression.HelperCall call -> collectionEmitter.emitHelperCall(call);
            case BoundExpression.NewStorage storage -> collectionEmitter.emitNewStorage(storage);
            case BoundExpression.ColumnRead read -> collectionEmitter.emitColumnRead(read);
            case BoundExpression.NewFunctionValue _, BoundExpression.CaptureRead _ ->
                LambdaEmitter.emit(context, this, lowered);
        }
    }

    private void emitOperation(BoundExpression.Operation operation) {
        switch (operation) {
            case BoundExpression.Unary unary -> emitUnary(unary);
            case BoundExpression.Binary binary -> emitBinary(binary);
            case BoundExpression.Conversion conversion -> emitConversion(conversion);
            case BoundExpression.JavaWidening widening -> javaEmitter.emitWidening(widening);
            case BoundExpression.JavaCallback callback -> javaEmitter.emitCallback(callback);
            case BoundExpression.Interpolation interpolation ->
                throw new IllegalStateException("an interpolation is lowered before emission: " + interpolation);
        }
    }

    private void emitInvocation(BoundExpression.Invocation invocation) {
        switch (invocation) {
            case BoundExpression.Print print -> printEmitter.emitPrint(print);
            case BoundExpression.Call call -> emitCall(call);
            case BoundExpression.ValueCall call -> emitValueCall(call);
            case BoundExpression.BuiltinCall call -> emitBuiltinCall(call);
            case BoundExpression.HostFunctionCall call -> emitHostFunctionCall(call);
            case BoundExpression.SubscriptionCall call -> emitSubscriptionCall(call);
            case BoundExpression.CoroutineInvocation coroutine -> emitCoroutineInvocation(coroutine);
            case BoundExpression.CoroutineCall call -> emitCoroutineCall(call);
            case BoundExpression.JavaNew construction -> javaEmitter.emitNew(construction);
            case BoundExpression.JavaCall call -> javaEmitter.emitCall(call);
            case BoundExpression.OperatorCall _, BoundExpression.UnaryOperatorCall _ ->
                throw new IllegalStateException("an operator call is lowered before emission: " + invocation);
        }
    }

    /// Emits a call of a host function: the arguments, left to right, then an `invokedynamic` through the
    /// function's call site, attributed to the line of the call so that a trap raised by the function reports
    /// it. The instruction is named after the function's path, with each `.` replaced by `$` (plan amendment
    /// 1). A raise of an event is one through the VM's call site of the event (milestone 6 design 9.4), named
    /// `events$` and the event's path.
    private void emitHostFunctionCall(BoundExpression.HostFunctionCall call) {
        for (var argument : call.arguments()) {
            emit(argument);
        }
        context.markLine(call.span());
        LinkageRequest request = call.isRaise()
                ? new LinkageRequest.Event(call.eventPath(), call.signature())
                : new LinkageRequest.GlobalFunction(call.path(), call.signature());
        RuntimeReferences.invokeHostFunction(
                context, request, VariableEmitter.constantNameOf(call.path()), JvmTypes.methodTypeOf(call.signature()));
    }

    /// Emits a subscription or a cancellation (milestone 6 design 9.3), attributed to the line of the call: the
    /// installation's subscriber of the event, then the handler, and its `subscribe`; or the subscription and its
    /// `cancel`. Neither runs script code nor traps.
    private void emitSubscriptionCall(BoundExpression.SubscriptionCall call) {
        if (call.member() == BoundExpression.SubscriptionMember.SUBSCRIBE) {
            RuntimeReferences.loadEventSubscriber(context, new LinkageRequest.EventSubscriber(call.eventPath()));
        }
        // Stack: [subscriber].
        emit(call.operand());
        // Stack: [subscriber,] handler or subscription.
        context.markLine(call.span());
        var member = call.member() == BoundExpression.SubscriptionMember.SUBSCRIBE
                ? CompilerRuntime.EVENT_SUBSCRIBER_SUBSCRIBE
                : CompilerRuntime.SUBSCRIPTION_CANCEL;
        RuntimeReferences.invokeVirtual(context.code(), member);
    }

    /// Emits a call of a function: the arguments, left to right, then a static call of its method, or for a
    /// function of another module an `invokedynamic` of its script call site, or for a function another module
    /// published, one of the call site of its global path (milestone 6 design 7.2), attributed to the line of the
    /// call.
    private void emitCall(BoundExpression.Call call) {
        for (var argument : call.arguments()) {
            emit(argument);
        }
        context.markLine(call.span());
        var function = call.function();
        var path = function.globalPath();
        if (path != null) {
            var signature = new ScriptFunctionSignature(function.parameterTypes(), function.returnType());
            RuntimeReferences.invokePublishedFunction(
                    context,
                    new LinkageRequest.GlobalFunction(path, signature),
                    context.descriptors().of(function));
            return;
        }
        var module = function.module();
        if (module != null && !module.equals(context.moduleName())) {
            emitCallInto(module, function);
            return;
        }
        context.code()
                .invokestatic(
                        context.moduleClass(),
                        FunctionEmitter.methodNameOf(function),
                        context.descriptors().of(function));
    }

    private void emitCoroutineInvocation(BoundExpression.CoroutineInvocation coroutine) {
        switch (coroutine) {
            case BoundExpression.Start start -> emitStart(start);
            case BoundExpression.JoinResult result ->
                Objects.requireNonNull(context.resumeMethod(), "a join outside a coroutine")
                        .emitJoinResult(result);
        }
    }

    /// Emits `start f(args)` (milestone 10 design 4.1): the starter of the module whose code starts it, the
    /// arguments, left to right, then the call of `f`'s start method, attributed to the line of the `start`: a
    /// static call for a function of the module, or one through its script call site for an imported one. The
    /// starting module is the unit's, or the module whose scope a console snippet is compiled in.
    private void emitStart(BoundExpression.Start start) {
        var scopeModule = context.scopeModule();
        var startingModule = scopeModule == null ? context.moduleName() : scopeModule;
        RuntimeReferences.loadCoroutineStarter(
                context, new LinkageRequest.CoroutineStarter(startingModule, start.owned()));
        // Stack: starter, arguments; then the handle.
        for (var argument : start.arguments()) {
            emit(argument);
        }
        context.markLine(start.span());
        var function = start.function();
        var module = function.module();
        if (module != null && !module.equals(context.moduleName())) {
            emitCallInto(module, function);
            return;
        }
        context.code()
                .invokestatic(
                        context.moduleClass(),
                        FunctionEmitter.methodNameOf(function),
                        context.descriptors().of(function));
    }

    /// Emits a member of a coroutine's handle (milestone 10 design 2.5): the handle, then its `done` or its
    /// `cancel`, which run no script code.
    private void emitCoroutineCall(BoundExpression.CoroutineCall call) {
        emit(call.operand());
        context.markLine(call.span());
        var member = call.member() == BoundExpression.CoroutineMember.DONE
                ? CompilerRuntime.COROUTINE_HANDLE_DONE
                : CompilerRuntime.COROUTINE_HANDLE_CANCEL;
        RuntimeReferences.invokeVirtual(context.code(), member);
    }

    /// Emits the call of `function` of the module `module`, which is not the unit's: through the console's call site
    /// of its method if it is the module a console snippet is compiled in, private or not, which disabling the
    /// module retargets (milestone 9 design 5.2); otherwise through its script call site, never by its class
    /// (milestone 6 design 6.6).
    private void emitCallInto(String module, FunctionSymbol function) {
        var methodName = FunctionEmitter.methodNameOf(function);
        var descriptor = context.descriptors().of(function);
        if (module.equals(context.scopeModule())) {
            RuntimeReferences.invokeModuleMethod(
                    context, new LinkageRequest.ModuleMethod(module, methodName, descriptor));
        } else {
            RuntimeReferences.invokeScriptFunction(
                    context, new LinkageRequest.ImportedFunction(module, methodName, descriptor));
        }
    }

    /// Emits a call through a function value (milestone 6 design 2.3): the callee, whose target is read while
    /// the value stays under it as the call's first argument, then the arguments, left to right, then
    /// `invokeExact` of the target, attributed to the line of the call. A compound result's other scalars come
    /// back through the return registers, read by the caller after the call, as for a call of a function of the
    /// module.
    private void emitValueCall(BoundExpression.ValueCall call) {
        var code = context.code();
        emit(call.callee());
        // Stack: function value, function value.
        code.dup();
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.FUNCTION_VALUE_TARGET);
        // Stack: function value, method handle.
        code.swap();
        // Stack: method handle, function value.
        for (var argument : call.arguments()) {
            emit(argument);
        }
        context.markLine(call.span());
        var type = context.descriptors().ofValueCall(call.functionType());
        context.linkage().recordValueCall(type);
        RuntimeReferences.invokeFunctionValue(code, type);
    }

    /// Emits a call of a built-in: the receiver and arguments, left to right, then the helper or the inline code,
    /// attributed to the line of the call so that a trap in a helper reports it. A function of `random` has the
    /// VM's generator as its receiver, pushed first; a helper returning a compound value takes the VM's return
    /// registers first.
    private void emitBuiltinCall(BoundExpression.BuiltinCall call) {
        emitOperandsOf(call);
        context.markLine(call.span());
        switch (call.function().compilation()) {
            // A metered compile calls the metered entry point of a helper whose work grows with its strings
            // (milestone 8 design 4.3).
            case BuiltinFunction.Helper(var member) -> RuntimeReferences.invokeRuntime(context, member);
            case BuiltinFunction.ArrayHelper(var member) -> RuntimeReferences.invokeRuntime(context, member);
            // Stack: the generator, then the arguments.
            case BuiltinFunction.GeneratorMethod(var member) -> RuntimeReferences.invokeVirtual(context.code(), member);
            // Stack: the registers, then the arguments.
            case BuiltinFunction.CompoundHelper(var member) -> RuntimeReferences.invokeRuntime(context, member);
            case BuiltinFunction.Inline inline -> emitInline(inline);
        }
    }

    /// Emits what a call of a built-in takes on the stack: a long interpolation's array; or what the helper takes
    /// first, if anything, then the receiver, if any, and the arguments.
    private void emitOperandsOf(BoundExpression.BuiltinCall call) {
        switch (call.function().compilation()) {
            case BuiltinFunction.ArrayHelper _ -> {
                emitStringArray(call.arguments());
                return;
            }
            case BuiltinFunction.GeneratorMethod _ -> RuntimeReferences.loadRandomGenerator(context);
            case BuiltinFunction.CompoundHelper _ -> RuntimeReferences.loadReturnRegisters(context);
            case BuiltinFunction.Helper _, BuiltinFunction.Inline _ -> {
                // Nothing comes before the receiver and the arguments.
            }
        }
        for (var argument : call.arguments()) {
            emit(argument);
        }
    }

    /// Emits the instructions of a built-in compiled inline, its operands on the stack. A switch expression, which
    /// the compiler checks covers every constant, gives the code builder back.
    private void emitInline(BuiltinFunction.Inline inline) {
        var code = context.code();
        var _ = switch (inline) {
            // `x != x` for NaN: `fcmpl` of x with itself gives -1 for NaN and 0 otherwise, which `ineg` makes 1 or 0.
            case IS_NAN -> code.dup().fcmpl().ineg();
            // Stack: long -> int, its low 32 bits.
            case LONG_LOW_BITS -> code.l2i();
            // Stack: double -> float, rounded to nearest.
            case DOUBLE_TO_NEAREST_F32 -> code.d2f();
            // A short, byte or char is already an int on the stack.
            case INT_UNCHANGED -> code;
            case INT_WRAPPING_ADD,
                    INT_WRAPPING_SUBTRACT,
                    INT_WRAPPING_MULTIPLY,
                    INT_WRAPPING_NEGATE,
                    LONG_WRAPPING_ADD,
                    LONG_WRAPPING_SUBTRACT,
                    LONG_WRAPPING_MULTIPLY,
                    LONG_WRAPPING_NEGATE -> code.with(OperatorInstruction.of(wrappingInstruction(inline)));
        };
    }

    /// Returns the instruction of a wrapping form of `math`: the JVM's integer instructions keep the low bits of the
    /// exact result, which is the wrapping result.
    private static Opcode wrappingInstruction(BuiltinFunction.Inline inline) {
        return switch (inline) {
            case INT_WRAPPING_ADD -> Opcode.IADD;
            case INT_WRAPPING_SUBTRACT -> Opcode.ISUB;
            case INT_WRAPPING_MULTIPLY -> Opcode.IMUL;
            case INT_WRAPPING_NEGATE -> Opcode.INEG;
            case LONG_WRAPPING_ADD -> Opcode.LADD;
            case LONG_WRAPPING_SUBTRACT -> Opcode.LSUB;
            case LONG_WRAPPING_MULTIPLY -> Opcode.LMUL;
            case LONG_WRAPPING_NEGATE -> Opcode.LNEG;
            default -> throw new IllegalArgumentException("not a wrapping form: " + inline);
        };
    }

    /// Emits a new `String[]` holding the values of `elements`, evaluated left to right.
    private void emitStringArray(List<BoundExpression> elements) {
        var code = context.code();
        code.loadConstant(elements.size());
        code.anewarray(ConstantDescs.CD_String);
        for (var index = 0; index < elements.size(); index++) {
            code.dup();
            code.loadConstant(index);
            emit(elements.get(index));
            code.aastore();
        }
    }

    /// Emits `i32(x)`, `i64(x)`, `f32(x)` and `string(x)`; a conversion to the operand's own type was lowered away.
    /// The conversions of an `i64` to `i32` and of an `f32` to `i64` call helpers that trap out of range, on the
    /// conversion's line.
    private void emitConversion(BoundExpression.Conversion conversion) {
        var operand = conversion.operand();
        emit(operand);
        var code = context.code();
        var fromLong = operand.type() == BuiltinType.I64;
        switch (conversion.target()) {
            case F32 -> {
                if (fromLong) {
                    code.l2f();
                } else {
                    code.i2f();
                }
            }
            case I32 -> {
                if (fromLong) {
                    context.markLine(conversion.span());
                    RuntimeReferences.invokeStatic(code, CompilerRuntime.LONG_TO_I32);
                } else {
                    code.f2i();
                }
            }
            case I64 -> {
                if (operand.type() == BuiltinType.F32) {
                    context.markLine(conversion.span());
                    RuntimeReferences.invokeStatic(code, CompilerRuntime.LONG_FROM_F32);
                } else {
                    code.i2l();
                }
            }
            case STRING -> RuntimeReferences.invokeRuntime(context, textFormOf(operand.type()));
            default -> throw new IllegalArgumentException("not a conversion target: " + conversion.target());
        }
    }

    private static CompilerRuntime.RuntimeMember textFormOf(Type type) {
        if (type == BuiltinType.I32) {
            return CompilerRuntime.TEXT_FORM_OF_I32;
        }
        if (type == BuiltinType.I64) {
            return CompilerRuntime.TEXT_FORM_OF_I64;
        }
        return type == BuiltinType.F32 ? CompilerRuntime.TEXT_FORM_OF_F32 : CompilerRuntime.TEXT_FORM_OF_BOOL;
    }

    private void emitControlValue(BoundExpression.ControlValue control) {
        var controlFlow = statements.controlFlow();
        switch (control) {
            case BoundExpression.BlockValue block -> controlFlow.emitBlock(block.block());
            case BoundExpression.IfValue ifValue -> controlFlow.emitIf(ifValue.arms(), ifValue.elseBlock());
            case BoundExpression.MatchValue match -> throw new IllegalStateException("not lowered: " + match);
        }
    }

    private void emitUnary(BoundExpression.Unary unary) {
        if (LogicEmitter.handles(unary.operator())) {
            logicEmitter.emitNot(unary);
        } else {
            arithmeticEmitter.emitPrefix(unary);
        }
    }

    private void emitBinary(BoundExpression.Binary binary) {
        if (ArithmeticEmitter.handles(binary.operator())) {
            arithmeticEmitter.emitBinary(binary);
        } else if (ComparisonEmitter.handles(binary.operator())) {
            comparisonEmitter.emitComparison(binary);
        } else {
            logicEmitter.emitBinary(binary);
        }
    }
}
