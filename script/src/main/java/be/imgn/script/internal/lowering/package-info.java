/// Lowering: rewrites the bound tree into the smaller set of constructs the code generator emits, such as every loop
/// over a condition or a range into one loop form, a loop over a collection into a counted loop over its storage,
/// and compound assignments into plain ones.
@NullMarked
package be.imgn.script.internal.lowering;

import org.jspecify.annotations.NullMarked;
