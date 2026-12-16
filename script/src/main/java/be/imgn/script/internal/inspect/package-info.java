/// Reading a VM's values without running script code (milestone 9 design 2.3, 3.3): one walker that visits a value
/// of a semantic type from its scalars, by field and variant name, and its two visitors, the inspection text and
/// the capture that change notifications compare.
@NullMarked
package be.imgn.script.internal.inspect;

import org.jspecify.annotations.NullMarked;
