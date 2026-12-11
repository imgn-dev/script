package be.imgn.script.internal.layout;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import java.lang.constant.ClassDesc;
import org.jspecify.annotations.Nullable;

/// The runtime class of the counted objects a reference column holds when its values are counted scalars
/// (milestone 5 design 4.2, milestone 6 design 2.4): copying a storage retains them, and releasing it walks
/// them.
public enum CountedClass {
    /// Arrays and lists: `ColumnStorage`.
    COLUMN_STORAGE(ColumnShape.COLUMN_STORAGE_CODE, ColumnStorage.class),
    /// Maps: `MapStorage`.
    MAP_STORAGE(ColumnShape.MAP_STORAGE_CODE, MapStorage.class),
    /// Functions: `FunctionValue`.
    FUNCTION_VALUE(ColumnShape.FUNCTION_VALUE_CODE, FunctionValue.class);

    private final char code;

    /// The descriptor of the class, kept as text since the enum must be immutable.
    private final String descriptor;

    CountedClass(char code, Class<?> countedClass) {
        this.code = code;
        this.descriptor = countedClass.descriptorString();
    }

    /// Returns the counted class whose JVM class is `jvmClass`, the class of a reference scalar, or `null` if
    /// the scalar is not counted.
    public static @Nullable CountedClass holding(ClassDesc jvmClass) {
        for (var counted : values()) {
            if (counted.descriptor.equals(jvmClass.descriptorString())) {
                return counted;
            }
        }
        return null;
    }

    /// Returns the code of a column holding such objects in a shape descriptor.
    public char code() {
        return code;
    }
}
