package be.imgn.script.internal.semantics;

import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY;
import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.NAMED;
import static be.imgn.script.internal.semantics.TypeFixtures.VILLAIN_TYPE;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.java.JavaValueType;
import be.imgn.script.internal.semantics.OverloadResolver.Resolution;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The rules of overload resolution (milestone 3 design 4.2), on candidates built directly from value types.
class OverloadResolverTest {

    private static final JavaValueType ENTITY_PARAMETER = new JavaValueType.Declared(ENTITY, false);
    private static final JavaValueType HERO_PARAMETER = new JavaValueType.Declared(HERO, false);
    private static final JavaValueType NULLABLE_HERO_PARAMETER = new JavaValueType.Declared(HERO, true);
    private static final JavaValueType NAMED_PARAMETER = new JavaValueType.Declared(NAMED, false);
    private static final JavaValueType STRING_PARAMETER = new JavaValueType.JavaString(false);
    private static final JavaValueType NULLABLE_STRING_PARAMETER = new JavaValueType.JavaString(true);
    private static final JavaValueType BASE_PARAMETER =
            new JavaValueType.Opaque(TypeFixtures.Base.class, TypeFixtures.Base.class, false);
    private static final JavaValueType OBJECT_PARAMETER = new JavaValueType.Opaque(Object.class, Object.class, false);
    private static final Type DOUBLE = new JavaPrimitiveType(JavaPrimitiveKind.DOUBLE);
    private static final Type SHORT = new JavaPrimitiveType(JavaPrimitiveKind.SHORT);
    private static final Type BYTE = new JavaPrimitiveType(JavaPrimitiveKind.BYTE);
    private static final Type CHAR = new JavaPrimitiveType(JavaPrimitiveKind.CHAR);

    @Test
    void theMostSpecificApplicableCandidateWins() {
        var onObject = method(OBJECT_PARAMETER);
        var onEntity = method(ENTITY_PARAMETER);
        var onHero = method(HERO_PARAMETER);
        var candidates = List.of(onObject, onEntity, onHero);

        assertThat(resolve(candidates, HERO_TYPE)).isEqualTo(new Resolution.Resolved(onHero));
        assertThat(resolve(candidates, ENTITY_TYPE)).isEqualTo(new Resolution.Resolved(onEntity));
        assertThat(resolve(candidates, VILLAIN_TYPE)).isEqualTo(new Resolution.Resolved(onEntity));
        assertThat(resolve(candidates, BuiltinType.STRING)).isEqualTo(new Resolution.Resolved(onObject));
    }

    @Test
    void stringIsMoreSpecificThanObject() {
        var onObject = method(OBJECT_PARAMETER);
        var onString = method(STRING_PARAMETER);

        assertThat(resolve(List.of(onObject, onString), BuiltinType.STRING))
                .isEqualTo(new Resolution.Resolved(onString));
    }

    @Test
    void theChoiceDoesNotDependOnTheCandidatesOrder() {
        var candidates =
                new ArrayList<>(List.of(method(OBJECT_PARAMETER), method(ENTITY_PARAMETER), method(HERO_PARAMETER)));
        var expected = resolve(candidates, HERO_TYPE);

        Collections.reverse(candidates);

        assertThat(resolve(candidates, HERO_TYPE)).isEqualTo(expected);
    }

    @Test
    void nullAppliesOnlyToNullableParameters() {
        var onHero = method(HERO_PARAMETER);
        var onNullableString = method(NULLABLE_STRING_PARAMETER);

        assertThat(resolve(List.of(onHero, onNullableString), NullType.NULL))
                .isEqualTo(new Resolution.Resolved(onNullableString));
        assertThat(resolve(List.of(onHero, method(STRING_PARAMETER)), NullType.NULL))
                .isEqualTo(new Resolution.NoneApplicable());
    }

