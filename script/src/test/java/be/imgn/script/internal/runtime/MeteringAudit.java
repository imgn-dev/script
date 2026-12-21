package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.Meter;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// Checks that a class of a metered compile charges the meter where milestone 8 design 4.2 says it must (plan
/// refinement 5): a test helper, run over every class the suite compiles metered.
///
/// - a **metered method**, one that calls `Meter.enter` or `Meter.leave`, calls `enter` first, and gives back
///   its depth with `leave` in the block of each of its returns;
/// - every **loop**, a jump back, holds a call of `Meter.chunk` between its target and the jump, or follows a
///   call of `Meter.chargeIterations`, which charges all its iterations before it starts;
/// - a metered method's weights, those of its entry, its heavy branches and its loops' iterations, cover its
///   code: at least one step per 256 bytes, but in a collection helper, whose steps are its loop's, per element;
/// - a metered method's depth weight covers its frame and the deepest chain of the unmetered methods of the class
///   it calls, the collection helpers apart, which charge their own depth or call nothing that recurses: each frame
///   `ceil((8 × (max_locals + max_stack) + 160) / 128)` units (milestone 8 design CD2);
/// - a method of the class's own that a cycle of its direct calls reaches, or that is reachable other than by a
///   direct call (public, or taken as a method handle), is metered. The helpers of collection types
///   (`$equals$n`, `$text$n`, `$find$n`, `$slot$n`) are exempt: their loops charge per element, and those of
///   equality and text form charge their own depth; so are a call site's method (`$site$n`), which stands for
///   its `invokedynamic` and is no more counted than that instruction's own frames were, `$link`
///   and its parts, which run only to link the class's instructions (design 5.20.4), and the module initialiser
///   `$initialize` that only calls its parts.
public final class MeteringAudit {

    private static final ClassDesc METER = Meter.class.describeConstable().orElseThrow();

    /// The bytes of code a step stands for (design EB3).
    private static final int BYTES_PER_STEP = 256;

    /// The bytes of a unit of depth, of an interpreted frame besides its slots, and of a slot (design CD2).
    private static final int UNIT_BYTES = 128;

    private static final int FRAME_BYTES = 160;

    private static final int SLOT_BYTES = 8;

    private static final List<String> HELPER_PREFIXES =
            List.of("$equals$", "$text$", "$find$", "$slot$", "$site$", "$link");

    private static final String INITIALIZER = "$initialize";

    private MeteringAudit() {}

    /// Returns a description of every place where `classBytes`, a class compiled metered, fails to charge the
    /// meter.
    public static List<String> violations(byte[] classBytes) {
        var model = ClassFile.of().parse(classBytes);
        var violations = new ArrayList<String>();
        var calls = new TreeMap<String, Set<String>>();
        var metered = new TreeSet<String>();
        var indirect = new TreeSet<String>();
        var frames = new HashMap<String, Integer>();
        var depthWeights = new HashMap<String, Integer>();
        for (var method : model.methods()) {
            var name = method.methodName().stringValue();
            var code = method.code();
            if (code.isEmpty()) {
                continue;
            }
            var elements = code.get().elementList();
            calls.put(name, ownCalls(model, elements, indirect));
            if (code.get() instanceof CodeAttribute attribute) {
                var slots = attribute.maxLocals() + attribute.maxStack();
                frames.put(name, Math.ceilDiv(SLOT_BYTES * slots + FRAME_BYTES, UNIT_BYTES));
            }
            depthWeights.put(name, depthWeightOf(elements));
            if ((method.flags().flagsMask() & ClassFile.ACC_PUBLIC) != 0) {
                indirect.add(name);
            }
            if (auditMethod(name, elements, code.get(), violations)) {
                metered.add(name);
            }
        }
        auditDepthWeights(calls, metered, frames, depthWeights, violations);
        for (var name : calls.keySet()) {
            var mustBeMetered = indirect.contains(name) || reachesItself(name, calls);
            if (mustBeMetered && !metered.contains(name) && !isExempt(name, calls.get(name))) {
                violations.add(name + ": not metered, but on a cycle of calls or reachable indirectly");
            }
        }
        return violations;
    }

