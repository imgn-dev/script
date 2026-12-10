package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.semantics.LocalVariable;
import org.jspecify.annotations.Nullable;

/// Where a leaf of a [DecisionTree] takes the value of one of its arm's bindings from.
///
/// @param local the binding
/// @param occurrence the position in the scrutinee of the value it binds
/// @param cast the class the value is cast to, a type pattern's class that a type test established; `null` when the
///     value already has the binding's type
public record BindingSource(
        LocalVariable local,
        Occurrence occurrence,
        @Nullable DeclaredClass cast) {}
