package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.VectorMath;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class CompilerRuntimeTest {

    /// The allowlist names members by descriptor; this guards against a listed member that does not exist, or whose
    /// kind does not match the real method.
    @Test
    void everyListedMemberExistsWithTheListedKind() {
        for (var member : CompilerRuntime.members()) {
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
                .containsExactlyInAnyOrder("setInt", "getInt", "setFloat", "getFloat", "setReference", "takeReference");
        assertThat(CompilerRuntime.operandClasses()).contains(ReturnRegisters.class);
    }
}
