package be.imgn.script.testsuite;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Checks that a generated class keeps the discipline of the return registers (milestone 4 design 7.4): between
/// a register write and the reads that consume it, no other code runs.
///
/// A callee is **compound-returning** when it is a method of the same class whose code calls a register write
/// accessor, or one of the support methods that write registers ([#SUPPORT_CALLEES]); it needs one read per
/// distinct register it writes. In every method:
///
/// 1. each `invokestatic` of a compound-returning callee is followed by the store of its result, then by the
///    reads of all its registers, with only local loads and stores, constants, `checkcast` and read accessors
///    in between;
/// 2. every read accessor is reached only that way, or after a call whose callee is not known statically: a call
///    through a function value (milestone 6 design 2.3), `invokeExact` with a `FunctionValue` first, a call of
///    another module's function through its script call site (6.6), an `invokedynamic` named
///    [CompilerRuntime#SCRIPT_CALL_PREFIX] or the call of the call site's method that holds it (design 5.20.4),
///    or the take of a joined child's result (milestone 10 design 4.6),
///    which writes the registers as a call returning it would; it is followed by the store of its result, then
///    by the reads of the registers its type's layout needs, which rule 1's instructions may separate;
/// 3. after a register write, only local loads, constants and write accessors come before the next return, or
///    before the store of a coroutine's result into its frame, which reads them (milestone 10 design 4.6).
final class RegisterDiscipline {

    /// The support methods that write registers, by owner, name and descriptor, with the registers each writes:
    /// `VectorMath`'s, which write a vector's components after the first in the `float` registers from 0, and
    /// `Numbers`', which write the value of an `Option<i32>`, `Option<i64>` or `Option<f32>` in `int`, `long` or
    /// `float` register 0, as their metered entry points do (milestone 8 design 4.3).
    private static final Map<Callee, Set<Register>> SUPPORT_CALLEES = Map.of(
            Callee.of(CompilerRuntime.VECTOR_MATH_NORMALIZED_2), floatRegisters(1),
            Callee.of(CompilerRuntime.VECTOR_MATH_NORMALIZED_3), floatRegisters(2),
            Callee.of(CompilerRuntime.VECTOR_MATH_NORMALIZED_4), floatRegisters(3),
            Callee.of(CompilerRuntime.NUMBERS_PARSE_I32), Set.of(new Register("int", 0)),
            Callee.of(CompilerRuntime.NUMBERS_PARSE_I64), Set.of(new Register("long", 0)),
            Callee.of(CompilerRuntime.NUMBERS_PARSE_F32), floatRegisters(1),
            Callee.of(CompilerRuntime.meteredTwin(CompilerRuntime.NUMBERS_PARSE_I32)), Set.of(new Register("int", 0)),
            Callee.of(CompilerRuntime.meteredTwin(CompilerRuntime.NUMBERS_PARSE_I64)), Set.of(new Register("long", 0)),
            Callee.of(CompilerRuntime.meteredTwin(CompilerRuntime.NUMBERS_PARSE_F32)), floatRegisters(1));

    private static final Map<String, Accessor> ACCESSORS = accessors();

    /// The takes of a joined child's result, which write the registers its type's scalars after the first need.
    private static final List<RuntimeMember> RESULT_TAKES = List.of(
            CompilerRuntime.COROUTINE_FRAME_TAKE_RESULT_INT,
            CompilerRuntime.COROUTINE_FRAME_TAKE_RESULT_FLOAT,
            CompilerRuntime.COROUTINE_FRAME_TAKE_RESULT_REFERENCE);

    /// The stores of a coroutine's result into its frame, which read the registers its `return` wrote.
    private static final List<RuntimeMember> RESULT_STORES = List.of(
            CompilerRuntime.COROUTINE_FRAME_FINISH_INT,
            CompilerRuntime.COROUTINE_FRAME_FINISH_FLOAT,
            CompilerRuntime.COROUTINE_FRAME_FINISH_REFERENCE);

    private RegisterDiscipline() {}

    /// Returns a description of each violation of the discipline in the class `classBytes`, naming its method.
    static List<String> violations(byte[] classBytes) {
        var classModel = ClassFile.of().parse(classBytes);
        var owner = classModel.thisClass().asSymbol();
        var callees = new HashMap<>(SUPPORT_CALLEES);
        var scriptCallSites = new HashSet<String>();
        var methods = new ArrayList<MethodCode>();
        for (var method : classModel.methods()) {
            var code = new MethodCode(method.methodName().stringValue(), instructionsOf(method));
            methods.add(code);
            if (code.instructions().stream()
                    .anyMatch(instruction -> instruction instanceof InvokeDynamicInstruction call
                            && CompilerRuntime.isScriptCall(call.name().stringValue()))) {
                scriptCallSites.add(code.name());
            }
            var writes = registersWritten(code.instructions());
            if (!writes.isEmpty()) {
                var descriptor = method.methodTypeSymbol().descriptorString();
                callees.put(new Callee(owner, code.name(), descriptor), writes);
            }
        }
        var violations = new ArrayList<String>();
        for (var method : methods) {
            for (var problem : new MethodCheck(method.instructions(), callees, owner, scriptCallSites).problems()) {
                violations.add("method " + method.name() + ": " + problem);
            }
        }
        return violations;
    }

