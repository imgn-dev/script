package be.imgn.script.internal.inspect;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.MapType;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// The totals of an inspection text (milestone 9 design 2.2) that a script cannot reach cheaply: the removed map
/// entries it skips, and the cut of a long string.
@Timeout(60)
class InspectionTextTest {

    private static final MapType INTS_BY_INT = new MapType(BuiltinType.I32, BuiltinType.I32);

    private final ValueWalker walker = new ValueWalker();

    @Test
    void aMapShowsItsEntriesPastAsManyRemovedOnesAsTheTextSkips() {
        var map = ValueWalkerTest.mapWithRemovedEntriesBefore(InspectionText.MAX_REMOVED_SKIPPED, 7);

        assertThat(InspectionText.ofConstant(walker, INTS_BY_INT, map))
                .isEqualTo("[" + InspectionText.MAX_REMOVED_SKIPPED + ": 7]");
    }

    @Test
    void aMapLeavesItsEntriesOutPastTheRemovedOnesTheTextSkips() {
        var map = ValueWalkerTest.mapWithRemovedEntriesBefore(InspectionText.MAX_REMOVED_SKIPPED + 1, 7);

        assertThat(InspectionText.ofConstant(walker, INTS_BY_INT, map)).isEqualTo("[… 1 more]");
    }

    /// The removed entries skipped are a total of the text: a map shared by every element of a list costs it once
    /// per element until the total is spent, after which each map leaves its entries out without skipping any.
    @Test
    void theRemovedEntriesSkippedAreATotalOfTheText() {
        var map = ValueWalkerTest.mapWithRemovedEntriesBefore(InspectionText.MAX_REMOVED_SKIPPED / 2, 7);
        var list = ColumnStorage.create(new ColumnShape("M//Map<i32, i32>"), 1_000);
        Arrays.fill(list.referenceColumn(0), map);
        var shown = "[" + InspectionText.MAX_REMOVED_SKIPPED / 2 + ": 7]";

        var text = InspectionText.ofConstant(walker, new ListType(INTS_BY_INT), list);

        assertThat(text).startsWith("[" + shown + ", " + shown + ", [… 1 more], [… 1 more]");
    }

    /// A cut string ends before a surrogate pair or an escape that does not fit whole, never inside one.
    @Test
    void aStringIsCutBetweenCodePointsAndEscapes() {
        var room = "a".repeat(InspectionText.MAX_CHARACTERS - 2);

        assertThat(textOf(room + "\uD83D\uDE00")).isEqualTo("\"" + room + "…");
        assertThat(textOf(room + "\u001B")).isEqualTo("\"" + room + "…");
        assertThat(textOf(room + "\n")).isEqualTo("\"" + room + "…");
        assertThat(textOf(room.substring(1) + "\n")).isEqualTo("\"" + room.substring(1) + "\\n…");
        assertThat(textOf(room.substring(1) + "\n\n")).isEqualTo("\"" + room.substring(1) + "\\n…");
        assertThat(textOf(room + "a")).isEqualTo("\"" + room + "a…");
        assertThat(textOf(room)).isEqualTo("\"" + room + "\"");
    }

    /// A string longer than the text is quoted up to the cut: the text is the same as for its first characters.
    @Test
    void aLongStringIsQuotedUpToTheCut() {
        var start = "\"\\".repeat(InspectionText.MAX_CHARACTERS / 4);

        assertThat(textOf(start + "x".repeat(1 << 20)))
                .isEqualTo(textOf(start + "x"))
                .endsWith("\\\"…");
    }

    private String textOf(String value) {
        return InspectionText.ofConstant(walker, BuiltinType.STRING, value);
    }
}
