package be.imgn.script.internal.runtime;

import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.DiscontinuedInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The provenance analysis of the sandbox audit (milestone 5 design 8.3): which arrays a method's array instructions
/// read and write. Generated code may index only the columns of storages, which the column accessors return, and the
/// read-only arrays of maps (`removed`, `hashes`, `index`), which it may load from but never store into; and it may
/// store only into columns and into the `String` arrays it creates for interpolation; never into an array a Java
/// method returned or a parameter holds, which may be a host's.
///
/// The analysis runs forward over the method's control flow, flow-sensitive for the operand stack and the locals,
/// each word of which is a [Provenance]: a column, a read-only column, a text array the method created with
/// `anewarray`, or anything else, parameters included. A store into a local sets the local's value from that
/// instruction on, and a load
/// pushes it. Where paths join, equal values stay and different ones become [Provenance#OTHER]. The lattice is
/// finite and every transfer monotone, so the analysis ends; it assumes nothing about how the emitter reuses local
/// slots. An exception handler starts with the locals of every instruction its range covers, before and after it,
/// and one word on the stack.
///
/// Once the values are stable, each `iaload`, `faload`, `baload` and `aaload` needs a column or a read-only column
/// under its index, each `iastore`, `fastore` and `bastore` a column under its index and value, and each `aastore` a
/// column or a text
/// array. An array instruction no path reaches is a violation too, and so is every array instruction of code the
/// analysis cannot follow: a stack that underflows or whose height differs where paths join, a local outside the
/// method's, a path that runs off the end of the code, `jsr` or `ret`. Code without array instructions is left to
/// the verifier. The other array instructions are rejected by the audit itself.
final class ArrayProvenance {

    /// The words of a `long` or a `double`, on the stack or in the locals.
    private static final int WIDE = 2;

    /// The words each operator instruction pops and pushes, by opcode.
    private static final Map<Opcode, StackEffect> OPERATOR_EFFECTS = operatorEffects();

    private final String methodName;
    private final List<String> violations;
    private final List<Instruction> instructions = new ArrayList<>();
    private final CodeAttribute code;

    /// The index of each instruction by its offset in the code, through which labels are found.
    private final Map<Integer, Integer> indexesByOffset = new HashMap<>();

    private final List<ExceptionCatch> handlers = new ArrayList<>();
    private final int maxLocals;

    /// The frame at the start of each instruction, by index; `null` for an instruction not reached yet.
    private final List<@Nullable ProvenanceFrame> frames = new ArrayList<>();

    private final ArrayDeque<Integer> pending = new ArrayDeque<>();
    private boolean malformed;

    private ArrayProvenance(MethodModel method, CodeAttribute code, List<String> violations) {
        this.methodName = method.methodName().stringValue();
        this.violations = violations;
        this.code = code;
        this.maxLocals = code.maxLocals();
        handlers.addAll(code.exceptionHandlers());
        index(code.elementList());
    }

    /// Adds to `violations` a description of every array instruction of `code`, the code of `method`, that the
    /// provenance of its array does not admit or that the analysis cannot follow.
    static void audit(MethodModel method, CodeAttribute code, List<String> violations) {
        var analysis = new ArrayProvenance(method, code, violations);
        analysis.analyse();
        if (analysis.malformed) {
            Collections.fill(analysis.frames, null);
        }
        analysis.checkArrayInstructions();
    }

    /// Lists the instructions in order, each by its offset in the code. Labels, line numbers and the other
    /// pseudo-instructions do not change values.
    private void index(List<CodeElement> elements) {
        var offset = 0;
        for (var element : elements) {
            if (element instanceof Instruction instruction) {
                indexesByOffset.put(offset, instructions.size());
                instructions.add(instruction);
                frames.add(null);
                offset += instruction.sizeInBytes();
            }
        }
    }

    /// Computes the frame at the start of every reachable instruction, until no frame changes.
    private void analyse() {
        if (instructions.isEmpty()) {
            malformed = true;
            return;
        }
        merge(0, new ProvenanceFrame(Collections.nCopies(maxLocals, Provenance.OTHER), List.of()));
        while (!pending.isEmpty() && !malformed) {
            var index = pending.pop();
            var before = frameAt(index);
            var after = before.copy();
            var instruction = instructions.get(index);
            apply(instruction, after);
            malformed |= after.isMalformed();
            mergeIntoHandlers(index, before, after);
            for (var successor : successorsOf(index, instruction)) {
                merge(successor, after);
            }
        }
    }

    private ProvenanceFrame frameAt(int index) {
        var frame = frames.get(index);
        if (frame == null) {
            throw new IllegalStateException("no frame at instruction " + index);
        }
        return frame;
    }