    /// Audits one method's code; returns whether it is metered.
    private static boolean auditMethod(
            String name, List<CodeElement> elements, CodeModel code, List<String> violations) {
        var positions = labelPositions(elements);
        var isMetered = false;
        var firstInvoke = true;
        var weights = 0L;
        for (var index = 0; index < elements.size(); index++) {
            var element = elements.get(index);
            if (element instanceof InvokeInstruction invoke) {
                var meterMethod =
                        invoke.owner().asSymbol().equals(METER) ? invoke.name().stringValue() : "";
                if (meterMethod.equals("enter") && !firstInvoke) {
                    violations.add(name + ": Meter.enter is not its first call");
                }
                isMetered |= meterMethod.equals("enter") || meterMethod.equals("leave");
                weights += weightOf(meterMethod, elements, index);
                firstInvoke = false;
            } else if (element instanceof BranchInstruction branch) {
                auditJump(name, branch, index, elements, positions, violations);
            }
        }
        if (isMetered) {
            auditReturns(name, elements, violations);
            var codeLength = code instanceof CodeAttribute attribute ? attribute.codeLength() : 0;
            if (weights * BYTES_PER_STEP < codeLength && !isHelper(name)) {
                violations.add(
                        name + ": its weights, " + weights + " steps, do not cover its " + codeLength + " bytes");
            }
        }
        return isMetered;
    }

    /// Reports each metered method whose depth weight, from `depthWeights`, does not cover its frame and the
    /// deepest chain of unmetered methods it calls, from `frames`.
    private static void auditDepthWeights(
            Map<String, Set<String>> calls,
            Set<String> metered,
            Map<String, Integer> frames,
            Map<String, Integer> depthWeights,
            List<String> violations) {
        for (var name : metered) {
            var needed = frames.getOrDefault(name, 0) + deepestChain(name, calls, metered, frames, new TreeSet<>());
            if (depthWeights.getOrDefault(name, 0) < needed) {
                violations.add(name + ": its depth weight, " + depthWeights.get(name) + " units, does not cover its "
                        + "frames, " + needed + " units");
            }
        }
    }

    /// Returns the depth weight of the method whose code is `elements`: the depth its call of `Meter.enter`
    /// charges, 0 if it has none.
    private static int depthWeightOf(List<CodeElement> elements) {
        for (var index = 0; index < elements.size(); index++) {
            if (isMeterCall(elements.get(index), "enter")) {
                return (int) constantBefore(elements, index, 1);
            }
        }
        return 0;
    }

    /// Returns the units of the deepest chain of unmetered methods of the class that `name` calls, its helpers
    /// apart, each frame from `frames`; a method on the chain already, `seen`, ends it.
    private static int deepestChain(
            String name,
            Map<String, Set<String>> calls,
            Set<String> metered,
            Map<String, Integer> frames,
            Set<String> seen) {
        seen.add(name);
        var deepest = 0;
        for (var callee : calls.getOrDefault(name, Set.of())) {
            if (!metered.contains(callee) && !isHelper(callee) && !seen.contains(callee)) {
                var chain = frames.getOrDefault(callee, 0) + deepestChain(callee, calls, metered, frames, seen);
                deepest = Math.max(deepest, chain);
            }
        }
        seen.remove(name);
        return deepest;
    }

    /// Returns the weight a call of the meter's method `meterMethod` at `index` charges: the constant pushed before
    /// its other arguments.
    private static long weightOf(String meterMethod, List<CodeElement> elements, int index) {
        var distance = switch (meterMethod) {
            case "enter" -> 2;
            case "charge", "chunk", "chargeIterations" -> 1;
            default -> 0;
        };
        return distance == 0 ? 0 : constantBefore(elements, index, distance);
    }

