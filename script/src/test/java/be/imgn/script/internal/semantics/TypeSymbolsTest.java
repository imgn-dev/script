package be.imgn.script.internal.semantics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.List;
import org.junit.jupiter.api.Test;

class TypeSymbolsTest {

    private static final SourceSpan SPAN = new SourceSpan(0, 0);
    private static final TypeOrigin ORIGIN = new TypeOrigin.ModuleOrigin("test");

    @Test
    void aStructsFieldsAreDefinedOnce() {
        var symbol = new StructSymbol("Point", ORIGIN, SPAN);

        assertThatThrownBy(symbol::fields).isInstanceOf(IllegalStateException.class);
        var x = new FieldSymbol("x", BuiltinType.F32, SPAN);
        symbol.defineFields(List.of(x));

        assertThat(symbol.fields()).containsExactly(x);
        assertThat(symbol.field("x")).isSameAs(x);
        assertThat(symbol.field("y")).isNull();
        assertThatThrownBy(() -> symbol.defineFields(List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Point");
    }

    @Test
    void aSumTypesVariantsAreDefinedOnce() {
        var symbol = new SumTypeSymbol("Outcome", ORIGIN, SPAN);

        assertThatThrownBy(symbol::variants).isInstanceOf(IllegalStateException.class);
        var miss = new VariantSymbol("Miss", 0, VariantForm.UNIT, List.of(), SPAN);
        symbol.defineVariants(List.of(miss));

        assertThat(symbol.variants()).containsExactly(miss);
        assertThat(symbol.variant("Miss")).isSameAs(miss);
        assertThat(symbol.variant("Hit")).isNull();
        assertThatThrownBy(() -> symbol.defineVariants(List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Outcome");
    }

    /// Each declaration is its own type, even with the same name and members (milestone 4 design 9).
    @Test
    void typesOfDifferentDeclarationsDiffer() {
        var first = new StructSymbol("Point", ORIGIN, SPAN);
        var second = new StructSymbol("Point", ORIGIN, SPAN);

        assertThat(new StructType(first)).isEqualTo(new StructType(first)).isNotEqualTo(new StructType(second));
        assertThat(new SumType(new SumTypeSymbol("Outcome", ORIGIN, SPAN)))
                .isNotEqualTo(new SumType(new SumTypeSymbol("Outcome", ORIGIN, SPAN)));
        assertThat(new OptionType(new StructType(first))).isEqualTo(new OptionType(new StructType(first)));
    }

    @Test
    void displayNamesAreAsScriptsWriteThem() {
        var point = new StructType(new StructSymbol("Point", ORIGIN, SPAN));
        var outcome = new SumType(new SumTypeSymbol("Outcome", new TypeOrigin.BuiltInOrigin(), SPAN));

        assertThat(point.displayName()).isEqualTo("Point");
        assertThat(outcome.displayName()).isEqualTo("Outcome");
        assertThat(new OptionType(point).displayName()).isEqualTo("Option<Point>");
        assertThat(new ResultType(new OptionType(BuiltinType.I32), BuiltinType.STRING).displayName())
                .isEqualTo("Result<Option<i32>, string>");
    }
}
