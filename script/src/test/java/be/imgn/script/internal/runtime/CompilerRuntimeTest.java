package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.VectorMath;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompilerRuntimeTest {

    /// The allowlist names members by descriptor; this guards against a listed member that does not exist, or whose
    /// kind does not match the real method.
    @Test
    void everyListedMemberExistsWithTheListedKind() {
        assertExistWithTheirKinds(CompilerRuntime.members());
    }

    /// The members only the event bridge unit may call (milestone 6 design 9.5) exist too, and a module's code
    /// may call none of them.
    @Test
    void everyEventBridgeMemberExistsWithTheListedKindAndIsTheBridgesOnly() {
        assertExistWithTheirKinds(CompilerRuntime.eventBridgeMembers());
        assertThat(CompilerRuntime.members()).doesNotContainAnyElementsOf(CompilerRuntime.eventBridgeMembers());
    }

    private static void assertExistWithTheirKinds(List<CompilerRuntime.RuntimeMember> members) {
        for (var member : members) {
            var ownerName = member.owner().packageName() + "." + member.owner().displayName();
            var owner = requireNonNull(CompilerRuntime.loadableClasses().get(ownerName), ownerName);
            var matching = Arrays.stream(owner.getMethods())
                    .filter(method -> method.getName().equals(member.name()))
                    .filter(method -> describe(method).equals(member.type().descriptorString()))
                    .findFirst();
            assertThat(matching).as(member.toString()).isPresent();
            var isStatic = Modifier.isStatic(matching.orElseThrow().getModifiers());
            assertThat(isStatic)
                    .as(member.toString())
                    .isEqualTo(member.kind() != CompilerRuntime.MemberKind.INSTANCE_METHOD);
        }
    }

    /// `f32` and `string` patterns (milestone 4 design 10.2) call `Floats.identical`, whose class is an operand
    /// class, and `String.hashCode`.
    @Test
    void theMembersOfFloatAndStringPatternsAreListed() {
        assertThat(CompilerRuntime.members())
                .contains(CompilerRuntime.FLOATS_IDENTICAL, CompilerRuntime.STRING_HASH_CODE);
        assertThat(CompilerRuntime.operandClasses()).contains(Floats.class);
    }

    /// `normalized()` of the built-in structs calls `VectorMath` (milestone 4 design 7.9, 10.2), an operand class.
    @Test
    void theMethodsOfVectorMathAreListed() {
        assertThat(CompilerRuntime.members())
                .contains(
                        CompilerRuntime.VECTOR_MATH_NORMALIZED_2,
                        CompilerRuntime.VECTOR_MATH_NORMALIZED_3,
                        CompilerRuntime.VECTOR_MATH_NORMALIZED_4);
        assertThat(CompilerRuntime.operandClasses()).contains(VectorMath.class);
    }

    /// `i32.parse` and `f32.parse` call `Numbers`, an operand class, and `s.indexOf(t)` calls `String.indexOf`
    /// (milestone 4 design 3.6, 10.2).
    @Test
    void theParsersAndIndexOfAreListed() {
        assertThat(CompilerRuntime.members())
                .contains(
                        CompilerRuntime.NUMBERS_PARSE_I32,
                        CompilerRuntime.NUMBERS_PARSE_F32,
                        CompilerRuntime.STRING_INDEX_OF);
        assertThat(CompilerRuntime.operandClasses()).contains(Numbers.class);
    }

    private static String describe(Method method) {
        var parameters = Arrays.stream(method.getParameterTypes())
                .map(Class::descriptorString)
                .reduce("", String::concat);
        return "(" + parameters + ")" + method.getReturnType().descriptorString();
    }

    /// The restricted class hierarchy describes the operand classes, so each must be one a script class loader
    /// resolves.
    @Test
    void everyOperandClassIsLoadable() {
        assertThat(CompilerRuntime.loadableClasses().values()).containsAll(CompilerRuntime.operandClasses());
        assertThat(CompilerRuntime.operandClasses()).contains(Object.class, String.class);
    }

    /// Generated code reads and writes the return registers through their accessors only (milestone 4 design 7.4);
    /// clearing them is the host entries' job.
    @Test
    void theReturnRegistersAccessorsAreListedButNotTheirClearing() {
        var registerMembers = CompilerRuntime.members().stream()
                .filter(member -> member.owner().equals(CompilerRuntime.RETURN_REGISTERS))
                .map(CompilerRuntime.RuntimeMember::name)
                .toList();

        assertThat(registerMembers)
                .containsExactlyInAnyOrder(
                        "setInt",
                        "getInt",
                        "setFloat",
                        "getFloat",
                        "setLong",
                        "getLong",
                        "setReference",
                        "takeReference");
        assertThat(CompilerRuntime.operandClasses()).contains(ReturnRegisters.class);
    }

    /// Generated code reaches storages, the pin stack and the borrow checker through the members it calls (milestone
    /// 5 design 8.7); what only the runtime does (recounting, immortality, the empty storage, the binding of host
    /// arrays) is not listed.
    @Test
    void theStorageMembersAreListedButNotTheRuntimes() {
        var storageMembers = namesOf(CompilerRuntime.COLUMN_STORAGE);

        assertThat(storageMembers)
                .containsExactlyInAnyOrder(
                        "create",
                        "length",
                        "tagColumn",
                        "boolColumn",
                        "intColumn",
                        "floatColumn",
                        "longColumn",
                        "referenceColumn",
                        "checkIndex",
                        "checkInsertIndex",
                        "isShared",
                        "detach",
                        "checkNotLent",
                        "reserveSlot",
                        "appendSlot",
                        "insertSlot",
                        "removeAt",
                        "swapRemove",
                        "removeLast",
                        "clear",
                        "fill",
                        "checkUnpinned",
                        "markForRemoval",
                        "removeMarked",
                        "setIntKey",
                        "setFloatKey",
                        "setLongKey",
                        "setReferenceKey",
                        "sortByKeys",
                        "sortElements",
                        "retain",
                        "release",
                        "requireReplaceable");
        assertThat(namesOf(CompilerRuntime.MAP_STORAGE))
                .containsExactlyInAnyOrder(
                        "create",
                        "length",
                        "entryCount",
                        "tagColumn",
                        "boolColumn",
                        "intColumn",
                        "floatColumn",
                        "longColumn",
                        "referenceColumn",
                        "removedColumn",
                        "hashColumn",
                        "indexColumn",
                        "firstSlot",
                        "nextSlot",
                        "checkFound",
                        "reserveEntry",
                        "appendEntry",
                        "removeEntry",
                        "clear",
                        "isShared",
                        "detach",
                        "retain",
                        "release",
                        "requireReplaceable");
        assertThat(namesOf(CompilerRuntime.PIN_STACK))
                .containsExactlyInAnyOrder(
                        "depth", "pin", "protect", "pin", "protect", "unwindTo", "protect", "pushScoped");
        assertThat(namesOf(CompilerRuntime.BORROW_CHECKS))
                .containsExactlyInAnyOrder(
                        "read",
                        "check",
                        "held",
                        "changed",
                        "read",
                        "check",
                        "held",
                        "changed",
                        "read",
                        "check",
                        "held",
                        "recordCaptures",
                        "checkCapture",
                        "checkSuspension");
        assertThat(CompilerRuntime.operandClasses())
                .contains(ColumnShape.class, ColumnStorage.class, MapStorage.class, PinStack.class, BorrowChecks.class);
        assertThat(CompilerRuntime.READ_ONLY_COLUMN_ACCESSORS)
                .extracting(CompilerRuntime.RuntimeMember::name)
                .containsExactly("removedColumn", "hashColumn", "indexColumn");
    }

    /// Generated code creates function values, reads and writes their captures, calls through their target and
    /// counts them through the members of milestone 6 design 12; what only the runtime does (the recount, the
    /// states of the arena, poisoning, an installation's immortal value) is not listed, and function values
    /// never change, so the borrow checker has no `changed` for them.
    @Test
    void theFunctionValueMembersAreListedButNotTheRuntimes() {
        assertThat(namesOf(CompilerRuntime.FUNCTION_SLOT)).containsExactly("newValue");
        assertThat(namesOf(CompilerRuntime.FUNCTION_VALUE))
                .containsExactlyInAnyOrder(
                        "target",
                        "intCapture",
                        "floatCapture",
                        "longCapture",
                        "referenceCapture",
                        "initInt",
                        "initFloat",
                        "initLong",
                        "initReference",
                        "retain",
                        "release");
        assertThat(CompilerRuntime.members())
                .contains(
                        CompilerRuntime.PIN_STACK_PROTECT_FUNCTION,
                        CompilerRuntime.PIN_STACK_PUSH_SCOPED,
                        CompilerRuntime.BORROW_CHECKS_READ_FUNCTION,
                        CompilerRuntime.BORROW_CHECKS_CHECK_FUNCTION,
                        CompilerRuntime.BORROW_CHECKS_HELD_FUNCTION,
                        CompilerRuntime.BORROW_CHECKS_RECORD_CAPTURES,
                        CompilerRuntime.BORROW_CHECKS_CHECK_CAPTURE);
        assertThat(CompilerRuntime.operandClasses()).contains(FunctionValue.class, FunctionSlot.class);
    }

    /// Each member of arrays and lists that maps share has its map counterpart, of the same name, owned by
    /// `MapStorage` or taking one; the others have none.
    @Test
    void eachSharedStorageMemberHasAMapCounterpart() {
        for (var member : List.of(
                CompilerRuntime.COLUMN_STORAGE_CREATE,
                CompilerRuntime.COLUMN_STORAGE_LENGTH,
                CompilerRuntime.COLUMN_STORAGE_INT_COLUMN,
                CompilerRuntime.COLUMN_STORAGE_IS_SHARED,
                CompilerRuntime.COLUMN_STORAGE_DETACH,
                CompilerRuntime.COLUMN_STORAGE_CLEAR,
                CompilerRuntime.COLUMN_STORAGE_RETAIN,
                CompilerRuntime.COLUMN_STORAGE_RELEASE,
                CompilerRuntime.COLUMN_STORAGE_REQUIRE_REPLACEABLE,
                CompilerRuntime.PIN_STACK_PIN,
                CompilerRuntime.PIN_STACK_PROTECT,
                CompilerRuntime.BORROW_CHECKS_READ,
                CompilerRuntime.BORROW_CHECKS_CHECK,
                CompilerRuntime.BORROW_CHECKS_HELD,
                CompilerRuntime.BORROW_CHECKS_CHANGED)) {
            var counterpart = CompilerRuntime.forStorage(member, CompilerRuntime.MAP_STORAGE);

            assertThat(CompilerRuntime.forStorage(member, CompilerRuntime.COLUMN_STORAGE))
                    .isSameAs(member);
            assertThat(counterpart.name()).isEqualTo(member.name());
            assertThat(counterpart.owner().equals(CompilerRuntime.MAP_STORAGE)
                            || counterpart.type().parameterList().contains(CompilerRuntime.MAP_STORAGE))
                    .as(member.name())
                    .isTrue();
        }
        assertThatThrownBy(() -> CompilerRuntime.forStorage(
                        CompilerRuntime.COLUMN_STORAGE_CHECK_INDEX, CompilerRuntime.MAP_STORAGE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static List<String> namesOf(ClassDesc owner) {
        return CompilerRuntime.members().stream()
                .filter(member -> member.owner().equals(owner))
                .map(CompilerRuntime.RuntimeMember::name)
                .toList();
    }
}
