package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.java.DeclarationFixtures.Boss;
import be.imgn.script.internal.java.DeclarationFixtures.Monster;
import be.imgn.script.internal.java.DeclarationFixtures.Named;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.semantics.BuiltinType;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptTypeTest {

    private static final List<ScriptType> TYPES = List.of(
            ScriptType.I32, ScriptType.I64, ScriptType.F32, ScriptType.BOOL, ScriptType.STRING, ScriptType.VOID);

    @Test
    void typesAreNamedAsScriptsWriteThem() {
        assertThat(TYPES).extracting(ScriptType::name).containsExactly("i32", "i64", "f32", "bool", "string", "void");
        assertThat(TYPES)
                .extracting(ScriptType::toString)
                .containsExactly("i32", "i64", "f32", "bool", "string", "void");
    }

    @Test
    void typesMapExactlyToJavaClasses() {
        assertThat(TYPES)
                .extracting(HostTypes::toClass)
                .containsExactly(int.class, long.class, float.class, boolean.class, String.class, void.class);
        for (var type : TYPES) {
            assertThat(HostTypes.fromClass(HostTypes.toClass(type))).isSameAs(type);
        }
    }

    @Test
    void typesMapToTheCompilersTypes() {
        assertThat(TYPES)
                .extracting(HostTypes::toType)
                .containsExactly(
                        BuiltinType.I32,
                        BuiltinType.I64,
                        BuiltinType.F32,
                        BuiltinType.BOOL,
                        BuiltinType.STRING,
                        BuiltinType.UNIT);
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
                Integer.class,
                Long.class,
                Float.class,
                Boolean.class,
                Void.class,
                double.class,
                Object.class,
                CharSequence.class)) {
            assertThatThrownBy(() -> HostTypes.fromClass(type))
                    .as(type.getName())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("the Java type " + type.getTypeName()
                            + " has no script type: only int, long, float, boolean, String and void map to script "
                            + "types");
        }
    }

    @Test
    void theConstantsStayTheOnlyTokensOfTheirTypes() {
        for (var type : TYPES) {
            assertThat(type.isNullable()).isFalse();
            assertThat(TYPES.stream().filter(type::equals)).containsExactly(type);
        }
    }

    @Test
    void aClassTokenIsNamedByTheJavaName() {
        var monster = ScriptType.of(Monster.class);

        assertThat(monster.name()).isEqualTo(Monster.class.getName());
        assertThat(monster).hasToString(Monster.class.getName());
        assertThat(monster.isNullable()).isFalse();
        assertThat(monster.nullable().name()).isEqualTo(Monster.class.getName() + "?");
        assertThat(monster.nullable().isNullable()).isTrue();
    }

    @Test
    void tokensOfOneTypeAreEqual() {
        assertThat(ScriptType.of(Monster.class))
                .isEqualTo(ScriptType.of(Monster.class))
                .hasSameHashCodeAs(ScriptType.of(Monster.class))
                .isNotEqualTo(ScriptType.of(Monster.class).nullable())
                .isNotEqualTo(ScriptType.of(Boss.class))
                .isNotEqualTo(ScriptType.STRING);
        assertThat(ScriptType.of(Monster.class).nullable())
                .isEqualTo(ScriptType.of(Monster.class).nullable())
                .hasSameHashCodeAs(ScriptType.of(Monster.class).nullable());
        assertThat(ScriptType.STRING.nullable())
                .isEqualTo(ScriptType.STRING.nullable())
                .hasSameHashCodeAs(ScriptType.STRING.nullable())
                .isNotEqualTo(ScriptType.STRING);
    }

    @Test
    void onlyClassTypesAndStringAreNullable() {
        var nullableString = ScriptType.STRING.nullable();

        assertThat(nullableString.name()).isEqualTo("string?");
        assertThat(nullableString.isNullable()).isTrue();
        assertThat(nullableString.nullable()).isEqualTo(nullableString);
        for (var type : List.of(ScriptType.I32, ScriptType.I64, ScriptType.F32, ScriptType.BOOL, ScriptType.VOID)) {
            assertThatThrownBy(type::nullable)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("'" + type.name() + "' cannot be nullable: only Java class types and 'string' can be "
                            + "nullable");
        }
    }

    @Test
    void ofRejectsOnlyClassesNoEngineCanDeclare() {
        assertThat(ScriptType.of(Named.class).name()).isEqualTo(Named.class.getName());
        assertThat(ScriptType.of(ApiAccess.class).name()).isEqualTo(ApiAccess.class.getName());

        for (var type : List.of(
                int.class,
                long.class,
                Long.class,
                void.class,
                Monster[].class,
                String.class,
                Integer.class,
                Object.class)) {
            assertThatThrownBy(() -> ScriptType.of(type))
                    .as(type.getName())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("cannot declare " + type.getName() + ": ");
        }
        assertThatThrownBy(() -> ScriptType.of(Class.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare java.lang.Class: it leads to reflection, class loading or method handles");
    }

    @Test
    @SuppressWarnings("NullAway")
    void ofRejectsNull() {
        assertThatThrownBy(() -> ScriptType.of(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("declaredClass");
    }

    @Test
    void classAndNullableTokensDoNotMapToTheCompilersTypes() {
        for (var type : List.of(ScriptType.of(Monster.class), ScriptType.STRING.nullable())) {
            assertThatThrownBy(() -> HostTypes.toType(type))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("the type '" + type.name() + "' cannot be used here");
        }
    }
}
