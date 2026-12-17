package be.imgn.script.internal.runtime.support;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The journal of a [Scheduler] while a transaction is open (milestone 10 design 7.4), which puts the scheduler
/// back as it was when the journal opened if the transaction rolls back.
///
/// The scheduler makes it at its first change while a transaction is open, so that a transaction that changes no
/// coroutine makes none; the scheduler itself keeps the clock, the tick and the next start sequence number the
/// transaction opened with. The journal records, before the first change of the list or the per-module counts, a
/// copy of both, so that an in-place compaction by a tick is undone; and before the first change of each coroutine
/// that existed when the transaction opened, a record of it ([CoroutineFrame#recorded()]), which holds the counted
/// references the coroutine holds once more. Each coroutine created meanwhile carries the journal's mark, so that
/// it is never recorded, and is listed to be discarded by a rollback.
///
/// **Rollback**, in the order a transaction uses for cells (release what is held now, then write back): discards
/// the coroutines created meanwhile, without cascades, releasing what they hold; then writes each record back, its
/// coroutine first releasing what it holds now; the scheduler then puts back its list, counts, clock and tick.
/// **Commit** releases what the records hold. When the counts are dirty, both drop instead of releasing, since the
/// recount that follows sets every count from the roots.
///
/// Used on the VM's thread only.
final class SchedulerJournal {

    private final long mark;

    /// The scheduler's list and its length before its first change, `null` until then.
    private CoroutineFrame @Nullable [] frames;

    private int size;

    /// The live coroutines each module started, by module index, before their first change, `null` until then.
    private int @Nullable [] counts;

    /// The coroutines recorded, and the record of each, in the same order.
    private final List<CoroutineFrame> recordedFrames = new ArrayList<>();

    private final List<CoroutineFrame> records = new ArrayList<>();

    /// The coroutines created while the journal is open.
    private final List<CoroutineFrame> created = new ArrayList<>();

    /// Opens a journal of mark `mark`, which no other journal of its scheduler had.
    SchedulerJournal(long mark) {
        this.mark = mark;
    }

    /// Records `frame` before its first change while the journal is open, unless it was recorded or created since.
    void record(CoroutineFrame frame) {
        if (frame.journalMark() != mark) {
            frame.setJournalMark(mark);
            recordedFrames.add(frame);
            records.add(frame.recorded());
        }
    }

    /// Notes `frame`, which the scheduler has just created: a rollback discards it.
    void created(CoroutineFrame frame) {
        frame.setJournalMark(mark);
        created.add(frame);
    }

    /// Records the scheduler's list, `liveFrames`, of which the first `liveSize` are used, and its `liveCounts`,
    /// before the first change of either.
    void recordList(CoroutineFrame[] liveFrames, int liveSize, SubscriptionCounts liveCounts) {
        if (frames == null) {
            frames = Arrays.copyOf(liveFrames, liveFrames.length);
            size = liveSize;
            counts = liveCounts.copy();
        }
    }

    /// Returns the list it recorded, `null` if the list did not change.
    CoroutineFrame @Nullable [] frames() {
        return frames;
    }

    int size() {
        return size;
    }

    int @Nullable [] counts() {
        return counts;
    }

    /// Puts every coroutine back as it was when the journal opened: discards those created since, then writes back
    /// each record; releases what they hold now if `release`, or only drops it.
    void rollBackFrames(boolean release) {
        for (var frame : created) {
            frame.discard(release);
        }
        for (var index = 0; index < records.size(); index++) {
            recordedFrames.get(index).restore(records.get(index), release);
        }
    }

    /// Releases what the records hold if `release`, or only drops it: what a commit does.
    void commit(boolean release) {
        for (var record : records) {
            record.releaseRecord(release);
        }
    }
}
