package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.DeclaredClass;
import java.util.List;

/// The constants of declared Java enums that scripts can see, which the pattern analysis needs to know whether a
/// column of an enum is complete (milestone 4 design 4.6: only if every constant is visible).
@FunctionalInterface
public interface EnumConstants {

    /// Returns the names of the constants of `enumClass`, a declared Java enum, that scripts can see, in
    /// declaration order.
    List<String> visibleConstants(DeclaredClass enumClass);
}
