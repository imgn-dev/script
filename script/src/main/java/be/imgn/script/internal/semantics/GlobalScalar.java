package be.imgn.script.internal.semantics;

import be.imgn.script.internal.vm.Signature.VariableSignature;

/// One scalar of a global variable of a struct type, which the VM keeps in a cell of its own (milestone 4 design
/// 7.6): lowering takes a read or a store of the variable apart into reads and stores of these.
///
/// @param path the variable's path, such as `world.spawn`
/// @param signature the variable's signature when the unit was compiled
/// @param index the scalar's index in the layout of the variable's type
/// @param scalarPath the scalar's path in that layout, such as `x` or `at$x`
/// @param type the scalar's type, which decides the class of its cell
public record GlobalScalar(String path, VariableSignature signature, int index, String scalarPath, Type type) {}
