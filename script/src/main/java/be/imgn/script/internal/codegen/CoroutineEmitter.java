package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.CanonicalSyntax;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CoroutineFrameLayout;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.syntax.SourceSpan;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.attribute.MethodParametersAttribute;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// Generates the two methods of a coroutine function (milestone 10 design 4.1, 4.3):
///
/// - the **start method** `f$start(CoroutineStarter, P...)CoroutineFrame`, which `start f(...)` calls: it creates
///   the coroutine from the function's resume slot, writes the parameters into its frame and starts it;
/// - the **resume method** `f$$resume(CoroutineFrame)I`, the state machine: a `tableswitch` on the frame's state
///   jumps to the body, after the parameters are reloaded, for state 0, or to the reload block of a suspension,
///   which reloads its live set and jumps to the code after it. Each `wait` spills its live set into the frame,
///   records the wait and returns [CoroutineFrame#SUSPENDED]; the end of the body, and each `return`, returns
///   [CoroutineFrame#FINISHED].
///
/// A suspended frame holds what its counted slots reference (design 4.3): the start method retains each counted
/// parameter as it writes it, which copies a pinned storage and a scoped function value; a spill and a reload
/// move a counted local's reference, the slot cleared once reloaded. So the resume method owns its counted
/// parameters in slots of its pool, which the cleanup handler releases on a trap and each end of the body
/// releases.
///
/// The reload blocks follow the body, inside the range of the cleanup handler, so that they know the slots the body
/// gave its locals: each local keeps its slot and its `LocalVariableTable` entry, so a debugger shows the coroutine's
/// locals by name after a resume as before it.
final class CoroutineEmitter {

    /// The slot of the resume method's one parameter, the frame.
    private static final int FRAME_SLOT = 0;

    /// The name of the frame parameter, and of the start method's first parameter.
    private static final String FRAME_NAME = "frame";

    private static final String STARTER_NAME = "starter";

    /// The parameters whose spills a step of the start method's entry weight covers.
    private static final int PARAMETERS_PER_STEP = 16;

    /// The name of the linkage constant of a resume slot, after its function's.
    private static final String RESUME_SLOT_SUFFIX = "$slot";

    private CoroutineEmitter() {}

    /// Returns whether `body`, a lowered block, holds a suspension at any depth: a loop with that body keeps no
    /// JVM local across iterations but its frame variables, and charges its iterations by chunks (design 4.3).
    static boolean suspends(BoundBlock body) {
        var found = new boolean[1];
        new BoundTreeWalker(
                        statement -> {
                            if (statement instanceof BoundStatement.Suspend) {
                                found[0] = true;
                            }
                        },
                        _ -> {})
                .walk(new BoundStatement.BlockStatement(body));
        return found[0];
    }

    /// Emits the start and resume methods of `function`, a lowered coroutine function whose frame is `frame`.
    static void emit(
            ClassBuilder classBuilder, ClassContext classContext, BoundFunction function, CoroutineFrameLayout frame) {
        emitStartMethod(classBuilder, classContext, function, frame);
        emitResumeMethod(classBuilder, classContext, function, frame);
    }

    /// Returns the linkage request of the resume slot of `function`, a coroutine function of the module
    /// `moduleName` whose frame is `frame`.
    private static LinkageRequest.CoroutineSlot resumeSlotOf(
            String moduleName, BoundFunction function, CoroutineFrameLayout frame) {
        var symbol = function.symbol();
        var identity = CanonicalSyntax.identityOf(moduleName, symbol);
        return new LinkageRequest.CoroutineSlot(
                FunctionIdentity.coroutine(identity.module(), identity.name()),
                symbol.resumeMethodName(),
                MethodDescriptors.resumeType(),
                frame.shape(),
                frame.fingerprint());
    }

