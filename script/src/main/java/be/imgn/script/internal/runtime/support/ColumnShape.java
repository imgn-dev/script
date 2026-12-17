package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The description of a storage's columns (milestone 5 design 4.2): how many columns of each kind it has, which
/// reference columns are counted (hold collections or function values), and the element type's logical layout
/// and display name. Neither a save (milestone 7 design 5.1) nor an inspection (milestone 9 design 2.3) takes a type
/// from them. Its description is immutable; it also keeps the scratch arrays of the sorts of its storages (milestone 6
/// design 4.2, plan refinement 11), its only mutable state.
///
/// It is built from a **shape descriptor** (design 8.4), the string the compiler writes into a linkage request:
/// the column codes in layout order, a `/`, the logical layout, a `/`, and the element type's display name.
/// Each column code names one column: [#TAG_CODE], [#BOOL_CODE], [#INT_CODE], [#FLOAT_CODE], [#LONG_CODE],
/// [#REFERENCE_CODE],
/// or [#COLUMN_STORAGE_CODE], [#MAP_STORAGE_CODE] and [#FUNCTION_VALUE_CODE] for a **counted** reference column
/// whose values are array or list storages, map storages, or function values (milestone 6 design 2.4). The
/// codes of a map's shape are its key's codes, a [#KEY_SEPARATOR], then its value's: the entries of a map hold
/// the key's columns, then the value's (design 4.4). Only the codes are read here; the rest is kept as written.
/// The column of kind *k* and number *n* is the *n*-th column of that kind in layout order.
///
/// Each installation of a unit builds its own shapes; generated code never reads one, it only passes it to
/// [ColumnStorage#create(ColumnShape, int)] or [MapStorage#create(ColumnShape, int)].
///
/// **Sort scratch.** A sort of a storage orders a permutation of its indices with a merge sort, which needs two
/// `int` arrays as long as the storage: they are kept here, grown to the largest length sorted, so that a sort at
/// steady capacity allocates nothing. A shape belongs to one installation of one VM, which runs on one thread, and
/// a sort runs no script code between its first use of the arrays and its last, so no two sorts ever share them.
/// The cost is two arrays per shape and installation, rather than per VM.
///
/// **VM size.** In a metered VM the shape carries the VM's meter (milestone 8 design AL6), through which its
/// storages account their size, and the size model's bytes of a storage's header and of one row (design VS1). A
/// metered VM's shape also holds the empty columns its storages take after a `clear()`, and keeps its sort arrays
/// only up to 4,096 entries (design AL1).
public final class ColumnShape {

    /// The code of a sum type's tag column, a `byte[]`.
    public static final char TAG_CODE = 'T';

    /// The code of a `bool` field's column, a `boolean[]`.
    public static final char BOOL_CODE = 'Z';

    /// The code of any other `int` scalar's column, an `int[]`.
    public static final char INT_CODE = 'I';

    /// The code of a `float` scalar's column, a `float[]`.
    public static final char FLOAT_CODE = 'F';

    /// The code of a `long` scalar's column, a `long[]`.
    public static final char LONG_CODE = 'J';

    /// The code of a reference column, an `Object[]`, whose values are not counted objects.
    public static final char REFERENCE_CODE = 'R';

    /// The code of a reference column, an `Object[]`, whose values are [ColumnStorage]s.
    public static final char COLUMN_STORAGE_CODE = 'C';

    /// The code of a reference column, an `Object[]`, whose values are [MapStorage]s.
    public static final char MAP_STORAGE_CODE = 'M';

    /// The code of a reference column, an `Object[]`, whose values are [FunctionValue]s.
    public static final char FUNCTION_VALUE_CODE = 'V';

    /// The character between a map's key codes and its value codes.
    public static final char KEY_SEPARATOR = ':';

    /// The character that ends the column codes, and then the logical layout.
    public static final char SECTION_SEPARATOR = '/';

    /// The longest sort whose arrays a metered VM's shape keeps between sorts (milestone 8 design AL1).
    private static final int KEPT_SORT_LENGTH = 4096;

    private final String descriptor;

    /// The column codes, without the key separator.
    private final String codes;

    /// The number of codes before the key separator, or -1 for the shape of an array or a list.
    private final int keyCodeCount;

