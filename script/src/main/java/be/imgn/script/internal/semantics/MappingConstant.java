package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaMethod;

/// The linkage constant through which the handler of a mapped Java call loads the `ExceptionMapping` of the method
/// or constructor it calls (milestone 3 design 7.5).
///
/// The constant is keyed by the class the member is seen through, the member's name and its erased descriptor (plan
/// amendment 10): the mappings of a member seen through a subclass include the subclass's own (amendment 36), so the
/// declaring class alone would not tell them apart.
///
/// @param seenThrough the declared class whose model listed the member: the receiver's class, or the class named
/// @param member the mapped method or constructor
/// @param name the constant's name in the class file, `Class$member` (`Class$new` for a constructor), with `$n`
///     appended, `n` the member's index among its overloads in descriptor order, when those overloads differ in
///     their mappings
public record MappingConstant(DeclaredClass seenThrough, JavaMethod member, String name) {}