    /// Returns the `float` registers from 0 to `count`, exclusive.
    private static Set<Register> floatRegisters(int count) {
        var registers = new HashSet<Register>();
        for (var index = 0; index < count; index++) {
            registers.add(new Register("float", index));
        }
        return Set.copyOf(registers);
    }

    private static List<Instruction> instructionsOf(MethodModel method) {
        var instructions = new ArrayList<Instruction>();
        method.code().ifPresent(code -> {
            for (var element : code) {
                if (element instanceof Instruction instruction) {
                    instructions.add(instruction);
                }
            }
        });
        return instructions;
    }

    /// Returns the registers the write accessors among `instructions` write.
    private static Set<Register> registersWritten(List<Instruction> instructions) {
        var registers = new HashSet<Register>();
        for (var index = 0; index < instructions.size(); index++) {
            var accessor = accessorAt(instructions, index);
            if (accessor != null && accessor.writes()) {
                // Stack before the write: registers, index, value; the value is one instruction.
                registers.add(new Register(accessor.kind(), constantAt(instructions, index - 2)));
            }
        }
        return registers;
    }

    private static @Nullable Accessor accessorAt(List<Instruction> instructions, int index) {
        if (instructions.get(index) instanceof InvokeInstruction invoke
                && invoke.owner().asSymbol().equals(CompilerRuntime.RETURN_REGISTERS)) {
            return ACCESSORS.get(invoke.name().stringValue());
        }
        return null;
    }

    private static int constantAt(List<Instruction> instructions, int index) {
        if (index >= 0
                && instructions.get(index) instanceof ConstantInstruction constant
                && constant.constantValue() instanceof Integer value) {
            return value;
        }
        return -1;
    }

