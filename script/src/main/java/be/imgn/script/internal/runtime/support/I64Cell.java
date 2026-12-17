package be.imgn.script.internal.runtime.support;

/// The storage of a module variable of type `i64` (design 2.3), as [I32Cell] is for an `i32`.
public final class I64Cell {

    private long value;

    public long get() {
        return value;
    }

    public void set(long value) {
        this.value = value;
    }
}
