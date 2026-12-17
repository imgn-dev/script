package be.imgn.script.internal.semantics;

import static be.imgn.script.internal.semantics.TypeFixtures.BASE_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.CHAR_SEQUENCE_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY;
import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.HANDLE_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO_ARRAY_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.NAMED_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.OBJECT_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.SIBLING_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.SPECIAL_HANDLE_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.VILLAIN_TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.java.DeclaredClass;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssignabilityTest {

    private static final List<Type> SCRIPT_TYPES =
            List.of(BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING, BuiltinType.UNIT);

    private static final NullableType NULLABLE_STRING = new NullableType(BuiltinType.STRING);

    @Test
    void theTypesOfMilestone2AreAssignableOnlyToThemselves() {
        for (var from : SCRIPT_TYPES) {
            for (var to : SCRIPT_TYPES) {
                assertThat(Assignability.isAssignable(from, to))
                        .as("%s to %s", from, to)
                        .isEqualTo(from.equals(to));
            }
        }
    }

    @Test
    void neverIsAssignableToEveryTypeAndNothingButNeverToIt() {
        var types = List.of(
                BuiltinType.I32,
                BuiltinType.STRING,
                BuiltinType.UNIT,
                HERO_TYPE,
                NULLABLE_STRING,
                new OptionType(BuiltinType.I32),
                new ResultType(BuiltinType.UNIT, BuiltinType.STRING));
        for (var type : types) {
            assertThat(Assignability.isAssignable(NeverType.NEVER, type))
                    .as("never to %s", type)
                    .isTrue();
            assertThat(Assignability.isAssignable(type, NeverType.NEVER))
                    .as("%s to never", type)
                    .isFalse();
            assertThat(Assignability.widerOf(NeverType.NEVER, type)).isEqualTo(type);
            assertThat(Assignability.widerOf(type, NeverType.NEVER)).isEqualTo(type);
        }
    }

    @Test
    void theTypeArgumentsOfOptionAndResultAreInvariant() {
        assertThat(Assignability.isAssignable(new OptionType(HERO_TYPE), new OptionType(HERO_TYPE)))
                .isTrue();
        assertThat(Assignability.isAssignable(new OptionType(HERO_TYPE), new OptionType(ENTITY_TYPE)))
                .isFalse();
        assertThat(Assignability.isAssignable(new OptionType(BuiltinType.STRING), new OptionType(NULLABLE_STRING)))
                .isFalse();
        assertThat(Assignability.isAssignable(
                        new ResultType(HERO_TYPE, BuiltinType.STRING), new ResultType(ENTITY_TYPE, BuiltinType.STRING)))
                .isFalse();
        assertThat(Assignability.isAssignable(
                        new ResultType(BuiltinType.I32, HERO_TYPE), new ResultType(BuiltinType.I32, ENTITY_TYPE)))
                .isFalse();
        assertThat(Assignability.widerOf(new OptionType(HERO_TYPE), new OptionType(ENTITY_TYPE)))
                .isNull();
    }

    /// The element types of arrays and lists are invariant (milestone 5 design 1.1), and an array is not a
    /// list. Function types are equal structurally and invariant (milestone 6 design 1.1): no parameter or
    /// result type converts, not even to a nullable or a supertype.
    @Test
    void functionTypesAreAssignableOnlyToTheSameFunctionType() {
        var heroToString = new FunctionType(List.of(HERO_TYPE), BuiltinType.STRING);

        assertThat(Assignability.isAssignable(heroToString, new FunctionType(List.of(HERO_TYPE), BuiltinType.STRING)))
                .isTrue();
        assertThat(Assignability.isAssignable(heroToString, new FunctionType(List.of(ENTITY_TYPE), BuiltinType.STRING)))
                .isFalse();
        assertThat(Assignability.isAssignable(heroToString, new FunctionType(List.of(HERO_TYPE), NULLABLE_STRING)))
                .isFalse();
        assertThat(Assignability.isAssignable(heroToString, new FunctionType(List.of(), BuiltinType.STRING)))
                .isFalse();
        assertThat(Assignability.isAssignable(
                        new FunctionType(List.of(), BuiltinType.UNIT), new FunctionType(List.of(), BuiltinType.I32)))
                .isFalse();
        assertThat(Assignability.isAssignable(NeverType.NEVER, heroToString)).isTrue();
        assertThat(Assignability.isAssignable(heroToString, new ListType(heroToString)))
                .isFalse();
        assertThat(Assignability.widerOf(heroToString, new FunctionType(List.of(ENTITY_TYPE), BuiltinType.STRING)))
                .isNull();
    }

    @Test
    void collectionsAreAssignableOnlyToTheSameCollectionType() {
        assertThat(Assignability.isAssignable(new ListType(HERO_TYPE), new ListType(HERO_TYPE)))
                .isTrue();
        assertThat(Assignability.isAssignable(new ListType(HERO_TYPE), new ListType(ENTITY_TYPE)))
                .isFalse();
        assertThat(Assignability.isAssignable(new ArrayType(BuiltinType.STRING), new ArrayType(NULLABLE_STRING)))
                .isFalse();
        assertThat(Assignability.isAssignable(new ArrayType(BuiltinType.I32), new ListType(BuiltinType.I32)))
                .isFalse();
        assertThat(Assignability.isAssignable(
                        new ListType(new ListType(HERO_TYPE)), new ListType(new ListType(ENTITY_TYPE))))
                .isFalse();
        assertThat(Assignability.isAssignable(NeverType.NEVER, new ArrayType(HERO_TYPE)))
                .isTrue();
        assertThat(Assignability.widerOf(new ListType(HERO_TYPE), new ListType(ENTITY_TYPE)))
                .isNull();
    }

    @Test
    void aDeclaredClassIsAssignableToItsDeclaredSupertypes() {
        assertThat(Assignability.isAssignable(HERO_TYPE, ENTITY_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(HERO_TYPE, NAMED_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(ENTITY_TYPE, HERO_TYPE)).isFalse();
        assertThat(Assignability.isAssignable(HERO_TYPE, VILLAIN_TYPE)).isFalse();
        assertThat(Assignability.isAssignable(SIBLING_TYPE, ENTITY_TYPE)).isFalse();
    }

    @Test
    void declaredClassTypesCompareByValue() {
        var sameEntity = new JavaClassType(new DeclaredClass(TypeFixtures.Entity.class, "Entity"));

        assertThat(sameEntity).isEqualTo(ENTITY_TYPE);
        assertThat(Assignability.isAssignable(sameEntity, ENTITY_TYPE)).isTrue();
        assertThat(new JavaClassType(ENTITY)).hasSameHashCodeAs(ENTITY_TYPE);
    }

    @Test
    void aNonNullValueIsAssignableToTheNullableFormOfItsSupertypes() {
        assertThat(Assignability.isAssignable(HERO_TYPE, new NullableType(HERO_TYPE)))
                .isTrue();
        assertThat(Assignability.isAssignable(HERO_TYPE, new NullableType(ENTITY_TYPE)))
                .isTrue();
        assertThat(Assignability.isAssignable(BuiltinType.STRING, NULLABLE_STRING))
                .isTrue();
        assertThat(Assignability.isAssignable(new NullableType(HERO_TYPE), new NullableType(ENTITY_TYPE)))
                .isTrue();
        assertThat(Assignability.isAssignable(new NullableType(ENTITY_TYPE), new NullableType(HERO_TYPE)))
                .isFalse();
    }

    @Test
    void aNullableValueIsAssignableToNoNonNullType() {
        assertThat(Assignability.isAssignable(new NullableType(HERO_TYPE), HERO_TYPE))
                .isFalse();
        assertThat(Assignability.isAssignable(new NullableType(HERO_TYPE), ENTITY_TYPE))
                .isFalse();
        assertThat(Assignability.isAssignable(NULLABLE_STRING, BuiltinType.STRING))
                .isFalse();
        assertThat(Assignability.isAssignable(new NullableType(HERO_TYPE), OBJECT_TYPE))
                .isFalse();
        assertThat(Assignability.isAssignable(NULLABLE_STRING, OBJECT_TYPE)).isFalse();
    }

    @Test
    void nullIsAssignableToEveryNullableTypeAndNothingElse() {
        assertThat(Assignability.isAssignable(NullType.NULL, new NullableType(HERO_TYPE)))
                .isTrue();
        assertThat(Assignability.isAssignable(NullType.NULL, NULLABLE_STRING)).isTrue();
        assertThat(Assignability.isAssignable(NullType.NULL, new NullableType(HANDLE_TYPE)))
                .isTrue();
        assertThat(Assignability.isAssignable(NullType.NULL, NullType.NULL)).isTrue();
        for (var type : List.of(BuiltinType.STRING, BuiltinType.I32, HERO_TYPE, OBJECT_TYPE)) {
            assertThat(Assignability.isAssignable(NullType.NULL, type))
                    .as("%s", type)
                    .isFalse();
        }
    }

    @Test
    void anOpaqueTypeAcceptsDeclaredOpaqueAndStringValuesOfItsJavaSubtypes() {
        assertThat(Assignability.isAssignable(HERO_TYPE, OBJECT_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(HERO_TYPE, BASE_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(SIBLING_TYPE, BASE_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(BuiltinType.STRING, OBJECT_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(BuiltinType.STRING, CHAR_SEQUENCE_TYPE))
                .isTrue();
        assertThat(Assignability.isAssignable(SPECIAL_HANDLE_TYPE, HANDLE_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(HERO_ARRAY_TYPE, OBJECT_TYPE)).isTrue();
        assertThat(Assignability.isAssignable(HANDLE_TYPE, SPECIAL_HANDLE_TYPE)).isFalse();
        assertThat(Assignability.isAssignable(HERO_TYPE, HANDLE_TYPE)).isFalse();
        assertThat(Assignability.isAssignable(BuiltinType.STRING, HANDLE_TYPE)).isFalse();
        assertThat(Assignability.isAssignable(BuiltinType.I32, OBJECT_TYPE)).isFalse();
    }

    @Test
    void anOpaqueValueIsAssignableToADeclaredSupertypeButNotToString() {
        assertThat(Assignability.isAssignable(new OpaqueType(TypeFixtures.Hero.class), ENTITY_TYPE))
                .isTrue();
        assertThat(Assignability.isAssignable(BASE_TYPE, ENTITY_TYPE)).isFalse();
        assertThat(Assignability.isAssignable(CHAR_SEQUENCE_TYPE, BuiltinType.STRING))
                .isFalse();
        assertThat(Assignability.isAssignable(OBJECT_TYPE, BuiltinType.STRING)).isFalse();
    }

    @Test
    void stringIsNotADeclaredClassValue() {
        var declaredCharSequence = new JavaClassType(new DeclaredClass(CharSequence.class, "Text"));

        assertThat(Assignability.isAssignable(BuiltinType.STRING, declaredCharSequence))
                .isFalse();
    }

    @Test
    void aJavaPrimitiveTypeIsAssignableOnlyToItself() {
        var javaDouble = new JavaPrimitiveType(JavaPrimitiveKind.DOUBLE);

        assertThat(Assignability.isAssignable(javaDouble, new JavaPrimitiveType(JavaPrimitiveKind.DOUBLE)))
                .isTrue();
        assertThat(Assignability.isAssignable(javaDouble, new JavaPrimitiveType(JavaPrimitiveKind.SHORT)))
                .isFalse();
        assertThat(Assignability.isAssignable(BuiltinType.F32, javaDouble)).isFalse();
        assertThat(Assignability.isAssignable(javaDouble, BuiltinType.F32)).isFalse();
        assertThat(Assignability.isAssignable(javaDouble, OBJECT_TYPE)).isFalse();
    }

    @Test
    void theWiderOfTwoTypesIsTheOneTheOtherIsAssignableTo() {
        assertThat(Assignability.widerOf(HERO_TYPE, ENTITY_TYPE)).isEqualTo(ENTITY_TYPE);
        assertThat(Assignability.widerOf(ENTITY_TYPE, HERO_TYPE)).isEqualTo(ENTITY_TYPE);
        assertThat(Assignability.widerOf(BuiltinType.STRING, NULLABLE_STRING)).isEqualTo(NULLABLE_STRING);
        assertThat(Assignability.widerOf(NullType.NULL, NULLABLE_STRING)).isEqualTo(NULLABLE_STRING);
        assertThat(Assignability.widerOf(BuiltinType.I32, BuiltinType.I32)).isEqualTo(BuiltinType.I32);
        assertThat(Assignability.widerOf(HERO_TYPE, VILLAIN_TYPE)).isNull();
        assertThat(Assignability.widerOf(BuiltinType.STRING, NullType.NULL)).isNull();
        assertThat(Assignability.widerOf(BuiltinType.I32, BuiltinType.F32)).isNull();
    }

    @Test
    void displayNamesAreThoseOfDiagnostics() {
        assertThat(HERO_TYPE.displayName()).isEqualTo("Hero");
        assertThat(new NullableType(HERO_TYPE).displayName()).isEqualTo("Hero?");
        assertThat(NULLABLE_STRING.displayName()).isEqualTo("string?");
        assertThat(HANDLE_TYPE.displayName())
                .isEqualTo("<opaque be.imgn.script.internal.semantics.TypeFixtures$Handle>");
        assertThat(HERO_ARRAY_TYPE.displayName())
                .isEqualTo("<opaque be.imgn.script.internal.semantics.TypeFixtures$Hero[]>");
        assertThat(new JavaPrimitiveType(JavaPrimitiveKind.CHAR).displayName()).isEqualTo("char");
        assertThat(NullType.NULL.displayName()).isEqualTo("null");
        assertThat(new ListType(HERO_TYPE).displayName()).isEqualTo("List<Hero>");
        assertThat(new ArrayType(new OptionType(new ListType(BuiltinType.STRING))).displayName())
                .isEqualTo("Array<Option<List<string>>>");
    }

    @Test
    void onlyJavaClassOpaqueAndStringTypesCanBeNullable() {
        assertThat(new NullableType(HANDLE_TYPE).base()).isEqualTo(HANDLE_TYPE);
        for (var type : List.of(
                BuiltinType.I32,
                BuiltinType.F32,
                BuiltinType.BOOL,
                BuiltinType.UNIT,
                NULLABLE_STRING,
                NullType.NULL,
                new ListType(BuiltinType.I32),
                new JavaPrimitiveType(JavaPrimitiveKind.DOUBLE))) {
            assertThatThrownBy(() -> new NullableType(type))
                    .as("%s", type)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
