package be.imgn.script.internal.save;

import org.jspecify.annotations.Nullable;

/// Reports a sequence to two listeners, in order: a map's keys to the sink and to the collector of [SavedKeys].
final class SequenceTee implements SequenceListener {

    private final SequenceListener first;
    private final SequenceListener second;

    SequenceTee(SequenceListener first, SequenceListener second) {
        this.first = first;
        this.second = second;
    }

    @Override
    public void beginSequence(int type, int count) {
        first.beginSequence(type, count);
        second.beginSequence(type, count);
    }

    @Override
    public void tagColumn(byte[] tags) {
        first.tagColumn(tags);
        second.tagColumn(tags);
    }

    @Override
    public void beginVariant(int variant, int selectedCount) {
        first.beginVariant(variant, selectedCount);
        second.beginVariant(variant, selectedCount);
    }

    @Override
    public void intColumn(int[] values) {
        first.intColumn(values);
        second.intColumn(values);
    }

    @Override
    public void longColumn(long[] values) {
        first.longColumn(values);
        second.longColumn(values);
    }

    @Override
    public void floatColumn(float[] values) {
        first.floatColumn(values);
        second.floatColumn(values);
    }

    @Override
    public void boolColumn(boolean[] values) {
        first.boolColumn(values);
        second.boolColumn(values);
    }

    @Override
    public void stringColumn(@Nullable String[] values) {
        first.stringColumn(values);
        second.stringColumn(values);
    }

    @Override
    public void referenceColumn(int[] references) {
        first.referenceColumn(references);
        second.referenceColumn(references);
    }

    @Override
    public void endSequence() {
        first.endSequence();
        second.endSequence();
    }
}
