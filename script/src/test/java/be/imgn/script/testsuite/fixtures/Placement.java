package be.imgn.script.testsuite.fixtures;

import org.jspecify.annotations.Nullable;

/// Where something is placed, declared as the struct `Placement` by the standard engine (milestone 4 design 13.1):
/// a struct that nests a `vec3`, holds a nullable [Hero] (`Hero?`) and a nullable position (`Option<vec3>`).
///
/// @param label what is placed
/// @param at where it is
/// @param owner who owns it, if anyone
/// @param target where it heads, if anywhere
public record Placement(
        String label,
        Position at,
        @Nullable Hero owner,
        @Nullable Position target) {}
