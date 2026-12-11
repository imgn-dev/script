package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.CompilerRuntime.MemberKind;
import be.imgn.script.internal.runtime.support.WarmUpTarget;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class RuntimeWarmUpTest {

    /// Generated code calls the members of [CompilerRuntime#members()], and the event bridge unit those of
    /// [CompilerRuntime#eventBridgeMembers()] too (milestone 6 design 9.5).
    @Test
    void theWarmUpCallsEveryMethodGeneratedCodeCanCall() throws IOException {
        var called = new HashSet<String>();
        try (var input = Objects.requireNonNull(RuntimeWarmUp.class.getResourceAsStream("RuntimeWarmUp.class"))) {
            var model = ClassFile.of().parse(input.readAllBytes());
            for (var method : model.methods()) {
                for (var element : method.code().orElseThrow()) {
                    if (element instanceof InvokeInstruction invoke) {
                        called.add(invoke.owner().asSymbol().descriptorString()
                                + invoke.name().stringValue()
                                + invoke.typeSymbol().descriptorString());
                    }
                }
            }
        }

        var callable = Stream.concat(CompilerRuntime.members().stream(), CompilerRuntime.eventBridgeMembers().stream())
                .filter(member -> member.kind() != MemberKind.BOOTSTRAP_METHOD)
                .map(member -> member.owner().descriptorString()
                        + member.name()
                        + member.type().descriptorString())
                .toList();
        assertThat(called).containsAll(callable);
    }

    /// The warm-up's matches take every path of their code only if the warm-up target's factories return each
    /// permitted class of the sealed `Shape` and each constant of `Mode` (milestone 4 design 10.4): the type match
    /// tests `Round` and takes `Flat` without a test, and the enum match compares with `ON` and takes `OFF`.
    @Test
    void theTypesOfTheWarmUpsMatchesHaveValuesForEveryPath() {
        assertThat(WarmUpTarget.Shape.class.getPermittedSubclasses())
                .containsExactly(WarmUpTarget.Round.class, WarmUpTarget.Flat.class);
        assertThat(WarmUpTarget.shape(0)).isInstanceOf(WarmUpTarget.Round.class);
        assertThat(WarmUpTarget.shape(1)).isInstanceOf(WarmUpTarget.Flat.class);
        assertThat(WarmUpTarget.Mode.values()).containsExactly(WarmUpTarget.Mode.ON, WarmUpTarget.Mode.OFF);
        assertThat(WarmUpTarget.mode(0)).isEqualTo(WarmUpTarget.Mode.ON);
        assertThat(WarmUpTarget.mode(1)).isEqualTo(WarmUpTarget.Mode.OFF);
    }

    /// The first execution of an `invokedynamic` links its call site, which can happen near the end of the stack
    /// (design
    /// 4); the support classes use none (no lambdas, no string concatenation with `+`).
    @Test
    void noSupportClassUsesInvokedynamic() throws IOException {
        for (var model : supportClassModels()) {
            for (var method : model.methods()) {
                for (var element : method.code().stream()
                        .flatMap(code -> code.elementStream())
                        .toList()) {
                    assertThat(element)
                            .as("%s.%s", model.thisClass().asSymbol().displayName(), method.methodName())
                            .isNotInstanceOf(InvokeDynamicInstruction.class);
                }
            }
        }
    }

    /// A class initialiser would run on the first call from a script, possibly near the end of the stack, where a
    /// [StackOverflowError] would leave the class unusable; the support classes have none.
    @Test
    void noSupportClassHasAClassInitializer() throws IOException {
        var models = supportClassModels();

        assertThat(models).isNotEmpty();
        for (var model : models) {
            assertThat(model.methods())
                    .as(model.thisClass().asSymbol().displayName())
                    .noneMatch(method -> method.methodName().equalsString(ConstantDescs.CLASS_INIT_NAME));
        }
    }

    /// The classes of the runtime library that generated code, the event bridge unit's included, calls.
    private static List<ClassModel> supportClassModels() throws IOException {
        var owners = Stream.concat(CompilerRuntime.members().stream(), CompilerRuntime.eventBridgeMembers().stream())
                .map(member -> member.owner())
                .filter(owner -> owner.packageName().startsWith("be.imgn.script"))
                .distinct()
                .toList();
        var models = new ArrayList<ClassModel>();
        for (var owner : owners) {
            var descriptor = owner.descriptorString();
            var resource = "/" + descriptor.substring(1, descriptor.length() - 1) + ".class";
            try (var input = Objects.requireNonNull(RuntimeWarmUp.class.getResourceAsStream(resource))) {
                models.add(ClassFile.of().parse(input.readAllBytes()));
            }
        }
        return models;
    }
}