    /// Returns the `int` constant that the instruction `distance` instructions before element `index` pushes, 0 if
    /// it pushes none.
    private static long constantBefore(List<CodeElement> elements, int index, int distance) {
        var instructions = 0;
        for (var at = index - 1; at >= 0; at--) {
            if (elements.get(at) instanceof Instruction instruction) {
                instructions++;
                if (instructions == distance) {
                    return instruction instanceof ConstantInstruction constant
                                    && constant.constantValue() instanceof Integer value
                            ? value
                            : 0;
                }
            }
        }
        return 0;
    }

    /// Reports a loop, a jump back to an earlier label from which the jump can be reached again, that no call of
    /// `Meter.chunk` lies between, and that no call of `Meter.chargeIterations` comes just before. A jump back that
    /// no path leads to again, as between the guards of a `match`'s decision tree, is no loop. The probe loop of a
    /// lookup helper `$find$n` charges its probes as it leaves instead (milestone 8 design 4.3): it passes when
    /// a call of `Meter.charge` comes just before each of the helper's returns, its result pushed in between, and
    /// the label that skips it for fewer than 16 probes.
    private static void auditJump(
            String name,
            BranchInstruction branch,
            int index,
            List<CodeElement> elements,
            Map<Label, Integer> positions,
            List<String> violations) {
        var target = positions.get(branch.target());
        if (target == null
                || target > index
                || !reaches(target, index, elements, positions)
                || (name.startsWith("$find$") && chargesProbesBeforeEachReturn(elements))) {
            return;
        }
        for (var at = target; at < index; at++) {
            if (isMeterCall(elements.get(at), "chunk")) {
                return;
            }
        }
        if (!isChargedBefore(target, elements)) {
            violations.add(
                    name + ": a loop back to element " + target + " charges no chunk, nor its iterations before it");
        }
    }

    /// Returns whether the last instruction before element `head`, a loop's first, charges all its iterations.
    private static boolean isChargedBefore(int head, List<CodeElement> elements) {
        for (var at = head - 1; at >= 0; at--) {
            if (elements.get(at) instanceof Instruction) {
                return isMeterCall(elements.get(at), "chargeIterations");
            }
        }
        return false;
    }

    /// Returns whether a path of the code leads from element `from` to element `to`.
    private static boolean reaches(int from, int to, List<CodeElement> elements, Map<Label, Integer> positions) {
        var seen = new BitSet();
        var pending = new ArrayDeque<Integer>();
        pending.push(from);
        while (!pending.isEmpty()) {
            var at = pending.pop();
            if (at == to) {
                return true;
            }
            if (at >= elements.size() || seen.get(at)) {
                continue;
            }
            seen.set(at);
            successors(elements.get(at), at, positions).forEach(pending::push);
        }
        return false;
    }

    /// Returns the elements that may run after element `at`, `element`: the next one unless it never falls through,
    /// and the targets of its jumps.
    private static List<Integer> successors(CodeElement element, int at, Map<Label, Integer> positions) {
        var next = new ArrayList<Integer>();
        switch (element) {
            case BranchInstruction branch -> {
                next.add(positions.get(branch.target()));
                if (branch.opcode() != Opcode.GOTO && branch.opcode() != Opcode.GOTO_W) {
                    next.add(at + 1);
                }
            }
            case TableSwitchInstruction table -> {
                next.add(positions.get(table.defaultTarget()));
                table.cases().forEach(switchCase -> next.add(positions.get(switchCase.target())));
            }
            case LookupSwitchInstruction lookup -> {
                next.add(positions.get(lookup.defaultTarget()));
                lookup.cases().forEach(switchCase -> next.add(positions.get(switchCase.target())));
            }
            case ReturnInstruction _, ThrowInstruction _ -> {
                // It ends the method.
            }
            default -> next.add(at + 1);
        }
        return next;
    }