    private final int tagColumns;
    private final int boolColumns;
    private final int intColumns;
    private final int floatColumns;
    private final int longColumns;
    private final int referenceColumns;

    /// The numbers, among the reference columns, of the counted ones, in increasing order.
    private final int[] countedColumns;

    /// The meter of the VM whose installation built the shape, `null` in an unmetered VM (milestone 8 design AL6):
    /// how its storages reach the VM's size.
    private final @Nullable Meter meter;

    /// The bytes of a storage of this shape besides its elements, `H` (design VS1).
    private final int headerBytes;

    /// The bytes of one element or map entry of this shape, its row (design VS1).
    private final int rowBytes;

    /// The columns of capacity 0 a metered VM's storages of this shape take after a `clear()` that does not keep
    /// theirs (milestone 8 design AL1), shared, since no entry is ever written in them; `null` in an unmetered VM.
    private final @Nullable Columns emptyColumns;

    /// The permutation a sort orders, grown to the largest length sorted; `null` before the first sort.
    private int @Nullable [] sortOrder;

    /// The merge sort's second array, as long as [#sortOrder].
    private int @Nullable [] sortScratch;

    /// Builds the shape the descriptor `descriptor` describes, in an unmetered VM.
    ///
    /// @throws IllegalArgumentException if it has no separator after its codes, an unknown code, or more than one
    ///     key separator
    public ColumnShape(String descriptor) {
        this(descriptor, null);
    }

    /// Builds the shape the descriptor `descriptor` describes, in the VM metered by `meter`, `null` if it is
    /// unmetered.
    ///
    /// @throws IllegalArgumentException if it has no separator after its codes, an unknown code, or more than one
    ///     key separator
    public ColumnShape(String descriptor, @Nullable Meter meter) {
        var end = descriptor.indexOf(SECTION_SEPARATOR);
        if (end < 0) {
            throw new IllegalArgumentException("a shape descriptor without a separator: ".concat(descriptor));
        }
        var written = descriptor.substring(0, end);
        var keyEnd = written.indexOf(KEY_SEPARATOR);
        if (keyEnd != written.lastIndexOf(KEY_SEPARATOR)) {
            throw new IllegalArgumentException("a shape descriptor with two key separators: ".concat(descriptor));
        }
        this.descriptor = descriptor;
        this.keyCodeCount = keyEnd;
        this.codes = keyEnd < 0 ? written : written.substring(0, keyEnd).concat(written.substring(keyEnd + 1));
        this.tagColumns = countCodes(codes, TAG_CODE);
        this.boolColumns = countCodes(codes, BOOL_CODE);
        this.intColumns = countCodes(codes, INT_CODE);
        this.floatColumns = countCodes(codes, FLOAT_CODE);
        this.longColumns = countCodes(codes, LONG_CODE);
        var counted = countCodes(codes, COLUMN_STORAGE_CODE)
                + countCodes(codes, MAP_STORAGE_CODE)
                + countCodes(codes, FUNCTION_VALUE_CODE);
        this.referenceColumns = countCodes(codes, REFERENCE_CODE) + counted;
        var known = tagColumns + boolColumns + intColumns + floatColumns + longColumns + referenceColumns;
        if (known != codes.length()) {
            throw new IllegalArgumentException("a shape descriptor with an unknown column code: ".concat(descriptor));
        }
        this.countedColumns = countedColumnNumbers(codes, counted);
        this.meter = meter;
        this.headerBytes = Meter.STORAGE_BYTES + Meter.COLUMN_BYTES * codes.length();
        var row = (tagColumns * Meter.TAG_BYTES)
                + (boolColumns * Meter.BOOL_BYTES)
                + (intColumns * Meter.INT_BYTES)
                + (floatColumns * Meter.FLOAT_BYTES)
                + (longColumns * Meter.LONG_BYTES)
                + (referenceColumns * Meter.REFERENCE_BYTES);
        this.rowBytes = keyEnd < 0 ? row : row + Meter.MAP_ENTRY_BYTES;
        this.emptyColumns = meter == null ? null : Columns.allocate(this, 0);
    }

