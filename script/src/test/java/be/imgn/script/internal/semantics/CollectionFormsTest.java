package be.imgn.script.internal.semantics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/// Which collection types have `==` and a text form (milestone 5 design 1.6); script structs and sum types, with and
/// without `toString`, are covered by the script suite's `collections/equality/` and `collections/text/`.
class CollectionFormsTest {

    private static final StructType VEC2 = new StructType(BuiltinStructs.VEC2);

    @Test
    void aCollectionHasEqualityWhenItsElementsHaveIt() {
        assertThat(CollectionForms.hasEquality(new ListType(BuiltinType.F32))).isTrue();
        assertThat(CollectionForms.hasEquality(new MapType(BuiltinType.STRING, new ArrayType(VEC2))))
                .isTrue();
        assertThat(CollectionForms.hasEquality(new ListType(new NullableType(TypeFixtures.HERO_TYPE))))
                .isTrue();
        assertThat(CollectionForms.hasEquality(new ListType(new OptionType(new ListType(BuiltinType.STRING)))))
                .isTrue();
    }

    @Test
    void aCollectionOfOpaqueValuesHasNoEqualityAtAnyDepth() {
        assertThat(CollectionForms.hasEquality(new ListType(TypeFixtures.OBJECT_TYPE)))
                .isFalse();
        assertThat(CollectionForms.hasEquality(new MapType(BuiltinType.I32, new NullableType(TypeFixtures.BASE_TYPE))))
                .isFalse();
        assertThat(CollectionForms.hasEquality(new OptionType(new ListType(new ListType(TypeFixtures.OBJECT_TYPE)))))
                .isFalse();
        assertThat(CollectionForms.hasEquality(
                        new ResultType(BuiltinType.I32, new ArrayType(TypeFixtures.HANDLE_TYPE))))
                .isFalse();
    }

    @Test
    void aCollectionHasATextFormWhenItsElementsHaveOne() {
        assertThat(CollectionForms.hasTextForm(new ListType(BuiltinType.BOOL))).isTrue();
        assertThat(CollectionForms.hasTextForm(new MapType(new NullableType(BuiltinType.STRING), new ArrayType(VEC2))))
                .isTrue();
        assertThat(CollectionForms.hasTextForm(new ListType(new ListType(BuiltinType.I32))))
                .isTrue();
    }

    @Test
    void aCollectionOfValuesWithoutATextFormHasNone() {
        assertThat(CollectionForms.hasTextForm(new ListType(new OptionType(BuiltinType.I32))))
                .isFalse();
        assertThat(CollectionForms.hasTextForm(new ListType(BuiltinType.UNIT))).isFalse();
        assertThat(CollectionForms.hasTextForm(new ListType(TypeFixtures.HERO_TYPE)))
                .isFalse();
        assertThat(CollectionForms.hasTextForm(new ListType(new NullableType(TypeFixtures.HERO_TYPE))))
                .isFalse();
        assertThat(CollectionForms.hasTextForm(new MapType(BuiltinType.I32, new ListType(TypeFixtures.OBJECT_TYPE))))
                .isFalse();
    }

    @Test
    void aTextFormOfBuiltInElementsRunsNoScriptCode() {
        assertThat(CollectionForms.textRunsScriptCode(new MapType(BuiltinType.STRING, new ListType(VEC2))))
                .isFalse();
    }
}
