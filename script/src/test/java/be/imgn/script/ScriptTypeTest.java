package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.semantics.BuiltinType;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptTypeTest {

    private static final List<ScriptType> TYPES =
            List.of(ScriptType.I32, ScriptType.F32, ScriptType.BOOL, ScriptType.STRING, ScriptType.VOID);

    @Test
    void typesAreNamedAsScriptsWriteThem() {
        assertThat(TYPES).extracting(ScriptType::name).containsExactly("i32", "f32", "bool", "string", "void");
        assertThat(TYPES).extracting(ScriptType::toString).containsExactly("i32", "f32", "bool", "string", "void");
    }

    @Test
    void typesMapExactlyToJavaClasses() {
        assertThat(TYPES)
                .extracting(HostTypes::toClass)
                .containsExactly(int.class, float.class, boolean.class, String.class, void.class);
        for (var type : TYPES) {
            assertThat(HostTypes.fromClass(HostTypes.toClass(type))).isSameAs(type);
        }
    }

    @Test
    void typesMapToTheCompilersTypes() {
        assertThat(TYPES)
                .extracting(HostTypes::toType)
                .containsExactly(
                        BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING, BuiltinType.UNIT);
        for (var type : TYPES) {
            assertThat(HostTypes.toScriptType(HostTypes.toType(type))).isSameAs(type);
        }
        assertThatThrownBy(() -> HostTypes.toScriptType(BuiltinType.ERROR))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the type '<error>' has no host API token");
    }

    @Test
    void boxedAndOtherClassesHaveNoScriptType() {
        for (var type : List.of(
                Integer.class, Float.class, Boolean.class, Void.class, long.class, Object.class, CharSequence.class)) {
            assertThatThrownBy(() -> HostTypes.fromClass(type))
                    .as(type.getName())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("the Java type " + type.getTypeName()
                            + " has no script type: only int, float, boolean, String and void map to script types");
        }
    }
}