    @Test
    void aNullableValueAppliesOnlyToNullableParameters() {
        var onEntity = method(ENTITY_PARAMETER);
        var onNullableHero = method(NULLABLE_HERO_PARAMETER);

        assertThat(resolve(List.of(onEntity, onNullableHero), new NullableType(HERO_TYPE)))
                .isEqualTo(new Resolution.Resolved(onNullableHero));
        assertThat(resolve(List.of(onEntity, onNullableHero), HERO_TYPE))
                .as("specificity compares Java types, whatever their nullness")
                .isEqualTo(new Resolution.Resolved(onNullableHero));
    }

    @Test
    void noCandidateOfTheCallsArityApplies() {
        var candidates = List.of(method(HERO_PARAMETER), method(HERO_PARAMETER, HERO_PARAMETER));

        assertThat(OverloadResolver.resolve(candidates, List.of(), JavaClasses.EMPTY))
                .isEqualTo(new Resolution.NoneApplicable());
        assertThat(resolve(candidates, BuiltinType.I32)).isEqualTo(new Resolution.NoneApplicable());
    }

    @Test
    void anAmbiguityNamesTheFirstTwoMaximallySpecificCandidatesInOrder() {
        // A hero is a Named and a Base, neither of which is a subtype of the other.
        var onNamed = method(NAMED_PARAMETER);
        var onBase = method(BASE_PARAMETER);
        var onObject = method(OBJECT_PARAMETER);

        assertThat(resolve(List.of(onObject, onNamed, onBase), HERO_TYPE))
                .isEqualTo(new Resolution.Ambiguous(onNamed, onBase));
        assertThat(resolve(List.of(onBase, onObject, onNamed), HERO_TYPE))
                .isEqualTo(new Resolution.Ambiguous(onBase, onNamed));
    }

    @Test
    void crossedParameterTypesAreAmbiguous() {
        var entityThenHero = method(ENTITY_PARAMETER, HERO_PARAMETER);
        var heroThenEntity = method(HERO_PARAMETER, ENTITY_PARAMETER);
        var candidates = List.of(entityThenHero, heroThenEntity);

        assertThat(OverloadResolver.resolve(candidates, List.of(HERO_TYPE, HERO_TYPE), JavaClasses.EMPTY))
                .isEqualTo(new Resolution.Ambiguous(entityThenHero, heroThenEntity));
        assertThat(OverloadResolver.resolve(candidates, List.of(HERO_TYPE, ENTITY_TYPE), JavaClasses.EMPTY))
                .isEqualTo(new Resolution.Resolved(heroThenEntity));
    }

    @Test
    void primitivesAreOrderedAsJavaOrdersThem() {
        var order = List.of(byte.class, short.class, int.class, long.class, float.class, double.class);
        for (var narrower = 0; narrower < order.size(); narrower++) {
            for (var wider = 0; wider < order.size(); wider++) {
                var first = primitiveMethod(order.get(narrower));
                var second = primitiveMethod(order.get(wider));
                assertThat(OverloadResolver.isMoreSpecific(first, second))
                        .as("%s than %s", order.get(narrower), order.get(wider))
                        .isEqualTo(narrower <= wider);
            }
        }
    }

    @Test
    void charIsMoreSpecificThanIntAndWiderTypesOnly() {
        var onChar = primitiveMethod(char.class);

        assertThat(OverloadResolver.isMoreSpecific(onChar, primitiveMethod(int.class)))
                .isTrue();
        assertThat(OverloadResolver.isMoreSpecific(onChar, primitiveMethod(double.class)))
                .isTrue();
        assertThat(OverloadResolver.isMoreSpecific(onChar, primitiveMethod(short.class)))
                .isFalse();
        assertThat(OverloadResolver.isMoreSpecific(primitiveMethod(byte.class), onChar))
                .isFalse();
        assertThat(OverloadResolver.isMoreSpecific(primitiveMethod(boolean.class), primitiveMethod(int.class)))
                .isFalse();
    }

