package be.imgn.script.internal.layout;

import be.imgn.script.internal.semantics.Type;
import java.lang.constant.ClassDesc;

/// One scalar of a layout (milestone 4 design 7.1): a JVM value that a value of a compound type is made of.
///
/// @param path the scalar's name relative to the value, its parts joined with `$` (design 7.2): `x`, `position$x`,
///     `tag`, `int0`, `ref0`, `position$tag`; empty for the only scalar of a scalar type
/// @param kind its JVM kind
/// @param jvmClass its JVM type: `int` (but `boolean` for a `bool`, as a `bool` parameter is passed), `float`,
///     `String`, or a Java class
/// @param type the script type of its values: `i32`, `bool`, `f32`, `string`, `string?` or a Java class type for a
///     field; `i32` for a tag and an `int` pool slot, `f32` for a `float` pool slot, and the nullable type of the
///     class for a reference pool slot, since the variants that do not use the slot store `null` in it
public record Scalar(String path, ScalarKind kind, ClassDesc jvmClass, Type type) {}
