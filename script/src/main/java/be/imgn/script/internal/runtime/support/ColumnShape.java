package be.imgn.script.internal.runtime.support;

/// The description of a storage's columns (milestone 5 design 4.2): how many columns of each kind it has, which
/// reference columns hold collections, and the element type's logical layout and display name, for saving (M7) and
/// inspecting (M9) a VM. Immutable.
///
/// It is built from a **shape descriptor** (design 8.4), the string the compiler writes into a linkage request: the
/// column codes in layout order, a `/`, the logical layout, a `/`, and the element type's display name. Each column
/// code names one column: [#TAG_CODE], [#BOOL_CODE], [#INT_CODE], [#FLOAT_CODE], [#REFERENCE_CODE], or
/// [#COLUMN_STORAGE_CODE] for a reference column whose values are array or list storages. Only the codes are read
/// here; the rest is kept as written. The column of kind *k* and number *n* is the *n*-th column of that kind in
/// layout order.
///
/// Each installation of a unit builds its own shapes; generated code never reads one, it only passes it to
/// [ColumnStorage#create(ColumnShape, int)].
public final class ColumnShape {

    /// The code of a sum type's tag column, a `byte[]`.
    public static final char TAG_CODE = 'T';

    /// The code of a `bool` field's column, a `boolean[]`.
    public static final char BOOL_CODE = 'Z';

    /// The code of any other `int` scalar's column, an `int[]`.
    public static final char INT_CODE = 'I';

    /// The code of a `float` scalar's column, a `float[]`.
    public static final char FLOAT_CODE = 'F';

    /// The code of a reference column, an `Object[]`, whose values are not collections.
    public static final char REFERENCE_CODE = 'R';

    /// The code of a reference column, an `Object[]`, whose values are [ColumnStorage]s.
    public static final char COLUMN_STORAGE_CODE = 'C';

    /// The character that ends the column codes, and then the logical layout.
    public static final char SECTION_SEPARATOR = '/';

    private final String descriptor;
    private final int tagColumns;
    private final int boolColumns;
    private final int intColumns;
    private final int floatColumns;
    private final int referenceColumns;

    /// The numbers, among the reference columns, of those whose values are [ColumnStorage]s, in increasing order.
    private final int[] collectionColumns;

    /// Builds the shape the descriptor `descriptor` describes.
    ///
    /// @throws IllegalArgumentException if it has no separator after its codes, or an unknown code
    public ColumnShape(String descriptor) {
        var end = descriptor.indexOf(SECTION_SEPARATOR);
        if (end < 0) {
            throw new IllegalArgumentException("a shape descriptor without a separator: ".concat(descriptor));
        }
        this.descriptor = descriptor;
        this.tagColumns = countCodes(descriptor, end, TAG_CODE);
        this.boolColumns = countCodes(descriptor, end, BOOL_CODE);
        this.intColumns = countCodes(descriptor, end, INT_CODE);
        this.floatColumns = countCodes(descriptor, end, FLOAT_CODE);
        var collections = countCodes(descriptor, end, COLUMN_STORAGE_CODE);
        this.referenceColumns = countCodes(descriptor, end, REFERENCE_CODE) + collections;
        var known = tagColumns + boolColumns + intColumns + floatColumns + referenceColumns;
        if (known != end) {
            throw new IllegalArgumentException("a shape descriptor with an unknown column code: ".concat(descriptor));
        }
        this.collectionColumns = collectionColumnNumbers(descriptor, end, collections);
    }

    private static int countCodes(String descriptor, int end, char code) {
        var count = 0;
        for (var index = 0; index < end; index++) {
            if (descriptor.charAt(index) == code) {
                count++;
            }
        }
        return count;
    }

    private static int[] collectionColumnNumbers(String descriptor, int end, int collections) {
        var numbers = new int[collections];
        var referenceNumber = 0;
        var found = 0;
        for (var index = 0; index < end; index++) {
            var code = descriptor.charAt(index);
            if (code == COLUMN_STORAGE_CODE) {
                numbers[found] = referenceNumber;
                found++;
            }
            if (code == COLUMN_STORAGE_CODE || code == REFERENCE_CODE) {
                referenceNumber++;
            }
        }
        return numbers;
    }

    /// Returns the descriptor this shape was built from.
    public String descriptor() {
        return descriptor;
    }

    /// Returns the element type's display name: the descriptor's last section.
    public String displayName() {
        return descriptor.substring(descriptor.lastIndexOf(SECTION_SEPARATOR) + 1);
    }

    public int tagColumns() {
        return tagColumns;
    }

    public int boolColumns() {
        return boolColumns;
    }

    public int intColumns() {
        return intColumns;
    }

    public int floatColumns() {
        return floatColumns;
    }

    /// Returns the number of reference columns, those holding collections included.
    public int referenceColumns() {
        return referenceColumns;
    }

    /// Returns the number of reference columns whose values are [ColumnStorage]s.
    public int collectionColumnCount() {
        return collectionColumns.length;
    }

    /// Returns the number, among the reference columns, of the `index`-th column whose values are [ColumnStorage]s.
    public int collectionColumn(int index) {
        return collectionColumns[index];
    }
}
