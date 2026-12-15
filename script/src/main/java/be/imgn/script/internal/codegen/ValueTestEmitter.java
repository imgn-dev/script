package be.imgn.script.internal.codegen;

import be.imgn.script.internal.patterns.DecisionTree.FloatCheck;
import be.imgn.script.internal.runtime.CompilerRuntime;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.instruction.SwitchCase;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/// Emits the tests of a decision tree on `f32` and `string` values (milestone 4 design 7.7), each on a value held in
/// a local slot.
///
/// `f32` literals follow the identity rule (design 4.7): a literal that is neither NaN nor a zero is compared with
/// `fcmpl`, under which IEEE equality and identity agree; `0.0` and `-0.0`, which IEEE equality does not tell apart,
/// call `Floats.identical`; `f32.nan` matches the values not equal to themselves. Ranges compare with IEEE, choosing
/// for each bound the comparison that ranks NaN outside the range, so that no range matches NaN.
///
/// Strings compare by content: up to two literals as a chain of `String.equals` calls, more as a `lookupswitch` on
/// `String.hashCode` whose buckets call `String.equals` for each literal of that hash code, in the literals' order. A
/// string range calls `String.compareTo` at each bound.
final class ValueTestEmitter {

    /// The most `string` literals compared one by one: from three on, the switch on their hash codes calls
    /// `String.equals` about once whatever the value, where a chain would call it once per literal.
    private static final int MOST_LITERALS_WITHOUT_HASH = 2;

    private ValueTestEmitter() {}

    /// Emits the test `check` of the `f32` in local slot `slot`: it falls through when the value passes, and jumps
    /// to `no` when it does not.
    static void emitFloatCheck(CodeBuilder code, int slot, FloatCheck check, Label no) {
        switch (check) {
            case FloatCheck.Equals(var value) -> {
                code.fload(slot);
                code.loadConstant(value);
                // Stack: value, literal -> 0 when equal; never 0 when the value is NaN.
                code.fcmpl();
                code.ifne(no);
            }
            case FloatCheck.Identical(var value) -> {
                code.fload(slot);
                // loadConstant picks fconst_0 only for positive zero, so -0.0 keeps its sign.
                code.loadConstant(value);
                // Stack: value, literal -> whether they are the same value.
                RuntimeReferences.invokeStatic(code, CompilerRuntime.FLOATS_IDENTICAL);
                code.ifeq(no);
            }
            case FloatCheck.IsNaN() -> {
                code.fload(slot);
                code.fload(slot);
                // Stack: value, value -> 0 unless the value is NaN, which is not equal to itself.
                code.fcmpl();
                code.ifeq(no);
            }
            case FloatCheck.InRange range -> emitFloatRange(code, slot, range, no);
        }
    }

    /// Tests that the value lies in `range`. `fcmpl` gives -1 for NaN, so the lower bound's `iflt` takes it out;
    /// `fcmpg` gives 1, so the upper bound's `ifgt` or `ifge` does too.
    private static void emitFloatRange(CodeBuilder code, int slot, FloatCheck.InRange range, Label outside) {
        code.fload(slot);
        code.loadConstant(range.low());
        // Stack: value, low -> below zero when the value is below low or NaN.
        code.fcmpl();
        code.iflt(outside);
        code.fload(slot);
        code.loadConstant(range.high());
        // Stack: value, high -> above zero when the value is above high or NaN.
        code.fcmpg();
        if (range.inclusive()) {
            code.ifgt(outside);
        } else {
            code.ifge(outside);
        }
    }

    /// Emits the switch on the non-null `string` in local slot `slot` over `literals`: it jumps to the label of
    /// `caseLabels` at the index of the literal equal to the value. When none is, it jumps to `otherwise` or falls
    /// through, so the caller binds `otherwise` right after this code. In a metered compile, `meter` is the unit's
    /// linkage list, and each comparison charges its work (milestone 8 design 4.3).
    static void emitStringSwitch(
            CodeBuilder code,
            int slot,
            List<String> literals,
            List<Label> caseLabels,
            Label otherwise,
            @Nullable LinkageTable meter) {
        if (literals.size() <= MOST_LITERALS_WITHOUT_HASH) {
            for (var index = 0; index < literals.size(); index++) {
                emitStringEquals(code, slot, literals.get(index), caseLabels.get(index), meter);
            }
            return;
        }
        var buckets = bucketsByHashCode(literals);
        var switchCases = new ArrayList<SwitchCase>();
        var bucketLabels = new ArrayList<Label>();
        for (var hashCode : buckets.keySet()) {
            var label = code.newLabel();
            switchCases.add(SwitchCase.of(hashCode, label));
            bucketLabels.add(label);
        }
        code.aload(slot);
        // Stack: value -> its hash code, which the switch consumes.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.STRING_HASH_CODE);
        code.lookupswitch(otherwise, switchCases);
        var bucketList = List.copyOf(buckets.values());
        for (var bucketIndex = 0; bucketIndex < bucketList.size(); bucketIndex++) {
            code.labelBinding(bucketLabels.get(bucketIndex));
            for (var literalIndex : bucketList.get(bucketIndex)) {
                emitStringEquals(code, slot, literals.get(literalIndex), caseLabels.get(literalIndex), meter);
            }
            code.goto_(otherwise);
        }
    }

    /// Returns the indices of `literals` by their hash code, in ascending hash order (a `lookupswitch`'s keys are
    /// sorted), each bucket in the literals' order.
    private static Map<Integer, List<Integer>> bucketsByHashCode(List<String> literals) {
        var buckets = new TreeMap<Integer, List<Integer>>();
        for (var index = 0; index < literals.size(); index++) {
            buckets.computeIfAbsent(literals.get(index).hashCode(), _ -> new ArrayList<>())
                    .add(index);
        }
        return buckets;
    }

    /// Jumps to `equal` when the `string` in local slot `slot` has the content of `literal`.
    private static void emitStringEquals(
            CodeBuilder code, int slot, String literal, Label equal, @Nullable LinkageTable meter) {
        code.loadConstant(literal);
        code.aload(slot);
        // Stack: literal, value -> whether they have the same content.
        RuntimeReferences.invokeRuntime(code, CompilerRuntime.STRING_EQUALS, meter);
        code.ifne(equal);
    }

    /// Tests that the non-null `string` in local slot `slot` lies from `low` to `high`, by `String.compareTo`;
    /// `high` included when `inclusive` says so. It falls through when it does, and jumps to `outside` when not.
    /// In a metered compile, `meter` is the unit's linkage list, and each comparison charges its work.
    static void emitStringRange(
            CodeBuilder code,
            int slot,
            String low,
            String high,
            boolean inclusive,
            Label outside,
            @Nullable LinkageTable meter) {
        code.aload(slot);
        code.loadConstant(low);
        // Stack: value, low -> below zero when the value comes before low.
        RuntimeReferences.invokeRuntime(code, CompilerRuntime.STRING_COMPARE_TO, meter);
        code.iflt(outside);
        code.aload(slot);
        code.loadConstant(high);
        // Stack: value, high -> above zero when the value comes after high.
        RuntimeReferences.invokeRuntime(code, CompilerRuntime.STRING_COMPARE_TO, meter);
        if (inclusive) {
            code.ifgt(outside);
        } else {
            code.ifge(outside);
        }
    }
}