    /// Joins `incoming` into the frame at the start of instruction `index`, and queues that instruction if its frame
    /// changed.
    private void merge(int index, ProvenanceFrame incoming) {
        if (index >= instructions.size()) {
            malformed = true;
            return;
        }
        var current = frames.get(index);
        if (current == null) {
            frames.set(index, incoming.copy());
            pending.push(index);
            return;
        }
        if (current.stackHeight() != incoming.stackHeight()) {
            malformed = true;
        } else if (current.join(incoming)) {
            pending.push(index);
        }
    }

    /// Passes the locals of instruction `index`, before and after it, to every handler whose range covers it.
    private void mergeIntoHandlers(int index, ProvenanceFrame before, ProvenanceFrame after) {
        for (var handler : handlers) {
            var start = labelIndex(handler.tryStart());
            var end = labelIndex(handler.tryEnd());
            if (start <= index && index < end) {
                var handlerIndex = labelIndex(handler.handler());
                merge(handlerIndex, before.atHandler());
                merge(handlerIndex, after.atHandler());
            }
        }
    }

    private int labelIndex(Label label) {
        var index = indexesByOffset.get(code.labelToBci(label));
        if (index == null) {
            malformed = true;
            return instructions.size();
        }
        return index;
    }

    /// Returns the instructions that may run after instruction `index`: the next one, and those it branches to.
    private List<Integer> successorsOf(int index, Instruction instruction) {
        var successors = new ArrayList<Integer>();
        switch (instruction) {
            case BranchInstruction branch -> {
                successors.add(labelIndex(branch.target()));
                if (branch.opcode() != Opcode.GOTO && branch.opcode() != Opcode.GOTO_W) {
                    successors.add(index + 1);
                }
            }
            case TableSwitchInstruction table -> addSwitchTargets(table.defaultTarget(), table.cases(), successors);
            case LookupSwitchInstruction lookup -> addSwitchTargets(lookup.defaultTarget(), lookup.cases(), successors);
            case ReturnInstruction _, ThrowInstruction _, DiscontinuedInstruction _ -> {
                // No instruction of this method runs after it.
            }
            default -> successors.add(index + 1);
        }
        return successors;
    }

    private void addSwitchTargets(Label defaultTarget, List<SwitchCase> cases, List<Integer> successors) {
        successors.add(labelIndex(defaultTarget));
        for (var switchCase : cases) {
            successors.add(labelIndex(switchCase.target()));
        }
    }

    /// Changes `frame` as `instruction` changes the operand stack and the locals.
    private void apply(Instruction instruction, ProvenanceFrame frame) {
        switch (instruction) {
            case LoadInstruction _, StoreInstruction _, IncrementInstruction _ -> applyLocal(instruction, frame);
            case ArrayLoadInstruction _,
                    ArrayStoreInstruction _,
                    NewPrimitiveArrayInstruction _,
                    NewReferenceArrayInstruction _,
                    NewMultiArrayInstruction _ -> applyArray(instruction, frame);
            case InvokeInstruction invoke -> applyInvoke(invoke, frame);
            case InvokeDynamicInstruction invoke -> applyCall(invoke.typeSymbol(), Provenance.OTHER, frame);
            case FieldInstruction field -> applyField(field, frame);
            case StackInstruction stack -> applyStack(stack.opcode(), frame);
            case DiscontinuedInstruction _ -> malformed = true;
            default -> applyValue(instruction, frame);
        }
    }

    private void applyLocal(Instruction instruction, ProvenanceFrame frame) {
        switch (instruction) {
            case LoadInstruction load -> {
                if (load.typeKind() == TypeKind.REFERENCE) {
                    frame.push(frame.local(load.slot()));
                } else {
                    frame.pushOther(load.typeKind().slotSize());
                }
            }
            case StoreInstruction store -> {
                if (store.typeKind() == TypeKind.REFERENCE) {
                    frame.setLocal(store.slot(), frame.pop());
                } else {
                    frame.pop(store.typeKind().slotSize());
                    frame.setOther(store.slot(), store.typeKind().slotSize());
                }
            }
            case IncrementInstruction increment -> frame.setOther(increment.slot(), 1);
            default -> throw new IllegalStateException("not a local instruction: " + instruction);
        }
    }

