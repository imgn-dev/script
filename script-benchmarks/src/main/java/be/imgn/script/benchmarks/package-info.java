/// JMH benchmarks of compiled scripts against the same code in Java.
///
/// Not annotated `@NullMarked`: with the JMH processor on the processor path, javac warns that no processor claims
/// that annotation, and NullAway checks every package under `be.imgn` anyway.
package be.imgn.script.benchmarks;
