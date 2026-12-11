package be.imgn.script.internal.semantics;

/// A type whose values are one counted reference scalar (milestone 6 design F1): a collection, whose scalar is
/// a storage, or a function, whose scalar is a function value. Every counting rule of milestone 5 (R1 to R8,
/// the classification as owned or borrowed, the cleanup handler's pool, the coverage rule) applies to the
/// scalars of these types alike; this is the one test of "a counted scalar" (plan refinement 6).
public sealed interface CountedType extends Type permits CollectionType, FunctionType {}