    /// Reports a return with no call of `Meter.leave` in its block, since its last label that a jump, a switch or
    /// a handler targets: the labels that only bound the positions of the code (`CharacterRangeTable`) start no
    /// block.
    private static void auditReturns(String name, List<CodeElement> elements, List<String> violations) {
        var targets = new HashSet<Label>();
        for (var element : elements) {
            switch (element) {
                case BranchInstruction branch -> targets.add(branch.target());
                case TableSwitchInstruction table -> {
                    targets.add(table.defaultTarget());
                    table.cases().forEach(switchCase -> targets.add(switchCase.target()));
                }
                case LookupSwitchInstruction lookup -> {
                    targets.add(lookup.defaultTarget());
                    lookup.cases().forEach(switchCase -> targets.add(switchCase.target()));
                }
                case ExceptionCatch handler -> targets.add(handler.handler());
                default -> {
                    // Not a jump: it targets no label.
                }
            }
        }
        for (var index = 0; index < elements.size(); index++) {
            if (!(elements.get(index) instanceof ReturnInstruction)) {
                continue;
            }
            var left = false;
            for (var at = index - 1;
                    at >= 0 && !(elements.get(at) instanceof LabelTarget target && targets.contains(target.label()));
                    at--) {
                left |= isMeterCall(elements.get(at), "leave");
            }
            if (!left) {
                violations.add(name + ": the return at element " + index + " gives back no depth");
            }
        }
    }

    /// Returns whether a call of `Meter.charge` comes before each return of `elements`, with only the result's
    /// push and labels in between.
    private static boolean chargesProbesBeforeEachReturn(List<CodeElement> elements) {
        for (var index = 0; index < elements.size(); index++) {
            if (elements.get(index) instanceof ReturnInstruction) {
                var charge = index - 2;
                while (charge >= 0 && elements.get(charge) instanceof LabelTarget) {
                    charge--;
                }
                if (charge < 0
                        || !(elements.get(charge) instanceof InvokeInstruction invoke)
                        || !invoke.owner().asSymbol().equals(METER)
                        || !invoke.name().stringValue().equals("charge")) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isMeterCall(CodeElement element, String method) {
        return element instanceof InvokeInstruction invoke
                && invoke.owner().asSymbol().equals(METER)
                && invoke.name().stringValue().equals(method);
    }

    private static Map<Label, Integer> labelPositions(List<CodeElement> elements) {
        var positions = new HashMap<Label, Integer>();
        for (var index = 0; index < elements.size(); index++) {
            if (elements.get(index) instanceof LabelTarget target) {
                positions.put(target.label(), index);
            }
        }
        return positions;
    }

    /// Returns the methods of the class itself that `elements` call directly, and adds to `indirect` those they
    /// take as method handles.
    private static Set<String> ownCalls(ClassModel model, List<CodeElement> elements, Set<String> indirect) {
        var own = model.thisClass().asSymbol();
        var called = new TreeSet<String>();
        for (var element : elements) {
            if (element instanceof InvokeInstruction invoke
                    && invoke.owner().asSymbol().equals(own)) {
                called.add(invoke.name().stringValue());
            } else if (element instanceof ConstantInstruction constant) {
                addHandleTarget(constant.constantValue(), own, indirect);
            }
        }
        return called;
    }

    private static void addHandleTarget(ConstantDesc constant, ClassDesc own, Set<String> indirect) {
        if (constant instanceof DirectMethodHandleDesc handle && handle.owner().equals(own)) {
            indirect.add(handle.methodName());
        }
    }

    /// Returns whether `start` reaches itself through the direct calls `calls`.
    private static boolean reachesItself(String start, Map<String, Set<String>> calls) {
        var seen = new TreeSet<String>();
        var pending = new ArrayDeque<>(calls.getOrDefault(start, Set.of()));
        while (!pending.isEmpty()) {
            var next = pending.pop();
            if (next.equals(start)) {
                return true;
            }
            if (seen.add(next)) {
                pending.addAll(calls.getOrDefault(next, Set.of()));
            }
        }
        return false;
    }

    private static boolean isHelper(String name) {
        return HELPER_PREFIXES.stream().anyMatch(name::startsWith);
    }

    private static boolean isExempt(String name, Set<String> called) {
        if (isHelper(name)) {
            return true;
        }
        return name.equals(INITIALIZER) && called.stream().allMatch(callee -> callee.startsWith(INITIALIZER));
    }
}
