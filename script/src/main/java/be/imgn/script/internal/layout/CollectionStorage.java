package be.imgn.script.internal.layout;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import java.lang.constant.ClassDesc;
import org.jspecify.annotations.Nullable;

/// The runtime class of the storages a reference column holds when its values are collections (milestone 5 design
/// 4.2): copying a storage retains them, and releasing it walks them.
public enum CollectionStorage {
    /// Arrays and lists: `ColumnStorage`.
    COLUMN_STORAGE(ColumnShape.COLUMN_STORAGE_CODE, ColumnStorage.class),
    /// Maps: `MapStorage`.
    MAP_STORAGE(ColumnShape.MAP_STORAGE_CODE, MapStorage.class);

    private final char code;

    /// The descriptor of the storage class, kept as text since the enum must be immutable.
    private final String descriptor;

    CollectionStorage(char code, Class<?> storageClass) {
        this.code = code;
        this.descriptor = storageClass.descriptorString();
    }

    /// Returns the storage class whose JVM class is `jvmClass`, the class of a reference scalar, or `null` if the
    /// scalar does not hold collections.
    public static @Nullable CollectionStorage holding(ClassDesc jvmClass) {
        for (var storage : values()) {
            if (storage.descriptor.equals(jvmClass.descriptorString())) {
                return storage;
            }
        }
        return null;
    }

    /// Returns the code of a column holding such storages in a shape descriptor.
    public char code() {
        return code;
    }
}
