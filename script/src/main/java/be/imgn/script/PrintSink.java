package be.imgn.script;

/// The destination of the script language's `print` function, supplied by the host when it creates a VM.
///
/// Each call of `print` in a script calls [#printLine(String)] once with the text form of the printed value. The text
/// may contain line breaks, for example when a script prints a string with `\n` escapes.
///
/// @since 0.1.0
@FunctionalInterface
public interface PrintSink {

    /// Receives the text printed by one call of `print`.
    ///
    /// @param line the text form of the printed value, never `null`
    /// @since 0.1.0
    void printLine(String line);
}
