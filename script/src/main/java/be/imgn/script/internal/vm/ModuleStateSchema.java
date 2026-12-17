package be.imgn.script.internal.vm;

import be.imgn.script.internal.layout.LayoutDescription;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.CoroutineFrameLayout;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The state schema of a compiled module (milestone 7 design 7.3): what saving its state and matching a save to
/// it read, and what decides what a reload keeps. The compiler computes it, on any thread; the compiled module
/// and each of its installations hold it. It is part of no interface fingerprint. Immutable.
///
/// Types are the checker's, compared as the checker compares them (a module's type by its symbol), so a schema
/// is compared with another compilation's by names and fingerprints, never by `equals`.
///
/// @param moduleName the module's name
/// @param variables its module variables, in declaration order
/// @param types the structs and sum types it declares, in declaration order
/// @param functions its named functions, methods and operators, in source order, after its module initialiser,
///     the enclosing function of the lambdas written at the top level
/// @param lambdas every lambda literal written in it, inlined and direct ones included, in source order
/// @param handlers its declared event handlers, in source order
/// @param coroutines its coroutine functions, in source order (milestone 10 design 6.1)
public record ModuleStateSchema(
        String moduleName,
        List<Variable> variables,
        List<TypeLayout> types,
        List<NamedFunction> functions,
        List<Lambda> lambdas,
        List<Handler> handlers,
        List<Coroutine> coroutines) {

    public ModuleStateSchema {
        variables = List.copyOf(variables);
        types = List.copyOf(types);
        functions = List.copyOf(functions);
        lambdas = List.copyOf(lambdas);
        handlers = List.copyOf(handlers);
        coroutines = List.copyOf(coroutines);
    }

    /// Returns the variable `name`, or `null` if the module has none.
    public @Nullable Variable variableNamed(String name) {
        for (var variable : variables) {
            if (variable.name().equals(name)) {
                return variable;
            }
        }
        return null;
    }

    /// Returns the coroutine function whose resume slot has the identity `identity`, or `null` if the module has
    /// none.
    public @Nullable Coroutine coroutineOf(FunctionIdentity identity) {
        for (var coroutine : coroutines) {
            if (coroutine.identity().equals(identity)) {
                return coroutine;
            }
        }
        return null;
    }

    /// A module variable.
    ///
    /// @param name its name
    /// @param type its type
    /// @param mutable whether it is declared with `var`
    /// @param hasInitializer whether the module class has its initialiser method, `$init$name`, which computes
    ///     its initial value; a declaration whose initialiser cannot complete has none
    /// @param cellNames the linkage names of its cells, in layout order: its name for a variable of a scalar
    ///     type, one per scalar for a compound one, named after the scalar's path (`player$position$x`)
    /// @param layoutFingerprint the deep layout fingerprint of its type ([DeepLayoutFingerprint])
    public record Variable(
            String name,
            Type type,
            boolean mutable,
            boolean hasInitializer,
            List<String> cellNames,
            long layoutFingerprint) {

        public Variable {
            cellNames = List.copyOf(cellNames);
        }
    }

    /// A struct or sum type the module declares.
    ///
    /// @param type the type
    /// @param layout where its fields are kept (milestone 4 design 7.1), as the compilation result records it
    /// @param defaults the defaults of a struct's fields that have one, in field order; empty for a sum type
    /// @param layoutFingerprint the deep layout fingerprint of the type
    public record TypeLayout(Type type, LayoutDescription layout, List<FieldDefault> defaults, long layoutFingerprint) {

        public TypeLayout {
            defaults = List.copyOf(defaults);
        }
    }

    /// The default of a struct's field.
    ///
    /// @param field the field's name
    /// @param value the folded default: a [BoundExpression.Literal] (a `null` literal for `null`), a
    ///     [BoundExpression.CompoundConstant], an empty collection or a function constant
    public record FieldDefault(String field, BoundExpression value) {}

    /// A method of the module class.
    ///
    /// @param name its name, such as `update`, `Money$dollars` or `update$lambda$1`
    /// @param descriptor its type
    public record MethodRef(String name, MethodTypeDesc descriptor) {}

    /// A named function, method or operator, or the module initialiser.
    ///
    /// @param identity its identity (milestone 6 design 1.6)
    /// @param type its function type: a method's parameters start with the type of `self`
    /// @param exported whether the module exports it, which then gives it a script call site (milestone 6
    ///     design 6.6)
    /// @param method its method, `(P...)R` scalarised, without the `FunctionValue` a slot's target takes
    ///     first
    /// @param layoutFingerprint the deep layout fingerprint of its signature
    public record NamedFunction(
            FunctionIdentity identity, FunctionType type, boolean exported, MethodRef method, long layoutFingerprint) {}

    /// A capture of a lambda, as its logical capture list has it.
    ///
    /// @param name the captured local's name
    /// @param type its type
    public record Capture(String name, Type type) {}

    /// A lambda literal.
    ///
    /// @param identity its identity, with its fingerprint (milestone 6 design 1.6)
    /// @param type its function type
    /// @param captures its logical captures, in capture order (the order of their first mention)
    /// @param captureLayout its physical capture layout, as the slot of a value of it lays its captures out
    /// @param valueMethod the method a value of it calls, `(FunctionValue, P...)R`, if it has a value form (an
    ///     allocating or scoped lambda, or one that captures nothing and is neither inlined nor direct); `null`
    ///     for an inlined or direct lambda, which matters only as the enclosing function of those inside it
    /// @param layoutFingerprint the deep layout fingerprint of its signature and physical capture layout
    public record Lambda(
            FunctionIdentity identity,
            FunctionType type,
            List<Capture> captures,
            CaptureShape captureLayout,
            @Nullable MethodRef valueMethod,
            long layoutFingerprint) {

        public Lambda {
            captures = List.copyOf(captures);
        }
    }

    /// A declared event handler.
    ///
    /// @param identity its identity: its module, `on` and the event's path, and its ordinal
    /// @param eventPath the event's path, without `events.`
    /// @param type its function type: the event's parameter types, no result
    /// @param bodyFingerprint the fingerprint of its parameters and body, computed as a lambda's is
    /// @param method its method, `(P...)V`
    /// @param layoutFingerprint the deep layout fingerprint of its signature
    public record Handler(
            FunctionIdentity identity,
            String eventPath,
            FunctionType type,
            long bodyFingerprint,
            MethodRef method,
            long layoutFingerprint) {}

    /// A coroutine function (milestone 10 design 6.1): what a save writes of it, and what a restore proves a saved
    /// description of it equal to.
    ///
    /// @param identity its identity, of kind [FunctionIdentity.Kind#COROUTINE]
    /// @param type its function type: its parameters and its result
    /// @param fingerprint its body fingerprint (design 6.2)
    /// @param variables its frame variables, the parameters first
    /// @param states its states 1 to n, in order: state `k` is `states.get(k - 1)`
    /// @param frameLayout the layout of its frame variables' scalars in the frame's arrays, in variable order
    /// @param line the source line of its declaration, which inspection shows for a coroutine a restore reset to
    ///     its start (design 8); not saved
    public record Coroutine(
            FunctionIdentity identity,
            FunctionType type,
            long fingerprint,
            List<FrameVariable> variables,
            List<FrameState> states,
            CaptureShape frameLayout,
            int line) {

        public Coroutine {
            variables = List.copyOf(variables);
            states = List.copyOf(states);
        }
    }

    /// A frame variable of a coroutine function.
    ///
    /// @param name its name in the frame
    /// @param type its type
    /// @param role what it is to its loop
    /// @param held the position of its loop's held collection among the frame variables, for a loop's counter;
    ///     -1 otherwise
    public record FrameVariable(String name, Type type, CoroutineFrameLayout.FrameRole role, int held) {}

    /// A state of a coroutine function.
    ///
    /// @param form its `wait`'s form
    /// @param callee the identity of the coroutine function a `wait f(args)` starts, of kind
    ///     [FunctionIdentity.Kind#COROUTINE]; `null` for any other form
    /// @param liveSet the positions of the frame variables live there, increasing
    /// @param line the source line of its `wait`, which inspection shows (design 8); not saved
    /// @param until whether its `wait` is a `wait until c;`, which inspection describes as waiting until a
    ///     condition; not saved
    public record FrameState(
            BoundStatement.WaitForm form,
            @Nullable FunctionIdentity callee,
            List<Integer> liveSet,
            int line,
            boolean until) {

        public FrameState {
            liveSet = List.copyOf(liveSet);
        }
    }
}