    /// Returns whether `instruction` calls one of `members`.
    private static boolean isMember(Instruction instruction, List<RuntimeMember> members) {
        if (!(instruction instanceof InvokeInstruction invoke)) {
            return false;
        }
        for (var member : members) {
            if (invoke.owner().asSymbol().equals(member.owner())
                    && invoke.name().equalsString(member.name())
                    && invoke.type().equalsString(member.type().descriptorString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLocalOrConstant(Instruction instruction) {
        return instruction instanceof LoadInstruction || instruction instanceof ConstantInstruction;
    }

    private static Map<String, Accessor> accessors() {
        var accessors = new HashMap<String, Accessor>();
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_SET_INT, "int", true);
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_GET_INT, "int", false);
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_SET_FLOAT, "float", true);
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_GET_FLOAT, "float", false);
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_SET_LONG, "long", true);
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_GET_LONG, "long", false);
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_SET_REFERENCE, "reference", true);
        addAccessor(accessors, CompilerRuntime.RETURN_REGISTERS_TAKE_REFERENCE, "reference", false);
        return Map.copyOf(accessors);
    }

    private static void addAccessor(
            Map<String, Accessor> accessors, RuntimeMember member, String kind, boolean writes) {
        accessors.put(member.name(), new Accessor(kind, writes));
    }

    /// The checks of one method's instructions.
    private static final class MethodCheck {

        private final List<Instruction> instructions;
        private final Map<Callee, Set<Register>> callees;
        private final ClassDesc owner;

        /// The methods of the class that hold a script call's `invokedynamic`: its call site's methods.
        private final Set<String> scriptCallSites;

        private final List<String> problems = new ArrayList<>();

        /// The positions of the read accessors that follow a call, as rule 1 requires.
        private final Set<Integer> expectedReads = new HashSet<>();

        MethodCheck(
                List<Instruction> instructions,
                Map<Callee, Set<Register>> callees,
                ClassDesc owner,
                Set<String> scriptCallSites) {
            this.instructions = instructions;
            this.callees = callees;
            this.owner = owner;
            this.scriptCallSites = scriptCallSites;
        }

        List<String> problems() {
            for (var index = 0; index < instructions.size(); index++) {
                if (instructions.get(index) instanceof InvokeInstruction invoke
                        && invoke.opcode() == Opcode.INVOKESTATIC) {
                    var writes = callees.get(Callee.of(invoke));
                    if (writes != null) {
                        checkReadsAfterCall(index, invoke.name().stringValue(), writes);
                    } else if (invoke.owner().asSymbol().equals(owner)
                            && scriptCallSites.contains(invoke.name().stringValue())) {
                        markReadsAfterValueCall(index);
                    }
                } else if (instructions.get(index) instanceof InvokeInstruction invoke
                        && CompilerRuntime.isFunctionValueCall(
                                invoke.owner().asSymbol(), invoke.name().stringValue(), invoke.typeSymbol())) {
                    markReadsAfterValueCall(index);
                } else if (instructions.get(index) instanceof InvokeDynamicInstruction call
                        && CompilerRuntime.isScriptCall(call.name().stringValue())) {
                    markReadsAfterValueCall(index);
                } else if (isMember(instructions.get(index), RESULT_TAKES)) {
                    markReadsAfterValueCall(index);
                }
            }
            checkEveryReadFollowsACall();
            checkNothingRunsBetweenWritesAndReturn();
            return problems;
        }

        /// Rule 1: the call at `callIndex` is followed by the store of its result, then by the reads of `writes`.
        private void checkReadsAfterCall(int callIndex, String callee, Set<Register> writes) {
            var next = callIndex + 1;
            if (next >= instructions.size() || !(instructions.get(next) instanceof StoreInstruction)) {
                problems.add("the result of the call of " + callee + " is not stored right after the call");
                return;
            }
            var reads = new HashSet<Register>();
            var index = next + 1;
            while (reads.size() < writes.size() && index < instructions.size()) {
                var instruction = instructions.get(index);
                var accessor = accessorAt(instructions, index);
                if (accessor != null && !accessor.writes()) {
                    reads.add(new Register(accessor.kind(), constantAt(instructions, index - 1)));
                    expectedReads.add(index);
                } else if (!isAllowedAmongReads(instruction)) {
                    problems.add("the call of " + callee + " is followed by " + instruction.opcode()
                            + " before the reads of all its registers");
                    return;
                }
                index++;
            }
            if (!reads.equals(writes)) {
                problems.add("the call of " + callee + " reads the registers " + reads + " instead of " + writes);
            }
        }

        /// Marks as expected the register reads that follow the call through a function value at `callIndex`
        /// once its result is stored, separated only by what rule 1 allows.
        private void markReadsAfterValueCall(int callIndex) {
            var index = callIndex + 1;
            if (index >= instructions.size() || !(instructions.get(index) instanceof StoreInstruction)) {
                return;
            }
            for (index++; index < instructions.size(); index++) {
                var accessor = accessorAt(instructions, index);
                if (accessor != null && !accessor.writes()) {
                    expectedReads.add(index);
                } else if (!isAllowedAmongReads(instructions.get(index))) {
                    return;
                }
            }
        }

        private static boolean isAllowedAmongReads(Instruction instruction) {
            return isLocalOrConstant(instruction)
                    || instruction instanceof StoreInstruction
                    || (instruction instanceof TypeCheckInstruction check && check.opcode() == Opcode.CHECKCAST);
        }

        /// Rule 2.
        private void checkEveryReadFollowsACall() {
            for (var index = 0; index < instructions.size(); index++) {
                var accessor = accessorAt(instructions, index);
                if (accessor != null && !accessor.writes() && !expectedReads.contains(index)) {
                    problems.add("a register is read at instruction " + index + ", not right after a call");
                }
            }
        }

        /// Rule 3.
        private void checkNothingRunsBetweenWritesAndReturn() {
            var written = false;
            for (var index = 0; index < instructions.size(); index++) {
                var instruction = instructions.get(index);
                var accessor = accessorAt(instructions, index);
                if (accessor != null && accessor.writes()) {
                    written = true;
                } else if (instruction instanceof ReturnInstruction || isMember(instruction, RESULT_STORES)) {
                    written = false;
                } else if (written && !isLocalOrConstant(instruction)) {
                    problems.add(instruction.opcode() + " runs between a register write and the return");
                    written = false;
                }
            }
        }
    }

    /// The instructions of a method, without its pseudo-instructions.
    private record MethodCode(String name, List<Instruction> instructions) {}

    /// A method called with `invokestatic`, by owner, name and descriptor.
    private record Callee(ClassDesc owner, String name, String descriptor) {

        static Callee of(RuntimeMember member) {
            return new Callee(member.owner(), member.name(), member.type().descriptorString());
        }

        static Callee of(InvokeInstruction invoke) {
            return new Callee(
                    invoke.owner().asSymbol(),
                    invoke.name().stringValue(),
                    invoke.type().stringValue());
        }
    }

    /// A return register: its kind and its index.
    private record Register(String kind, int index) {}

    /// An accessor of the registers: the kind of its register, and whether it writes or reads.
    private record Accessor(String kind, boolean writes) {}
}
