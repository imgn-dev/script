package be.imgn.script.internal.layout;

import be.imgn.script.internal.runtime.support.ColumnShape;

/// The runtime class of the storages a reference column holds when its values are collections (milestone 5 design
/// 4.2): copying a storage retains them, and releasing it walks them.
public enum CollectionStorage {
    /// Arrays and lists: `ColumnStorage`.
    COLUMN_STORAGE(ColumnShape.COLUMN_STORAGE_CODE);

    private final char code;

    CollectionStorage(char code) {
        this.code = code;
    }

    /// Returns the code of a column holding such storages in a shape descriptor.
    public char code() {
        return code;
    }
}
