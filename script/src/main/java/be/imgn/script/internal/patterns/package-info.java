/// The analysis of patterns (milestone 4 design 4.6): which `match` arms are unreachable, which `match` misses a
/// value, and which `if let` cannot fail, within a budget of work per match and per module.
@NullMarked
package be.imgn.script.internal.patterns;

import org.jspecify.annotations.NullMarked;
