/// The layout of every script type as an ordered list of JVM scalars (milestone 4 design 7.1): how a value of a struct,
/// sum, `Option` or `Result` type is held in locals, passed as parameters, returned through the return registers and
/// stored in cells.
@NullMarked
package be.imgn.script.internal.layout;

import org.jspecify.annotations.NullMarked;
