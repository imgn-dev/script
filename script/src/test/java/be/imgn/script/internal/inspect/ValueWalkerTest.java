package be.imgn.script.internal.inspect;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// How a [ValueWalker] reaches a map's live entries past its removed ones (milestone 9 design 2.2): each removed
/// entry it skips is asked of the visitor, and only once the visitor asked for the next entry, so that a map whose
/// entries were mostly removed costs a visitor no more than it allows.
@Timeout(60)
class ValueWalkerTest {

    private static final MapType INTS_BY_INT = new MapType(BuiltinType.I32, BuiltinType.I32);

    /// A visitor that visits no entry skips no removed one, however many lie before the first live entry.
    @Test
    void aMapIsNotScannedForAnEntryTheVisitorDoesNotVisit() {
        var map = mapWithRemovedEntriesBefore(1_000, 7);
        var visitor = new CountingVisitor(0, Integer.MAX_VALUE);

        new ValueWalker().walkCollection(INTS_BY_INT, map, visitor);

        assertThat(visitor.removedSkipped).isZero();
        assertThat(visitor.events).containsExactly("enter 1", "exit 1 0");
    }

    @Test
    void eachRemovedEntrySkippedIsAskedOnce() {
        var map = mapWithRemovedEntriesBefore(1_000, 7);
        var visitor = new CountingVisitor(Integer.MAX_VALUE, Integer.MAX_VALUE);

        new ValueWalker().walkCollection(INTS_BY_INT, map, visitor);

        assertThat(visitor.removedSkipped).isEqualTo(1_000);
        assertThat(visitor.events).containsExactly("enter 1", "entry 0", "int 1000", "int 7", "exit 1 1");
    }

    /// Once the visitor skips no more removed entries, the walker leaves the map's other entries out.
    @Test
    void aVisitorThatSkipsNoMoreRemovedEntriesEndsTheMap() {
        var map = mapWithRemovedEntriesBefore(1_000, 7);
        var visitor = new CountingVisitor(Integer.MAX_VALUE, 10);

        new ValueWalker().walkCollection(INTS_BY_INT, map, visitor);

        assertThat(visitor.removedSkipped).isEqualTo(10);
        assertThat(visitor.events).containsExactly("enter 1", "exit 1 0");
    }

    /// Returns a `Map<i32, i32>` holding one entry, of key `removed` and value `value`, after `removed` removed
    /// ones.
    static MapStorage mapWithRemovedEntriesBefore(int removed, int value) {
        var map = MapStorage.create(new ColumnShape("I:I//i32: i32"), 0);
        for (var key = 0; key <= removed; key++) {
            map.reserveEntry(key);
            map.intColumn(0)[map.entryCount()] = key;
            map.intColumn(1)[map.entryCount()] = key == removed ? value : key;
            map.appendEntry();
        }
        for (var entry = 0; entry < removed; entry++) {
            map.removeEntry(entry);
        }
        return map;
    }

    /// A visitor that visits `entries` entries and skips `removed` removed ones, and records what it is told.
    private static final class CountingVisitor implements ValueVisitor {

        private final int entries;
        private final int removed;
        private final List<String> events = new ArrayList<>();
        private int removedSkipped;

        CountingVisitor(int entries, int removed) {
            this.entries = entries;
            this.removed = removed;
        }

        @Override
        public int maxDepth() {
            return Integer.MAX_VALUE;
        }

        @Override
        public boolean visitsEntry(int index) {
            return index < entries;
        }

        @Override
        public boolean skipsRemovedEntry() {
            if (removedSkipped == removed) {
                return false;
            }
            removedSkipped++;
            return true;
        }

        @Override
        public boolean defersCollection(CollectionType type, Storage storage) {
            return false;
        }

        @Override
        public void visitInt(int value) {
            events.add("int " + value);
        }

        @Override
        public void visitLong(long value) {
            events.add("long " + value);
        }

        @Override
        public void visitFloat(float value) {
            events.add("float " + value);
        }

        @Override
        public void visitBool(boolean value) {
            events.add("bool " + value);
        }

        @Override
        public void visitUnit() {
            events.add("unit");
        }

        @Override
        public void visitReference(Type type, @Nullable Object value) {
            events.add("reference " + value);
        }

        @Override
        public void visitElided() {
            events.add("elided");
        }

        @Override
        public void enterStruct(StructType type) {
            events.add("struct");
        }

        @Override
        public void enterField(int index, String name) {
            events.add("field " + name);
        }

        @Override
        public void exitStruct(StructType type) {
            events.add("exit struct");
        }

        @Override
        public void enterVariant(Type type, int tag) {
            events.add("variant " + tag);
        }

        @Override
        public void exitVariant(Type type, int tag) {
            events.add("exit variant");
        }

        @Override
        public void enterCollection(CollectionType type, int length) {
            events.add("enter " + length);
        }

        @Override
        public void enterEntry(int index) {
            events.add("entry " + index);
        }

        @Override
        public void enterMapValue() {
            // The value follows its key.
        }

        @Override
        public void exitCollection(CollectionType type, int length, int visited) {
            events.add("exit " + length + " " + visited);
        }
    }
}