    private static int countCodes(String codes, char code) {
        var count = 0;
        for (var index = 0; index < codes.length(); index++) {
            if (codes.charAt(index) == code) {
                count++;
            }
        }
        return count;
    }

    private static int[] countedColumnNumbers(String codes, int counted) {
        var numbers = new int[counted];
        var referenceNumber = 0;
        var found = 0;
        for (var index = 0; index < codes.length(); index++) {
            var code = codes.charAt(index);
            if (isCountedCode(code)) {
                numbers[found] = referenceNumber;
                found++;
            }
            if (isCountedCode(code) || code == REFERENCE_CODE) {
                referenceNumber++;
            }
        }
        return numbers;
    }

    /// Returns whether `code` is the code of a counted reference column.
    public static boolean isCountedCode(char code) {
        return code == COLUMN_STORAGE_CODE || code == MAP_STORAGE_CODE || code == FUNCTION_VALUE_CODE;
    }

    /// Returns the descriptor this shape was built from.
    public String descriptor() {
        return descriptor;
    }

    /// Returns the element type's display name: the descriptor's last section.
    public String displayName() {
        return descriptor.substring(descriptor.lastIndexOf(SECTION_SEPARATOR) + 1);
    }

    /// Returns whether this is the shape of a map's entries.
    public boolean isMap() {
        return keyCodeCount >= 0;
    }

    /// Returns the codes of the columns of a map's key, in layout order: the first ones of the entries' columns.
    /// Empty for the shape of an array or a list.
    public String keyCodes() {
        return keyCodeCount < 0 ? "" : codes.substring(0, keyCodeCount);
    }

    /// Returns the number of columns, of every kind.
    public int columnCount() {
        return codes.length();
    }

    /// Returns the code of column `position`, in layout order (for a map's shape, the key's columns first).
    public char columnCode(int position) {
        return codes.charAt(position);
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

    public int longColumns() {
        return longColumns;
    }

    /// Returns the number of reference columns, the counted ones included.
    public int referenceColumns() {
        return referenceColumns;
    }

    /// Returns the number of counted reference columns: those whose values are collections or function values.
    public int countedColumnCount() {
        return countedColumns.length;
    }

    /// Returns the number, among the reference columns, of the `index`-th counted column.
    public int countedColumn(int index) {
        return countedColumns[index];
    }

    /// Returns the meter of the shape's VM, `null` in an unmetered VM.
    public @Nullable Meter meter() {
        return meter;
    }

    /// Returns the bytes of a storage of this shape besides its elements (design VS1).
    public int headerBytes() {
        return headerBytes;
    }

    /// Returns the bytes of one element or map entry of this shape (design VS1).
    public int rowBytes() {
        return rowBytes;
    }

    /// Returns the shared empty columns of a metered VM's storages of this shape (milestone 8 design AL1).
    Columns emptyColumns() {
        var columns = emptyColumns;
        if (columns == null) {
            throw new IllegalStateException("the shape of an unmetered VM has no shared empty columns");
        }
        return columns;
    }

    /// Returns the permutation array of a sort of `length` elements, at least that long, allocating it and the
    /// merge sort's second array first when they are shorter, so that the sort then allocates nothing.
    int[] sortOrder(int length) {
        var order = sortOrder;
        var scratch = sortScratch;
        if (order == null || scratch == null || order.length < length) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            var grownOrder = new int[length];
            var grownScratch = new int[length];
            sortOrder = grownOrder;
            sortScratch = grownScratch;
            return grownOrder;
        }
        return order;
    }

    /// Drops the sort's arrays if they are longer than [#KEPT_SORT_LENGTH], after a metered VM's sort (milestone 8
    /// design AL1): so that one large sort does not keep its scratch alive for the installation's lifetime.
    void dropLongSortArrays() {
        var order = sortOrder;
        if (order != null && order.length > KEPT_SORT_LENGTH) {
            sortOrder = null;
            sortScratch = null;
        }
    }

    /// Returns the merge sort's second array, which [#sortOrder(int)] made at least as long as the permutation.
    int[] sortScratch() {
        var scratch = sortScratch;
        if (scratch == null) {
            throw new IllegalStateException("no sort has asked for its arrays");
        }
        return scratch;
    }
}
