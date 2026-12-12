package be.imgn.script.internal.save;

/// A `null` the writer met where its type allows none: a runtime bug in a save, or, in the check of a restore's or
/// a reload's state ([SaveWriter#firstNull(VmStateView)]), a variable read before its initialiser ran.
final class UnexpectedNullException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final String path;

    /// Creates the exception of a `null` at `path`.
    UnexpectedNullException(String path) {
        super("cannot save: a null value at '" + path + "' whose type is not nullable");
        this.path = path;
    }

    /// Returns where the `null` is, as a save's messages name a value.
    String path() {
        return path;
    }
}