    private static void applyArray(Instruction instruction, ProvenanceFrame frame) {
        switch (instruction) {
            case ArrayLoadInstruction load -> {
                frame.pop(2);
                frame.pushOther(load.typeKind().slotSize());
            }
            case ArrayStoreInstruction store -> frame.pop(store.typeKind().slotSize() + 2);
            case NewPrimitiveArrayInstruction _ -> {
                frame.pop(1);
                frame.pushOther(1);
            }
            case NewReferenceArrayInstruction newArray -> {
                frame.pop(1);
                var isText = newArray.componentType().asSymbol().equals(ConstantDescs.CD_String);
                frame.push(isText ? Provenance.TEXT_ARRAY : Provenance.OTHER);
            }
            case NewMultiArrayInstruction newArray -> {
                frame.pop(newArray.dimensions());
                frame.pushOther(1);
            }
            default -> throw new IllegalStateException("not an array instruction: " + instruction);
        }
    }

    /// A call of a column accessor pushes a column, a call of a read-only accessor a read-only column; any other call
    /// pushes a value of other provenance.
    private static void applyInvoke(InvokeInstruction invoke, ProvenanceFrame frame) {
        var member = CompilerRuntime.findMember(
                invoke.owner().asSymbol(), invoke.name().stringValue(), invoke.typeSymbol());
        var result = Provenance.OTHER;
        if (member.filter(CompilerRuntime.COLUMN_ACCESSORS::contains).isPresent()) {
            result = Provenance.COLUMN;
        } else if (member.filter(CompilerRuntime.READ_ONLY_COLUMN_ACCESSORS::contains)
                .isPresent()) {
            result = Provenance.READ_ONLY_COLUMN;
        }
        if (invoke.opcode() != Opcode.INVOKESTATIC) {
            frame.pop(1);
        }
        applyCall(invoke.typeSymbol(), result, frame);
    }

    /// Pops the arguments of a call of type `type`, then pushes its result, if any, of provenance `result`.
    private static void applyCall(MethodTypeDesc type, Provenance result, ProvenanceFrame frame) {
        var argumentWords = 0;
        for (var parameter : type.parameterList()) {
            argumentWords += wordsOf(parameter);
        }
        frame.pop(argumentWords);
        var resultWords = wordsOf(type.returnType());
        if (resultWords == 1) {
            frame.push(result);
        } else {
            frame.pushOther(resultWords);
        }
    }

    private static void applyField(FieldInstruction field, ProvenanceFrame frame) {
        var words = wordsOf(field.typeSymbol());
        switch (field.opcode()) {
            case GETSTATIC -> frame.pushOther(words);
            case PUTSTATIC -> frame.pop(words);
            case GETFIELD -> {
                frame.pop(1);
                frame.pushOther(words);
            }
            default -> frame.pop(words + 1);
        }
    }

    /// Moves words as `pop`, `dup`, `swap` and their kin do, whatever the values they make up.
    private static void applyStack(Opcode opcode, ProvenanceFrame frame) {
        switch (opcode) {
            case POP -> frame.pop(1);
            case POP2 -> frame.pop(2);
            case DUP -> frame.duplicate(1, 0);
            case DUP_X1 -> frame.duplicate(1, 1);
            case DUP_X2 -> frame.duplicate(1, 2);
            case DUP2 -> frame.duplicate(2, 0);
            case DUP2_X1 -> frame.duplicate(2, 1);
            case DUP2_X2 -> frame.duplicate(2, 2);
            default -> frame.swap();
        }
    }

    /// Applies an instruction that pops values and pushes one of other provenance, or none.
    private static void applyValue(Instruction instruction, ProvenanceFrame frame) {
        switch (instruction) {
            case ConstantInstruction constant ->
                frame.pushOther(constant.typeKind().slotSize());
            case ConvertInstruction convert -> {
                frame.pop(convert.fromType().slotSize());
                frame.pushOther(convert.toType().slotSize());
            }
            case OperatorInstruction operator -> {
                var effect = OPERATOR_EFFECTS.getOrDefault(operator.opcode(), StackEffect.UNARY);
                frame.pop(effect.pops());
                frame.pushOther(effect.pushes());
            }
            case TypeCheckInstruction _ -> {
                frame.pop(1);
                frame.pushOther(1);
            }
            case NewObjectInstruction _ -> frame.pushOther(1);
            default -> frame.pop(controlPops(instruction));
        }
    }

    /// Returns the words a branch, a switch, a return, a `throw` or a monitor instruction pops; none for the others.
    private static int controlPops(Instruction instruction) {
        return switch (instruction) {
            case BranchInstruction branch -> branchPops(branch.opcode());
            case TableSwitchInstruction _, LookupSwitchInstruction _, MonitorInstruction _, ThrowInstruction _ -> 1;
            case ReturnInstruction ret -> ret.typeKind().slotSize();
            default -> 0;
        };
    }

    private static int branchPops(Opcode opcode) {
        return switch (opcode) {
            case GOTO, GOTO_W -> 0;
            case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE, IF_ACMPEQ, IF_ACMPNE -> 2;
            default -> 1;
        };
    }

