package be.imgn.script.internal.syntax;

import java.util.List;

/// A declaration of a type at the top level of a module (milestone 4 design 1.1, 2.1): a struct or a sum type, with
/// its methods and operator definitions (design 1.5, 5).
public sealed interface TypeDeclaration extends TopLevelItem permits StructDeclaration, EnumDeclaration {

    /// Returns the type's name.
    String name();

    /// Returns where its name is written.
    SourceSpan nameSpan();

    /// Returns its methods in declaration order.
    List<FunctionDeclaration> methods();

    /// Returns its operator definitions in declaration order.
    List<OperatorDeclaration> operators();

    /// Returns whether its body had a syntax error.
    boolean broken();
}
