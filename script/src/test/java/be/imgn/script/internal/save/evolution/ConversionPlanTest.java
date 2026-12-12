package be.imgn.script.internal.save.evolution;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Conversion plans (milestone 7 design 9.3, X2, R2-M2): one plan per pair of a saved and a current type, built
/// once and run on every value of the pair, so a type whose values may take exponentially many shapes converts in
/// time and memory linear in the number of values.
class ConversionPlanTest {

    /// The number of nested sum types: each has two variants that both hold the next, so a plan per leaf would
    /// need 2^31 of them.
    private static final int DEPTH = 31;
    private static final int ELEMENTS = 1_000_000;

    private final Engine engine = Evolution.engine();

    /// Returns the sum types `S0` to `S30`, each variant of `S30` having the fields `fields`.
    private static String nestedSums(String fields) {
        var text = new StringBuilder();
        for (var depth = 0; depth < DEPTH - 1; depth++) {
            text.append("enum S")
                    .append(depth)
                    .append(" { A(S")
                    .append(depth + 1)
                    .append("), B(S")
                    .append(depth + 1)
                    .append(") }\n");
        }
        return text.append("enum S")
                .append(DEPTH - 1)
                .append(" { A { ")
                .append(fields)
                .append(" }, B { ")
                .append(fields)
                .append(" } }\n")
                .toString();
    }

    /// Returns a value of `S0` whose variants at each depth are `A` where `pattern` has a 0 bit, else `B`.
    private static String valueOf(int pattern, String leaf) {
        var text = new StringBuilder();
        for (var depth = 0; depth < DEPTH; depth++) {
            text.append('S').append(depth);
            var variant = ((pattern >>> depth) & 1) == 0 ? ".A" : ".B";
            text.append(depth < DEPTH - 1 ? variant + "(" : variant + " { " + leaf + " }");
        }
        text.append(")".repeat(DEPTH - 1));
        return text.toString();
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void nestedSumsConvertWithOnePlanPerTypePair() {
        var saved = "m:\n" + nestedSums("v: i32") + """
                var xs: List<S0> = [];
                for i in 0..%d {
                    if i %% 2 == 0 { xs.add(%s); } else { xs.add(%s); }
                }
                """.formatted(ELEMENTS, valueOf(0, "v: i"), valueOf(-1, "v: i"));
        var current = "m:\n" + nestedSums("w: i32, v: i32") + "var xs: List<S0> = [];\n";

        var state = Evolution.decode(engine, Evolution.save(engine, saved), _ -> Resolution.fail(), current);

        var xs = (ColumnStorage)
                state.modules().getFirst().variables().getFirst().scalars()[0];
        assertThat(xs.length()).isEqualTo(ELEMENTS);
        assertThat(xs.tagColumn(0)[0]).isEqualTo((byte) 0);
        assertThat(xs.tagColumn(0)[1]).isEqualTo((byte) 1);
        // The tags of S1 to S30 sit in int pool slots, then the fields w and v.
        assertThat(xs.intColumn(DEPTH - 2)[ELEMENTS - 1]).isEqualTo(1);
        assertThat(xs.intColumn(DEPTH - 1)[ELEMENTS - 1]).isZero();
        assertThat(xs.intColumn(DEPTH)[ELEMENTS - 1]).isEqualTo(ELEMENTS - 1);
        assertThat(xs.intColumn(DEPTH)[ELEMENTS - 2]).isEqualTo(ELEMENTS - 2);
        assertThat(state.report()).isEmpty();
    }

    @Test
    void theFieldsOfEveryElementAreReorderedDroppedAndAdded() {
        var saved = """
                m:
                struct P { a: i32, b: string, c: f32 }
                var ps = [P { a: 1, b: "x", c: 1.5 }, P { a: 2, b: "y", c: 2.5 }];
                """;
        var current = """
                m:
                struct P { c: f32, d: i32 = 9, a: i32, z: i32, s: string }
                var ps: List<P> = [];
                """;
        var recorder = new ArrayList<Mismatch>();

        var state = Evolution.decode(
                engine,
                Evolution.save(engine, saved),
                mismatch -> {
                    recorder.add(mismatch);
                    return Resolution.drop();
                },
                current);

        assertThat(recorder).containsExactly(new Mismatch.FieldMissing("m.P", "b"));
        var ps = (ColumnStorage)
                state.modules().getFirst().variables().getFirst().scalars()[0];
        assertThat(ps.length()).isEqualTo(2);
        assertThat(ps.floatColumn(0)).startsWith(1.5f, 2.5f);
        assertThat(ps.intColumn(0)).startsWith(9, 9);
        assertThat(ps.intColumn(1)).startsWith(1, 2);
        assertThat(ps.intColumn(2)).startsWith(0, 0);
        assertThat(ps.referenceColumn(0)).startsWith("", "");
    }
}