    /// Emits the start method: `starter.create(resumeSlot, ints, floats, references)`, with the number of the
    /// result's scalars of each kind (design 4.6), the parameters stored into the frame, then
    /// `starter.start(frame)`, whose handle it returns. In a metered compile it is metered, as an exported
    /// function is, with the depth of its own frame: the resume method it reaches through the scheduler charges
    /// its own.
    private static void emitStartMethod(
            ClassBuilder classBuilder, ClassContext classContext, BoundFunction function, CoroutineFrameLayout frame) {
        var symbol = function.symbol();
        var access = symbol.exported() ? ClassFile.ACC_PUBLIC : ClassFile.ACC_PRIVATE;
        var parameterInfos = new ArrayList<MethodParameterInfo>();
        parameterInfos.add(MethodParameterInfo.ofParameter(Optional.of(STARTER_NAME), 0));
        for (var parameter : function.parameters()) {
            parameterInfos.add(MethodParameterInfo.ofParameter(Optional.of(parameter.name()), 0));
        }
        classBuilder.withMethod(
                symbol.methodName(),
                classContext.descriptors().of(symbol),
                access | ClassFile.ACC_STATIC,
                method -> method.with(MethodParametersAttribute.of(parameterInfos))
                        .withCode(code -> emitStartBody(code, classContext, function, frame)));
    }