    private static int wordsOf(ClassDesc type) {
        return TypeKind.from(type).slotSize();
    }

    /// Reports each array instruction whose array the frame before it does not admit, or that no path reaches.
    private void checkArrayInstructions() {
        for (var index = 0; index < instructions.size(); index++) {
            var instruction = instructions.get(index);
            var frame = frames.get(index);
            switch (instruction) {
                case ArrayLoadInstruction load -> checkArray(load.opcode(), frame, 1, true);
                case ArrayStoreInstruction store ->
                    checkArray(store.opcode(), frame, store.typeKind().slotSize() + 1, false);
                default -> {
                    // Only element loads and stores reach into arrays; the audit rejects the other array instructions.
                }
            }
        }
    }

    /// Reports the array instruction `opcode` unless `frame`, the frame before it, holds `depth` words under the top
    /// of its stack an array it admits: a column; for a load (`load`), a read-only column too; for an `aastore`, a
    /// text array too.
    private void checkArray(Opcode opcode, @Nullable ProvenanceFrame frame, int depth, boolean load) {
        if (frame == null) {
            violations.add("array instruction on no path the audit can follow: " + opcode + " in method " + methodName);
            return;
        }
        var array = frame.stackWord(depth);
        var allowed = array == Provenance.COLUMN
                || (load && array == Provenance.READ_ONLY_COLUMN)
                || (opcode == Opcode.AASTORE && array == Provenance.TEXT_ARRAY);
        if (!allowed) {
            violations.add("array instruction on an array that is not " + admitted(opcode, load) + ": " + opcode
                    + " in method " + methodName);
        }
    }

    /// Returns what the array instruction `opcode`, a load when `load`, admits, as a violation names it.
    private static String admitted(Opcode opcode, boolean load) {
        if (opcode == Opcode.AASTORE) {
            return "a column or a String array the method created";
        }
        return load ? "a column or a read-only column" : "a column";
    }

    private static Map<Opcode, StackEffect> operatorEffects() {
        var effects = new EnumMap<Opcode, StackEffect>(Opcode.class);
        for (var opcode : List.of(
                Opcode.IADD,
                Opcode.ISUB,
                Opcode.IMUL,
                Opcode.IDIV,
                Opcode.IREM,
                Opcode.IAND,
                Opcode.IOR,
                Opcode.IXOR,
                Opcode.ISHL,
                Opcode.ISHR,
                Opcode.IUSHR,
                Opcode.FADD,
                Opcode.FSUB,
                Opcode.FMUL,
                Opcode.FDIV,
                Opcode.FREM,
                Opcode.FCMPL,
                Opcode.FCMPG)) {
            effects.put(opcode, new StackEffect(2, 1));
        }
        for (var opcode : List.of(
                Opcode.LADD,
                Opcode.LSUB,
                Opcode.LMUL,
                Opcode.LDIV,
                Opcode.LREM,
                Opcode.LAND,
                Opcode.LOR,
                Opcode.LXOR,
                Opcode.DADD,
                Opcode.DSUB,
                Opcode.DMUL,
                Opcode.DDIV,
                Opcode.DREM)) {
            effects.put(opcode, new StackEffect(WIDE + WIDE, WIDE));
        }
        for (var opcode : List.of(Opcode.LSHL, Opcode.LSHR, Opcode.LUSHR)) {
            effects.put(opcode, new StackEffect(WIDE + 1, WIDE));
        }
        for (var opcode : List.of(Opcode.LCMP, Opcode.DCMPL, Opcode.DCMPG)) {
            effects.put(opcode, new StackEffect(WIDE + WIDE, 1));
        }
        effects.put(Opcode.LNEG, new StackEffect(WIDE, WIDE));
        effects.put(Opcode.DNEG, new StackEffect(WIDE, WIDE));
        return effects;
    }

    /// What a word of the operand stack or a local holds, as far as arrays are concerned.
    enum Provenance {
        /// A column of a storage, which a column accessor returned.
        COLUMN,
        /// A read-only array of a map, which a read-only accessor returned: loads only.
        READ_ONLY_COLUMN,
        /// A `String` array the method created.
        TEXT_ARRAY,
        /// Anything else, an array a Java method returned or a parameter holds included.
        OTHER
    }

    /// The words an operator instruction pops and pushes; `ineg`, `fneg` and `arraylength` pop one and push one.
    ///
    /// @param pops the words it pops
    /// @param pushes the words it pushes
    private record StackEffect(int pops, int pushes) {
        static final StackEffect UNARY = new StackEffect(1, 1);
    }
}
