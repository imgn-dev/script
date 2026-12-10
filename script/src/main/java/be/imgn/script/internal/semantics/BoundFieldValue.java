package be.imgn.script.internal.semantics;

/// A field's value in a [BoundExpression.StructConstruction], an initialiser as written or an omitted field's
/// default, or in a [BoundExpression.VariantConstruction].
///
/// @param field the field
/// @param value its value, of a type assignable to the field's
public record BoundFieldValue(FieldSymbol field, BoundExpression value) {}