    private static void emitStartBody(
            CodeBuilder code, ClassContext classContext, BoundFunction function, CoroutineFrameLayout frame) {
        var context = classContext.newMethodContext(code, 1);
        var slots = context.slots();
        slots.enterBlock();
        for (var parameter : function.parameters()) {
            slots.declare(parameter);
        }
        var frameSlot = slots.reserve(TypeKind.REFERENCE);
        var metering = context.metering();
        if (metering != null) {
            context.enterMeter(startWeight(function), FrameSizeEstimate.units(function.parameters(), List.of()));
        }
        var resumeSlot = resumeSlotOf(context.moduleName(), function, frame);
        // Stack: starter, resume slot, the result's scalars of each kind.
        code.aload(0);
        RuntimeReferences.loadLinkageEntry(
                code,
                context.linkage().indexOf(resumeSlot),
                function.symbol().name() + RESUME_SLOT_SUFFIX,
                CompilerRuntime.FUNCTION_SLOT);
        var result = context.descriptors().layouts().layoutOf(function.symbol().returnType());
        code.loadConstant(result.kindCount(ScalarKind.INT));
        code.loadConstant(result.kindCount(ScalarKind.FLOAT));
        code.loadConstant(result.kindCount(ScalarKind.LONG));
        code.loadConstant(result.kindCount(ScalarKind.REFERENCE));
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_STARTER_CREATE);
        code.astore(frameSlot);
        var frameSlots = FrameSlots.of(frame);
        for (var parameter : function.parameters()) {
            if (frameSlots.holds(parameter)) {
                frameSlots.emitParameterStore(code, frameSlot, parameter, slots.slotOf(parameter));
            }
        }
        // Stack: starter, frame; then the handle.
        code.aload(0);
        code.aload(frameSlot);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_STARTER_START);
        context.leaveMeter();
        code.areturn();
        slots.exitBlock();
    }

    /// Returns the entry weight of the start method of `function`, in steps: one, and one more per 16 parameters,
    /// whose spills take at most 16 bytes each, so that the weight covers a step per 256 bytes of its code.
    private static int startWeight(BoundFunction function) {
        return 1 + function.parameters().size() / PARAMETERS_PER_STEP;
    }

    /// Emits the resume method.
    private static void emitResumeMethod(
            ClassBuilder classBuilder, ClassContext classContext, BoundFunction function, CoroutineFrameLayout frame) {
        var parameterInfos = List.of(MethodParameterInfo.ofParameter(Optional.of(FRAME_NAME), 0));
        classBuilder.withMethod(
                function.symbol().resumeMethodName(),
                MethodDescriptors.resumeType(),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC,
                method -> method.with(MethodParametersAttribute.of(parameterInfos))
                        .withCode(code -> new ResumeMethod(code, classContext, function, frame).emit()));
    }

    /// The resume method of a coroutine function being emitted: the state of its emission that the body's
    /// suspensions and returns share.
    static final class ResumeMethod {

        private final CodeBuilder code;
        private final EmissionContext context;
        private final BoundFunction function;
        private final FrameSlots frameSlots;

        /// The suspensions emitted so far, whose reload blocks follow the body.
        private final List<ResumePoint> resumePoints = new ArrayList<>();

        private ResumeMethod(
                CodeBuilder code, ClassContext classContext, BoundFunction function, CoroutineFrameLayout frame) {
            this.code = code;
            this.context = classContext.newMethodContext(code, FRAME_SLOT + 1);
            this.function = function;
            this.frameSlots = FrameSlots.of(frame);
        }

        private void emit() {
            context.emitResumeMethod(this);
            var symbol = function.symbol();
            code.localVariable(
                    FRAME_SLOT, FRAME_NAME, CompilerRuntime.COROUTINE_FRAME, code.startLabel(), code.endLabel());
            // The switch, and a fault of the entry, carry the line of the declaration.
            context.markLine(symbol.nameSpan());
            var metering = context.metering();
            if (metering != null) {
                context.enterMeter(metering.entryWeight(symbol), metering.depthWeight(symbol));
            }
            var slots = context.slots();
            slots.enterBlock();
            CleanupHandlerEmitter.emit(context, function.body(), countedParameters(), () -> {
                for (var parameter : function.parameters()) {
                    slots.declare(parameter);
                }
                emitStateMachine();
            });
            slots.exitBlock();
        }

        /// Returns the scalars of the parameters that are counted references, which the resume method owns in slots
        /// of its pool (design 4.3): the start method retained them, and the body's end releases them.
        private List<LocalVariable> countedParameters() {
            var counted = new ArrayList<LocalVariable>();
            for (var parameter : function.parameters()) {
                if (parameter.type() instanceof CountedType && frameSlots.holds(parameter)) {
                    counted.add(parameter);
                }
            }
            return counted;
        }

        /// Emits the switch on the frame's state, the parameters' reload, the body and the reload blocks.
        private void emitStateMachine() {
            var states = suspensionsOf(function);
            var reloads = new ArrayList<Label>();
            for (var state = 1; state <= states; state++) {
                reloads.add(code.newLabel());
            }
            var body = code.newLabel();
            if (states > 0) {
                emitStateSwitch(body, reloads);
            }
            code.labelBinding(body);
            emitParameterReload();
            new StatementEmitter(context).controlFlow().emitBlock(function.body());
            if (function.body().completesNormally()) {
                emitFinish();
                context.returned();
            }
            for (var point : resumePoints) {
                emitReloadBlock(point, reloads.get(point.state() - 1));
            }
        }

        /// Emits the `tableswitch` on the frame's state: 0 goes to `body`, state `k` to its reload block, the `k`-th
        /// of `reloads`.
        private void emitStateSwitch(Label body, List<Label> reloads) {
            var cases = new ArrayList<SwitchCase>();
            cases.add(SwitchCase.of(0, body));
            for (var state = 1; state <= reloads.size(); state++) {
                cases.add(SwitchCase.of(state, reloads.get(state - 1)));
            }
            // Stack: the state.
            code.aload(FRAME_SLOT);
            RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_FRAME_STATE);
            // No other state exists: a frame's state is only ever one of its suspensions'.
            code.tableswitch(0, reloads.size(), body, cases);
        }

        /// Emits the reload of the parameters that are frame variables, which the start method stored; each
        /// parameter's scope starts after it.
        private void emitParameterReload() {
            var slots = context.slots();
            for (var parameter : function.parameters()) {
                if (frameSlots.holds(parameter)) {
                    frameSlots.emitReload(code, FRAME_SLOT, parameter, slots.slotOf(parameter));
                }
                slots.startScope(parameter);
            }
        }

        /// Emits `suspend` (milestone 10 design 4.3, 4.5): its operand, the spill of its live set, the record
        /// of its wait, whose value the method returns, then the place its reload block goes on from. A join
        /// records its wait first, and goes on at once, without a spill, when the coroutine it joins has
        /// finished.
        void emitSuspend(BoundStatement.Suspend suspend, ExpressionEmitter expressions) {
            var operand = suspend.operand();
            var joins =
                    suspend.form() == BoundStatement.WaitForm.HANDLE || suspend.form() == BoundStatement.WaitForm.CALL;
            var ticks = suspend.form() == BoundStatement.WaitForm.TICKS;
            var operandSlot = operand == null ? -1 : emitOperand(operand, joins, ticks, expressions);
            context.markLine(suspend.span());
            var resume = code.newLabel();
            if (joins) {
                // Stack: frame, state, the coroutine joined, whether it is owned; then whether to go on at once.
                code.aload(FRAME_SLOT);
                code.loadConstant(suspend.state());
                code.aload(operandSlot);
                code.loadConstant(suspend.form() == BoundStatement.WaitForm.CALL ? 1 : 0);
                RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_FRAME_JOIN);
                code.ifne(resume);
            }
            var slots = context.slots();
            for (var variable : suspend.liveSet()) {
                for (var scalar : variable.scalars()) {
                    frameSlots.emitSpill(code, FRAME_SLOT, scalar, slots.slotOf(scalar));
                }
            }
            if (suspend.checksPins()) {
                // Stack: frame, line.
                code.aload(FRAME_SLOT);
                code.loadConstant(context.lineOf(suspend.span()));
                RuntimeReferences.invokeStatic(code, CompilerRuntime.BORROW_CHECKS_CHECK_SUSPENSION);
            }
            if (joins) {
                // Stack: SUSPENDED, which the join recorded.
                code.loadConstant(CoroutineFrame.SUSPENDED);
            } else {
                emitWait(operandSlot, ticks, suspend.state());
            }
            context.leaveMeter();
            code.ireturn();
            context.returned();
            code.labelBinding(resume);
            resumePoints.add(new ResumePoint(
                    suspend.state(), suspend.liveSet(), resume, context.activeChunks(), suspend.span()));
        }

        /// Emits `operand`, the operand of a suspension, which `joins` or counts `ticks`, into a local, and
        /// returns its slot: a handle, a count of ticks widened to a `long`, or seconds.
        private int emitOperand(BoundExpression operand, boolean joins, boolean ticks, ExpressionEmitter expressions) {
            expressions.emit(operand);
            TypeKind kind;
            if (joins) {
                kind = TypeKind.REFERENCE;
            } else if (ticks) {
                kind = TypeKind.LONG;
                if (operand.type() == BuiltinType.I32) {
                    code.i2l();
                }
            } else {
                kind = TypeKind.FLOAT;
            }
            var slot = context.slots().reserve(kind);
            code.storeLocal(kind, slot);
            return slot;
        }

        /// Emits the record of `wait next`, `wait seconds` or, `ticks`, `wait n ticks`, at state `state`, the
        /// seconds or the count in `operandSlot`, `-1` for `wait next`.
        private void emitWait(int operandSlot, boolean ticks, int state) {
            // Stack: frame, state[, seconds or count]; then what the method returns.
            code.aload(FRAME_SLOT);
            code.loadConstant(state);
            if (ticks) {
                code.lload(operandSlot);
                RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_FRAME_SUSPEND_TICKS);
            } else if (operandSlot >= 0) {
                code.fload(operandSlot);
                RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_FRAME_SUSPEND_FOR);
            } else {
                RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_FRAME_SUSPEND_NEXT);
            }
        }

        /// Emits `value`, the value of a `return`, and its store into the frame as the coroutine's result
        /// (design 4.6): the result's first scalar, the return registers holding the others; a value without a
        /// scalar, a call at most, is only emitted.
        void emitResult(BoundExpression value, ExpressionEmitter expressions) {
            var kind = JvmTypes.typeKindOf(value.type());
            if (kind == TypeKind.VOID) {
                expressions.emit(value);
                return;
            }
            // Stack: frame, value.
            code.aload(FRAME_SLOT);
            expressions.emit(value);
            var member = switch (kind) {
                case FLOAT -> CompilerRuntime.COROUTINE_FRAME_FINISH_FLOAT;
                case LONG -> CompilerRuntime.COROUTINE_FRAME_FINISH_LONG;
                case REFERENCE -> CompilerRuntime.COROUTINE_FRAME_FINISH_REFERENCE;
                default -> CompilerRuntime.COROUTINE_FRAME_FINISH_INT;
            };
            RuntimeReferences.invokeVirtual(code, member);
        }

        /// Emits `result`, the result of the child the `wait f(args)` before it joined (design 4.6): its first
        /// scalar, which the take returns, the others written into the return registers; or the end of the join
        /// alone for a result without scalars.
        void emitJoinResult(BoundExpression.JoinResult result) {
            var layout = context.descriptors().layouts().layoutOf(result.type());
            code.aload(FRAME_SLOT);
            if (layout.scalarCount() == 0) {
                RuntimeReferences.invokeVirtual(code, CompilerRuntime.COROUTINE_FRAME_END_JOIN);
                return;
            }
            var first = layout.scalars().getFirst();
            var take = switch (first.kind()) {
                case INT -> CompilerRuntime.COROUTINE_FRAME_TAKE_RESULT_INT;
                case FLOAT -> CompilerRuntime.COROUTINE_FRAME_TAKE_RESULT_FLOAT;
                case LONG -> CompilerRuntime.COROUTINE_FRAME_TAKE_RESULT_LONG;
                case REFERENCE -> CompilerRuntime.COROUTINE_FRAME_TAKE_RESULT_REFERENCE;
            };
            RuntimeReferences.invokeVirtual(code, take);
            if (first.kind() == ScalarKind.REFERENCE) {
                code.checkcast(first.jvmClass());
            }
        }

        /// Emits the end of the coroutine's body, or a `return`: [CoroutineFrame#FINISHED], once a metered method
        /// gave back its depth.
        void emitFinish() {
            var slots = context.slots();
            for (var parameter : countedParameters()) {
                // Stack: the parameter, then `null`, which its slot holds once released; a `return` left by the
                // cleanup of its blocks finds `null` there already.
                var slot = slots.slotOf(parameter);
                code.aload(slot);
                RuntimeReferences.invokeStatic(code, CollectionEmitter.releaseOf(slots.storageClassOf(slot)));
                code.astore(slot);
            }
            context.leaveMeter();
            // Stack: FINISHED.
            code.loadConstant(CoroutineFrame.FINISHED);
            code.ireturn();
        }

        /// Emits the reload block `label` of `point`: its live set reloaded, the chunks of its enclosing metered
        /// loops started again, then a jump to the code after its suspension.
        private void emitReloadBlock(ResumePoint point, Label label) {
            code.labelBinding(label);
            context.markLine(point.span());
            var slots = context.slots();
            for (var variable : point.liveSet()) {
                for (var scalar : variable.scalars()) {
                    frameSlots.emitReload(code, FRAME_SLOT, scalar, slots.slotOf(scalar));
                }
            }
            for (var chunks : point.chunks()) {
                MeterEmitter.restartChunks(code, chunks);
            }
            code.goto_(point.resume());
        }

        /// Returns the number of suspensions of `function`'s lowered body.
        private static int suspensionsOf(BoundFunction function) {
            var count = new int[1];
            new BoundTreeWalker(
                            statement -> {
                                if (statement instanceof BoundStatement.Suspend) {
                                    count[0]++;
                                }
                            },
                            _ -> {})
                    .walk(new BoundStatement.BlockStatement(function.body()));
            return count[0];
        }
    }

    /// A suspension the body emitted, which its reload block goes back to.
    ///
    /// @param state its state index
    /// @param liveSet the frame variables its spill stored, which its reload block loads
    /// @param resume the code after its suspension
    /// @param chunks the chunks of its enclosing metered loops, outermost first
    /// @param span the `wait`'s span
    private record ResumePoint(
            int state,
            List<CoroutineFrameLayout.FrameVariable> liveSet,
            Label resume,
            List<MeterEmitter.Chunks> chunks,
            SourceSpan span) {

        ResumePoint {
            liveSet = List.copyOf(liveSet);
            chunks = List.copyOf(chunks);
        }
    }

    /// The slots of a coroutine's frame variables in the frame's `int`, `float`, `long` and reference arrays (design
    /// 4.2), as [CoroutineFrameLayout#shape()] numbers them.
    private record FrameSlots(Map<LocalVariable, Integer> slots) {

        static FrameSlots of(CoroutineFrameLayout frame) {
            var slots = new IdentityHashMap<LocalVariable, Integer>();
            var ints = 0;
            var floats = 0;
            var longs = 0;
            var references = 0;
            for (var variable : frame.variables()) {
                for (var scalar : variable.scalars()) {
                    var slot = switch (JvmTypes.typeKindOf(scalar.type())) {
                        case INT, BOOLEAN -> ints++;
                        case FLOAT -> floats++;
                        case LONG -> longs++;
                        default -> references++;
                    };
                    slots.put(scalar, slot);
                }
            }
            return new FrameSlots(slots);
        }

        boolean holds(LocalVariable variable) {
            return slots.containsKey(variable);
        }

        /// Emits the store of `parameter`, a scalar of a parameter of the start method in the JVM local
        /// `local`, into its frame slot: a counted reference retained, for the frame owns it (design 4.3),
        /// which copies a pinned storage and a scoped function value.
        void emitParameterStore(CodeBuilder code, int frameLocal, LocalVariable parameter, int local) {
            var kind = JvmTypes.typeKindOf(parameter.type());
            // Stack: frame, frame slot, value (retained if counted).
            code.aload(frameLocal);
            code.loadConstant(slotOf(parameter));
            code.loadLocal(kind, local);
            if (parameter.type() instanceof CountedType) {
                RuntimeReferences.invokeStatic(
                        code, CollectionEmitter.onStorage(CompilerRuntime.COLUMN_STORAGE_RETAIN, parameter.type()));
            }
            RuntimeReferences.invokeVirtual(code, storeOf(kind));
        }

        /// Emits the store of `variable`, in the JVM local `local`, into its frame slot: a move for a counted
        /// reference, whose holder the frame becomes until the reload moves it back (design 4.3).
        void emitSpill(CodeBuilder code, int frameLocal, LocalVariable variable, int local) {
            var kind = JvmTypes.typeKindOf(variable.type());
            // Stack: frame, frame slot, value.
            code.aload(frameLocal);
            code.loadConstant(slotOf(variable));
            code.loadLocal(kind, local);
            RuntimeReferences.invokeVirtual(code, storeOf(kind));
        }

        /// Emits the load of `variable` from its frame slot into the JVM local `local`.
        void emitReload(CodeBuilder code, int frameLocal, LocalVariable variable, int local) {
            var kind = JvmTypes.typeKindOf(variable.type());
            // Stack: frame, frame slot; then the value.
            code.aload(frameLocal);
            code.loadConstant(slotOf(variable));
            RuntimeReferences.invokeVirtual(code, readOf(kind));
            if (kind == TypeKind.REFERENCE) {
                var jvmClass = JvmTypes.descriptorOf(variable.type());
                if (!jvmClass.equals(ConstantDescs.CD_Object)) {
                    code.checkcast(jvmClass);
                }
            }
            code.storeLocal(kind, local);
        }

        private int slotOf(LocalVariable variable) {
            var slot = slots.get(variable);
            if (slot == null) {
                throw new IllegalStateException("not a frame variable: " + variable);
            }
            return slot;
        }

        private static RuntimeMember storeOf(TypeKind kind) {
            return switch (kind) {
                case INT, BOOLEAN -> CompilerRuntime.COROUTINE_FRAME_STORE_INT;
                case FLOAT -> CompilerRuntime.COROUTINE_FRAME_STORE_FLOAT;
                case LONG -> CompilerRuntime.COROUTINE_FRAME_STORE_LONG;
                default -> CompilerRuntime.COROUTINE_FRAME_STORE_REFERENCE;
            };
        }

        private static RuntimeMember readOf(TypeKind kind) {
            return switch (kind) {
                case INT, BOOLEAN -> CompilerRuntime.COROUTINE_FRAME_INT_SLOT;
                case FLOAT -> CompilerRuntime.COROUTINE_FRAME_FLOAT_SLOT;
                case LONG -> CompilerRuntime.COROUTINE_FRAME_LONG_SLOT;
                default -> CompilerRuntime.COROUTINE_FRAME_REFERENCE_SLOT;
            };
        }
    }
}
