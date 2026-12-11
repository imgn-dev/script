package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.support.FunctionValue;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.IntegerEntry;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodType;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The linker units that pre-link host function shapes (design 10.2, plan amendments 4 and 24) and the shapes
/// of calls through function values (milestone 6 design 2.3).
class HostCallShapesTest {

    private static final List<MethodType> SHAPES = List.of(
            MethodType.methodType(void.class),
            MethodType.methodType(int.class, int.class, int.class),
            MethodType.methodType(float.class, float.class),
            MethodType.methodType(boolean.class, boolean.class, String.class),
            MethodType.methodType(String.class, String.class, int.class, float.class, boolean.class));

    private static final String FUNCTION_VALUE = "Lbe/imgn/script/internal/runtime/support/FunctionValue;";

    private static final List<MethodTypeDesc> VALUE_CALL_TYPES = List.of(
            MethodTypeDesc.ofDescriptor("(" + FUNCTION_VALUE + ")V"),
            MethodTypeDesc.ofDescriptor("(" + FUNCTION_VALUE + "II)I"),
            MethodTypeDesc.ofDescriptor("(" + FUNCTION_VALUE + "FZ)F"),
            MethodTypeDesc.ofDescriptor("(" + FUNCTION_VALUE + "Ljava/lang/String;J)D"));

    @Test
    void aLinkerUnitVerifiesAndPassesTheSandboxAudit() {
        for (var shape : SHAPES) {
            var bytes = HostCallShapes.linkerClassBytes(shape);

            assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                    .as("%s", shape)
                    .isEmpty();
            assertThat(SandboxAudit.violations(bytes)).as("%s", shape).isEmpty();
        }
    }

    /// Each method links two call sites of its kind, one whose target returns and one whose target throws.
    @Test
    void eachLinkerMethodHasTwoCallSitesOnTwoLinkageEntries() {
        var model = ClassFile.of().parse(HostCallShapes.linkerClassBytes(SHAPES.get(1)));

        assertThat(model.thisClass().asInternalName()).isEqualTo("script/$linker");
        assertThat(linkageIndices(model, HostCallShapes.MUTABLE_METHOD_NAME)).containsExactly(0, 1);
        assertThat(linkageIndices(model, HostCallShapes.CONSTANT_METHOD_NAME)).containsExactly(2, 3);
    }

    /// Linking a shape runs both methods to their trap; linking it again, or a type of the same erased shape, is a
    /// no-op.
    @Test
    void aShapeCanBeLinkedRepeatedly() {
        for (var shape : SHAPES) {
            HostCallShapes.ensureLinked(shape);
            HostCallShapes.ensureLinked(shape);
        }
    }

    /// A host function's records are erased to `Object` in its pre-linked shape, as declared classes are, so the
    /// linker names no record and one link serves every record (milestone 4 design 8.2).
    @Test
    void aRecordIsErasedToObjectInThePreLinkedShape() {
        var type = MethodType.methodType(ProbeSpot.class, ProbeSpot.class, float.class, ProbeSpot.class);

        HostCallShapes.ensureLinked(type);

        assertThat(HostCallShapes.isLinked(
                        MethodType.methodType(Object.class, Object.class, float.class, Object.class)))
                .isTrue();
        assertThat(HostCallShapes.isLinked(type)).isFalse();
    }

    /// The value-call linker of each shape calls `invokeExact` through a function value, as generated code
    /// does, and verifies and passes the audit (milestone 6 design 2.3).
    @Test
    void aValueCallLinkerVerifiesAndPassesTheSandboxAudit() {
        for (var type : VALUE_CALL_TYPES) {
            var bytes = HostCallShapes.valueCallLinkerClassBytes(HostCallShapes.valueCallShapeOf(type));

            assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                    .as("%s", type)
                    .isEmpty();
            assertThat(SandboxAudit.violations(bytes)).as("%s", type).isEmpty();
        }
    }

    /// Linking a value call links its erased shape, the function value first and other references as `Object`,
    /// once; linking it again is a no-op.
    @Test
    void aValueCallIsLinkedByItsErasedShape() {
        var type = MethodTypeDesc.ofDescriptor(
                "(" + FUNCTION_VALUE + "Ljava/lang/String;" + FUNCTION_VALUE + "F)" + "Ljava/lang/String;");

        HostCallShapes.ensureValueCallLinked(type);
        HostCallShapes.ensureValueCallLinked(type);

        assertThat(HostCallShapes.isValueCallLinked(MethodType.methodType(
                        Object.class, FunctionValue.class, Object.class, Object.class, float.class)))
                .isTrue();
        for (var other : VALUE_CALL_TYPES) {
            HostCallShapes.ensureValueCallLinked(other);
        }
    }

    private static List<Integer> linkageIndices(ClassModel model, String methodName) {
        var method = model.methods().stream()
                .filter(candidate -> candidate.methodName().equalsString(methodName))
                .findFirst()
                .orElseThrow();
        return method.code()
                .orElseThrow()
                .elementStream()
                .filter(InvokeDynamicInstruction.class::isInstance)
                .map(element -> ((InvokeDynamicInstruction) element)
                        .invokedynamic()
                        .bootstrap()
                        .arguments())
                .map(arguments -> ((IntegerEntry) arguments.getFirst()).intValue())
                .toList();
    }
}
