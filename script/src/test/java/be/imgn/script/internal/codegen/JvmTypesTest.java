package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.JavaPrimitiveKind;
import be.imgn.script.internal.semantics.JavaPrimitiveType;
import be.imgn.script.internal.semantics.NullType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeFixtures;
import java.lang.classfile.TypeKind;
import java.util.List;
import org.junit.jupiter.api.Test;

class JvmTypesTest {

    @Test
    void theBuiltInTypesKeepTheirJvmTypes() {
        assertThat(descriptors(List.of(
                        BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING, BuiltinType.UNIT)))
                .containsExactly("I", "F", "Z", "Ljava/lang/String;", "V");
        assertThat(JvmTypes.typeKindOf(BuiltinType.BOOL)).isEqualTo(TypeKind.INT);
        assertThat(JvmTypes.typeKindOf(BuiltinType.STRING)).isEqualTo(TypeKind.REFERENCE);
    }

    @Test
    void aDeclaredClassTypeIsItsClassAndItsNullableFormToo() {
        var hero = TypeFixtures.HERO_TYPE;

        assertThat(descriptors(List.of(hero, new NullableType(hero))))
                .containsExactly(
                        "Lbe/imgn/script/internal/semantics/TypeFixtures$Hero;",
                        "Lbe/imgn/script/internal/semantics/TypeFixtures$Hero;");
        assertThat(JvmTypes.typeKindOf(hero)).isEqualTo(TypeKind.REFERENCE);
        assertThat(JvmTypes.typeKindOf(new NullableType(hero))).isEqualTo(TypeKind.REFERENCE);
    }

    @Test
    void aNullableStringIsAString() {
        var nullableString = new NullableType(BuiltinType.STRING);

        assertThat(JvmTypes.descriptorOf(nullableString).descriptorString()).isEqualTo("Ljava/lang/String;");
        assertThat(JvmTypes.typeKindOf(nullableString)).isEqualTo(TypeKind.REFERENCE);
    }

    @Test
    void anOpaqueTypeIsItsClassArraysIncluded() {
        assertThat(descriptors(List.of(
                        TypeFixtures.HANDLE_TYPE,
                        TypeFixtures.OBJECT_TYPE,
                        TypeFixtures.HERO_ARRAY_TYPE,
                        new NullableType(TypeFixtures.HANDLE_TYPE))))
                .containsExactly(
                        "Lbe/imgn/script/internal/semantics/TypeFixtures$Handle;",
                        "Ljava/lang/Object;",
                        "[Lbe/imgn/script/internal/semantics/TypeFixtures$Hero;",
                        "Lbe/imgn/script/internal/semantics/TypeFixtures$Handle;");
        assertThat(JvmTypes.typeKindOf(TypeFixtures.HERO_ARRAY_TYPE)).isEqualTo(TypeKind.REFERENCE);
    }

    @Test
    void theTypeOfNullIsObject() {
        assertThat(JvmTypes.descriptorOf(NullType.NULL).descriptorString()).isEqualTo("Ljava/lang/Object;");
        assertThat(JvmTypes.typeKindOf(NullType.NULL)).isEqualTo(TypeKind.REFERENCE);
    }

    @Test
    void aJavaPrimitiveTypeIsItsPrimitive() {
        var kinds = List.of(JavaPrimitiveKind.values());

        assertThat(descriptors(kinds.stream().<Type>map(JavaPrimitiveType::new).toList()))
                .containsExactly("J", "D", "S", "B", "C");
        assertThat(kinds.stream()
                        .map(kind -> JvmTypes.typeKindOf(new JavaPrimitiveType(kind)))
                        .toList())
                .containsExactly(TypeKind.LONG, TypeKind.DOUBLE, TypeKind.SHORT, TypeKind.BYTE, TypeKind.CHAR);
    }

    private static List<String> descriptors(List<Type> types) {
        return types.stream()
                .map(type -> JvmTypes.descriptorOf(type).descriptorString())
                .toList();
    }
}