    @Test
    void primitivesAndReferencesAreUnrelated() {
        var onInt = primitiveMethod(int.class);
        var onObject = method(OBJECT_PARAMETER);

        assertThat(OverloadResolver.isMoreSpecific(onInt, onObject)).isFalse();
        assertThat(OverloadResolver.isMoreSpecific(onObject, onInt)).isFalse();
    }

    @Test
    void scriptNumbersWidenOnlyWithoutLoss() {
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.I32, BuiltinType.I64))
                .isFalse();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.I64, DOUBLE)).isFalse();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.I64, BuiltinType.F32))
                .isFalse();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.I32, DOUBLE)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.F32, DOUBLE)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.I32, BuiltinType.F32))
                .isFalse();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.F32, BuiltinType.I64))
                .isFalse();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.I32, SHORT)).isFalse();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.BOOL, BuiltinType.I32))
                .isFalse();
        assertThat(OverloadResolver.isWidenedTo(BuiltinType.STRING, BuiltinType.I64))
                .isFalse();
    }

    @Test
    void javaPrimitivesWidenAsJavaDoesExceptWithLoss() {
        assertThat(OverloadResolver.isWidenedTo(BYTE, SHORT)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(SHORT, BuiltinType.I32)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(CHAR, BuiltinType.I32)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(CHAR, BuiltinType.F32)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(BYTE, DOUBLE)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(SHORT, BuiltinType.I64)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(CHAR, BuiltinType.I64)).isTrue();
        assertThat(OverloadResolver.isWidenedTo(BYTE, CHAR)).isFalse();
        assertThat(OverloadResolver.isWidenedTo(CHAR, SHORT)).isFalse();
        assertThat(OverloadResolver.isWidenedTo(DOUBLE, BuiltinType.F32)).isFalse();
    }

    @Test
    void anI32ChoosesDoubleAndNeverLongOrFloat() {
        var onLong = primitiveMethod(long.class);
        var onFloat = primitiveMethod(float.class);
        var onDouble = primitiveMethod(double.class);

        assertThat(resolve(List.of(onDouble, onLong), BuiltinType.I32)).isEqualTo(new Resolution.Resolved(onDouble));
        assertThat(resolve(List.of(onLong), BuiltinType.I32)).isEqualTo(new Resolution.NoneApplicable());
        assertThat(resolve(List.of(onDouble, onFloat), BuiltinType.I32)).isEqualTo(new Resolution.Resolved(onDouble));
        assertThat(resolve(List.of(onDouble, onFloat), BuiltinType.F32)).isEqualTo(new Resolution.Resolved(onFloat));
        assertThat(resolve(List.of(onFloat), BuiltinType.I32)).isEqualTo(new Resolution.NoneApplicable());
    }

    @Test
    void anI64ChoosesLongOnly() {
        var onInt = primitiveMethod(int.class);
        var onLong = primitiveMethod(long.class);
        var onDouble = primitiveMethod(double.class);

        assertThat(resolve(List.of(onDouble, onLong, onInt), BuiltinType.I64))
                .isEqualTo(new Resolution.Resolved(onLong));
        assertThat(resolve(List.of(onDouble, onInt), BuiltinType.I64)).isEqualTo(new Resolution.NoneApplicable());
    }

    private static Resolution resolve(List<JavaMethod> candidates, Type argumentType) {
        return OverloadResolver.resolve(candidates, List.of(argumentType), JavaClasses.EMPTY);
    }

    private static JavaMethod primitiveMethod(Class<?> parameterType) {
        return method(new JavaValueType.Primitive(parameterType));
    }

    private static JavaMethod method(JavaValueType... parameters) {
        return new JavaMethod(
                ENTITY,
                "m",
                JavaMethod.Kind.INSTANCE_METHOD,
                List.of(parameters),
                new JavaValueType.Primitive(void.class),
                null,
                Object.class.getConstructors()[0]);
    }
}
