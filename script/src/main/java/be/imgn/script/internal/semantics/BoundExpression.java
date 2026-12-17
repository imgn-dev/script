package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.layout.ColumnKind;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// An expression of the bound tree: names are resolved, operators are resolved for their operand types, and every
/// expression has its type. Nodes keep the source spans the code generator needs for line numbers.
///
/// The nodes are grouped in families ([Leaf], [Literal] among them, [Operation], [Invocation], [ControlValue],
/// [Compound], [Lowered]) so that a stage can dispatch on a handful of cases and leave each family to a method of
/// its own.
public sealed interface BoundExpression {

    Type type();

    SourceSpan span();

    /// An expression without operands: a literal, a read of a local, a module variable, a global variable or a host
    /// array, or an error.
    sealed interface Leaf extends BoundExpression {}

    /// A constant value: a literal of the source, or the folded value of a constant.
    sealed interface Literal extends Leaf {}

    /// An operator applied to operands.
    sealed interface Operation extends BoundExpression {}

    /// A call.
    sealed interface Invocation extends BoundExpression {}

    /// A call of a member of the runtime of events or of coroutines on one operand, which runs no script code:
    /// `subscribe` and a subscription's `cancel()` (milestone 6 design 9.3), or a coroutine handle's members
    /// (milestone 10 design 2.5).
    /// An invocation that coroutines add (milestone 10 design 2.2, 4.6): the start of a coroutine, or the result a
    /// join delivers.
    sealed interface CoroutineInvocation extends Invocation {}

    sealed interface MemberCall extends Invocation {

        /// Returns the call's only operand.
        BoundExpression operand();

        /// Returns the name of the member called, as a script writes it.
        String memberName();
    }

    /// A block, an `if` or a `match` used as a value.
    sealed interface ControlValue extends BoundExpression {}

    /// A compound value (milestone 4 design 1) built, taken apart or compared; lowering expands each into scalars
    /// (design 7.5).
    sealed interface Compound extends BoundExpression {}

    /// An expression on arrays and lists (milestone 5 design 1.2, 1.3): a literal, an element read, a member call, or
    /// the current value of the element place an assignment changes. Lowering takes each apart into column accesses
    /// and the calls of the runtime of collections (design 5.1, 5.4).
    sealed interface CollectionExpression extends BoundExpression {}

    /// A node that only lowering creates, for the code generator (milestone 4 design 7.4); the binder never does.
    sealed interface Lowered extends BoundExpression {}

    record IntegerLiteral(int value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.I32;
        }
    }

    record LongLiteral(long value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.I64;
        }
    }

    record FloatLiteral(float value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.F32;
        }
    }

    record BooleanLiteral(boolean value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.BOOL;
        }
    }

    record StringLiteral(String value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.STRING;
        }
    }

    /// The literal `null` (milestone 3 design 3.1), of the null type until it meets an expected nullable type.
    record NullLiteral(SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return NullType.NULL;
        }
    }

    /// A function of the module used as a value (milestone 6 design 1.4), or a lambda that captures nothing (1.2
    /// rule 5): its installation's immortal value, one linkage constant (design 2.2, F3), which no count
    /// changes. A constant of function type folds to one too.
    ///
    /// @param function the function, of the module, not a method, or the lambda
    /// @param type its type, the function type of its signature
    record FunctionConstant(ValueFunction function, FunctionType type, SourceSpan span) implements Literal {

        /// Returns this value used at `useSpan`, the use of a constant whose value it is.
        public FunctionConstant at(SourceSpan useSpan) {
            return new FunctionConstant(function, type, useSpan);
        }
    }

    /// A prefix operator applied to its operand.
    ///
    /// @param operatorSpan the span of the operator token, for the line of code generated for the operator
    record Unary(
            BoundUnaryOperator operator, BoundExpression operand, Type type, SourceSpan operatorSpan, SourceSpan span)
            implements Operation {}

    /// A binary operator applied to its operands.
    ///
    /// @param operatorSpan the span of the operator token: a trap raised by the operator reports this line
    record Binary(
            BoundBinaryOperator operator,
            BoundExpression left,
            BoundExpression right,
            Type type,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements Operation {}

    /// `i32(x)`, `f32(x)` or `string(x)` (design 6.2): the operand converted to the target type.
    record Conversion(BuiltinType target, BoundExpression operand, SourceSpan span) implements Operation {

        @Override
        public Type type() {
            return target;
        }
    }

    /// An implicit widening of a value passed to a Java parameter or stored in a Java field (milestone 3 design 4.5):
    /// `i32` to `long` or `double`, `f32` to `double`, and Java's other lossless widenings (JLS 5.1.2) between
    /// primitives, such as a Java `short` to `int`.
    ///
    /// @param type the parameter's or field's type: `i32`, `f32` or a Java primitive type
    record JavaWidening(BoundExpression operand, Type type, SourceSpan span) implements Operation {}

    /// The conversion of a function value passed to Java where the host functional interface `type` is expected
    /// (milestone 6 design 5.1, 5.2): an argument of a Java method or constructor or of a host function, or a
    /// value stored in a Java field. The function, of the interface's mapped type, is borrowed: the conversion
    /// freezes it and gives Java a proxy of the interface over the frozen copy, running no script code.
    ///
    /// @param function the function value converted
    /// @param type the interface, as a non-null declared class type
    record JavaCallback(BoundExpression function, JavaClassType type, SourceSpan span) implements Operation {}

    /// A call of a function of the module; its type is the function's return type.
    record Call(FunctionSymbol function, List<BoundExpression> arguments, SourceSpan span) implements Invocation {

        public Call {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return function.returnType();
        }
    }

    /// A call through a function value (milestone 6 design 1.5): `f(x)`, `handlers[i](x)`, `self.onDone()`,
    /// `make()(x)`. The callee is evaluated first, then the arguments left to right; its type is the function
    /// type's result. Lowering keeps the callee as the call's first operand (design F6) and takes the arguments
    /// apart as a call of a function of the module does.
    ///
    /// @param callee the function value, of a function type
    /// @param arguments the arguments, each of its parameter's type
    record ValueCall(BoundExpression callee, List<BoundExpression> arguments, SourceSpan span) implements Invocation {

        public ValueCall {
            arguments = List.copyOf(arguments);
        }

        /// Returns the type of the callee.
        public FunctionType functionType() {
            return (FunctionType) callee.type();
        }

        @Override
        public Type type() {
            return functionType().resultType();
        }
    }

    /// `left op right` on a struct or sum type: a call of the operator definition `operator` (milestone 4 design 5).
    /// The operands stay in source order, which is the order they are evaluated in. `a > b` calls `b < a`
    /// (`swapped`), `a >= b` is `!(a < b)` (`negated`), and `a <= b` is `!(b < a)` (both).
    ///
    /// @param swapped whether the call takes the operands as `(right, left)`
    /// @param negated whether the value is the negation of the call's
    /// @param type the operator's return type, or `bool` when negated
    record OperatorCall(
            FunctionSymbol operator,
            BoundExpression left,
            BoundExpression right,
            boolean swapped,
            boolean negated,
            Type type,
            SourceSpan span)
            implements Invocation {}

    /// `-operand` on a struct or sum type: a call of its unary operator definition `operator` (milestone 4 design 5).
    record UnaryOperatorCall(FunctionSymbol operator, BoundExpression operand, Type type, SourceSpan span)
            implements Invocation {}

    /// A call of a built-in method, property or namespace function; the receiver, if any, is the first argument.
    record BuiltinCall(BuiltinFunction function, List<BoundExpression> arguments, SourceSpan span)
            implements Invocation {

        public BuiltinCall {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return function.resultType();
        }
    }

    /// A string with interpolations (design 6.5): `pieces` has one more element than `parts`, whose values, of any
    /// type with a value, are converted with the rules of `string(...)`. Lowering turns it into conversions and a
    /// call of `Strings.interpolate`.
    record Interpolation(List<String> pieces, List<BoundExpression> parts, SourceSpan span) implements Operation {

        public Interpolation {
            pieces = List.copyOf(pieces);
            parts = List.copyOf(parts);
        }

        @Override
        public Type type() {
            return BuiltinType.STRING;
        }
    }

    /// A call of a host function (design 3.3), or a raise of an event (milestone 6 design 9.4, plan amendment
    /// 95), which is a call of the VM's call site of the event; its type is the function's return type.
    ///
    /// @param path the function's path, such as `dice.roll`, or `events.` and the event's path for a raise
    /// @param signature its signature when the module was compiled, which gives the types of the call; the
    ///     event's raise signature for a raise
    record HostFunctionCall(String path, FunctionSignature signature, List<BoundExpression> arguments, SourceSpan span)
            implements Invocation {

        /// What starts the path of a raise of an event (milestone 6 design 9.4), whose event's path follows: no
        /// host function's path starts so, since `events` is predeclared (design 3.1).
        private static final String RAISE_PREFIX = "events.";

        public HostFunctionCall {
            arguments = List.copyOf(arguments);
        }

        /// Returns the path of the call that raises the event `eventPath`: `events.entityHit`.
        static String raisePathOf(String eventPath) {
            return RAISE_PREFIX + eventPath;
        }

        /// Returns whether this call raises an event (milestone 6 design 9.4), through the VM's call site of
        /// the event rather than a host function's.
        public boolean isRaise() {
            return path.startsWith(RAISE_PREFIX);
        }

        /// Returns the path of the event this call raises, without `events.`.
        public String eventPath() {
            return path.substring(RAISE_PREFIX.length());
        }

        @Override
        public Type type() {
            return signature.returnType();
        }
    }

    /// `events.e.subscribe(handler)` or `subscription.cancel()` (milestone 6 design 9.3): a call of the
    /// runtime of events, which runs no script code. A subscription borrows the handler, which the event's
    /// registry retains (F9), and is owned by the module whose code makes it, which the call's linkage entry
    /// names; a cancellation takes the subscription.
    ///
    /// @param member which call
    /// @param eventPath the path of the event subscribed to, `""` for a cancellation
    /// @param operand the handler, of the event's function type, or the subscription cancelled
    record SubscriptionCall(SubscriptionMember member, String eventPath, BoundExpression operand, SourceSpan span)
            implements MemberCall {

        @Override
        public String memberName() {
            return member.methodName();
        }

        @Override
        public Type type() {
            return member == SubscriptionMember.SUBSCRIBE ? SubscriptionType.SUBSCRIPTION : BuiltinType.UNIT;
        }
    }

    /// The calls of the runtime of events a script makes (milestone 6 design 9.3).
    enum SubscriptionMember {
        /// `events.e.subscribe(handler)`, which returns the new `Subscription`.
        SUBSCRIBE("subscribe"),
        /// `subscription.cancel()`.
        CANCEL("cancel");

        private final String methodName;

        SubscriptionMember(String methodName) {
            this.methodName = methodName;
        }

        /// Returns the name scripts call the member by.
        public String methodName() {
            return methodName;
        }
    }

    /// `start f(args)` (milestone 10 design 2.2): a call of the start method of the coroutine function `function`,
    /// of this module or imported, which creates the coroutine, runs it at once up to its first suspension or its
    /// end, and yields its handle; or the start of the child of `wait f(args)` (design 2.3), which its waiter owns.
    ///
    /// @param function the coroutine function
    /// @param arguments the arguments, each of its parameter's type
    /// @param owned whether it starts the owned child of a `wait f(args)`, which keeps its result for its waiter
    ///     (design 4.6), rather than a coroutine whose result no one takes
    record Start(FunctionSymbol function, List<BoundExpression> arguments, boolean owned, SourceSpan span)
            implements CoroutineInvocation {

        public Start {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return CoroutineType.COROUTINE;
        }
    }

    /// The result of the child the `wait f(args)` right before it joined (milestone 10 design 4.6), which only the
    /// binder places, right after that `wait`, as the value a `let`, a `var` or an assignment stores, or as a
    /// discarded value. Taking it ends the join: it is delivered once, owned, as a call's result is, and a result
    /// of a compound type comes back through the return registers. A result of the type `()` takes nothing.
    ///
    /// @param type the coroutine function's result type
    record JoinResult(Type type, SourceSpan span) implements CoroutineInvocation {}

    /// A member of a coroutine's handle (milestone 10 design 2.5), which runs no script code: `c.done`, a
    /// property, or `c.cancel()`.
    ///
    /// @param member which member
    /// @param operand the handle
    record CoroutineCall(CoroutineMember member, BoundExpression operand, SourceSpan span) implements MemberCall {

        @Override
        public String memberName() {
            return member.memberName();
        }

        @Override
        public Type type() {
            return member == CoroutineMember.DONE ? BuiltinType.BOOL : BuiltinType.UNIT;
        }
    }

    /// The members of a coroutine's handle (milestone 10 design 2.5).
    enum CoroutineMember {
        /// `c.done`: whether the coroutine has ended.
        DONE("done"),
        /// `c.cancel()`: ends the coroutine if it has not ended.
        CANCEL("cancel");

        private final String memberName;

        CoroutineMember(String memberName) {
            this.memberName = memberName;
        }

        /// Returns the name scripts use for the member.
        public String memberName() {
            return memberName;
        }
    }

    /// `new Type(arguments)` (milestone 3 design 4.1): a call of a visible constructor, whose value is the new object.
    /// Its type is `Result<Type, E>` when the constructor maps exceptions to results (design 6.2).
    ///
    /// @param constructor the constructor, which its class declares: the owner of the call (design 7.1)
    /// @param mapping the linkage constant of the constructor's exception mapping, through which a handler tests
    ///     the exceptions it throws; `null` when it maps none
    record JavaNew(
            JavaMethod constructor,
            List<BoundExpression> arguments,
            @Nullable MappingConstant mapping,
            SourceSpan span) implements Invocation {

        public JavaNew {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return JavaTypes.callType(constructor);
        }

        /// Returns the type of the new object, which the `Ok` of a mapped constructor matches.
        public Type valueType() {
            return new JavaClassType(constructor.declaringClass());
        }
    }

    /// A call of a visible Java method (milestone 3 design 4.1): an instance method of `receiver`, or a static
    /// method. Its type is that of the method's result as scripts see it (design 4.4), or `Result<T, E>` when the
    /// method maps exceptions to results (design 6.2).
    ///
    /// @param method the method, listed by the model of the receiver's class or of the class named; its declaring
    ///     class is the owner of the call (design 7.1)
    /// @param receiver the object whose method is called, or `null` for a static method
    /// @param mapping the linkage constant of the method's exception mapping, through which a handler tests the
    ///     exceptions it throws; `null` when it maps none
    /// @param nameSpan the span of the method's name: a trap raised by the call reports its line
    record JavaCall(
            JavaMethod method,
            @Nullable BoundExpression receiver,
            List<BoundExpression> arguments,
            @Nullable MappingConstant mapping,
            SourceSpan nameSpan,
            SourceSpan span)
            implements Invocation {

        public JavaCall {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return JavaTypes.callType(method);
        }

        /// Returns the type of the method's result as scripts see it, which the `Ok` of a mapped method matches.
        public Type valueType() {
            return JavaTypes.resultType(method.result());
        }

        /// Returns the type of the method's result as generated code holds it: a record object for a record
        /// declared or mapped as a struct, which lowering takes apart (milestone 4 design 8.2).
        public Type heldValueType() {
            return JavaTypes.heldType(method.result());
        }
    }

    /// A call of the built-in `print` function.
    record Print(BoundExpression argument, SourceSpan span) implements Invocation {

        @Override
        public Type type() {
            return BuiltinType.UNIT;
        }
    }

    /// A block used as a value: its statements run, then its trailing value is the block's value.
    record BlockValue(BoundBlock block, Type type) implements ControlValue {

        @Override
        public SourceSpan span() {
            return block.span();
        }
    }

    /// An `if` used as a value: every arm and the `else` block have a value of the `if`'s type.
    record IfValue(List<BoundIfArm> arms, BoundBlock elseBlock, Type type, SourceSpan span) implements ControlValue {

        public IfValue {
            arms = List.copyOf(arms);
        }
    }

    /// A `match` used as a value (milestone 4 design 4.4): every arm's body has a value of the `match`'s type, or
    /// cannot complete normally.
    record MatchValue(BoundExpression scrutinee, List<BoundArm> arms, Type type, SourceSpan span)
            implements ControlValue {

        public MatchValue {
            arms = List.copyOf(arms);
        }
    }

    /// `Point { x: 1, y: 2 }` (milestone 4 design 1.2): the initialisers in written order, which is their evaluation
    /// order, then the defaults of the omitted fields in declaration order.
    record StructConstruction(StructType type, List<BoundFieldValue> values, SourceSpan span) implements Compound {

        public StructConstruction {
            values = List.copyOf(values);
        }
    }

    /// `Outcome.Hit { damage: 12 }`, `Outcome.Heal(5)` or `Outcome.Miss` (milestone 4 design 2.2), or `Some(v)`
    /// (design 3.2): the variant of tag `tag` of `type`, a sum type, an `Option` or a `Result`, with the values of
    /// its fields in written order, which is their evaluation order. `Some()` gives no value to its field of type
    /// `()`, which has no scalars.
    record VariantConstruction(Type type, int tag, List<BoundFieldValue> values, SourceSpan span) implements Compound {

        public VariantConstruction {
            values = List.copyOf(values);
        }

        /// Returns the index of `field` among the fields of the variant, in declaration order. Fields are found by
        /// name, unique in a variant, since the fields of the built-in variants are made anew on each request
        /// ([BuiltinVariants]).
        ///
        /// @throws IllegalArgumentException if `field` is not a field of the variant
        public int fieldIndexOf(FieldSymbol field) {
            var fields = BuiltinVariants.fieldsOf(type, tag);
            for (var index = 0; index < fields.size(); index++) {
                if (fields.get(index).name().equals(field.name())) {
                    return index;
                }
            }
            throw new IllegalArgumentException("'" + field.name() + "' is not a field of the variant");
        }
    }

    /// `target.field` where `target` is a struct value (milestone 4 design 1.4).
    record FieldRead(BoundExpression target, FieldSymbol field, SourceSpan span) implements Compound {

        @Override
        public Type type() {
            return field.type();
        }
    }

    /// `left == right`, or `left != right` when `negated`, on two values of one compound type: field by field, each
    /// with its own type's `==`, every comparison evaluated (milestone 4 design 1.3); or on two collections of one
    /// type, element by element (milestone 5 design 1.6).
    record CompoundEquality(BoundExpression left, BoundExpression right, boolean negated, SourceSpan span)
            implements Compound {

        @Override
        public Type type() {
            return BuiltinType.BOOL;
        }
    }

    /// An operation of the built-in structs `vec2`, `vec3`, `vec4` and `quat` (milestone 4 design 6.1), `operator`
    /// applied to `operands` in source order, which is their evaluation order: `a + b` has the operands `a` and
    /// `b`, `s * a` (`SCALE_LEFT`) `s` and `a`, a method its receiver first (`a.lerp(b, t)`: `a`, `b`, `t`), and
    /// `quat.fromAxisAngle(axis, angle)` its two arguments. Lowering expands it into `f32` operations, or calls
    /// `VectorMath` for `normalized` (design 7.9).
    ///
    /// @param type the result's type: a built-in struct, `f32` for `dot`, `length`, `lengthSquared` and
    ///     `distance`, or `string` for the text form
    record VectorOperation(VectorOperator operator, List<BoundExpression> operands, Type type, SourceSpan span)
            implements Compound {

        public VectorOperation {
            operands = List.copyOf(operands);
        }
    }

    /// The folded value of a constant of a compound type (milestone 4 design 1.8): one value per scalar of its
    /// layout, in layout order, each an `Integer`, `Float`, `Boolean` or `String`, an [EmptyCollection] for a
    /// collection field holding `[]` (milestone 5 design 1.2), a [FunctionConstant] for a function field
    /// (milestone 6 design 1.2 rule 5), or `null` for a nullable field holding `null` and for a reference slot
    /// a variant does not use. Each use of a struct or sum type constant is one, which lowering turns into a
    /// literal per scalar, and the empty storage for an empty collection.
    ///
    /// @param scalars the values, unmodifiable
    record CompoundConstant(Type type, List<@Nullable Object> scalars, SourceSpan span) implements Compound {

        public CompoundConstant {
            scalars = Collections.unmodifiableList(new ArrayList<>(scalars));
        }

        /// Returns this value used at `useSpan`.
        public CompoundConstant at(SourceSpan useSpan) {
            return new CompoundConstant(type, scalars, useSpan);
        }

        /// Returns the value of each scalar, in layout order: a literal, a `null` literal for `null`, an empty
        /// collection, or a function constant.
        public List<BoundExpression> values() {
            var values = new ArrayList<BoundExpression>();
            for (var scalar : scalars) {
                values.add(
                        switch (scalar) {
                            case null -> new NullLiteral(span);
                            case EmptyCollection empty -> empty.at(span);
                            case FunctionConstant function -> function.at(span);
                            default -> ConstantFolder.literalOf(scalar, span);
                        });
            }
            return values;
        }
    }

    /// `[a, b, c]` (milestone 5 design 1.2): a new array or list holding the values of `elements`, evaluated in
    /// written order, at least one.
    ///
    /// @param type the literal's type: the expected `Array` or `List` type, or a `List` of the first element's type
    record ListLiteral(CollectionType type, List<BoundExpression> elements, SourceSpan span)
            implements CollectionExpression {

        public ListLiteral {
            elements = List.copyOf(elements);
        }
    }

    /// `[k1: v1, k2: v2]` (milestone 5 design 1.2): a new map holding the entries of `keys` and `values`, evaluated
    /// in written order, each key before its value, at least one entry. A key written twice keeps the position of
    /// its first entry and the value of its last, as successive insertions do.
    ///
    /// @param type the literal's type: the expected `Map` type, or a `Map` of the first key's and value's types
    /// @param keys the keys, as many as the values
    /// @param values the values
    record MapLiteral(MapType type, List<BoundExpression> keys, List<BoundExpression> values, SourceSpan span)
            implements CollectionExpression {

        public MapLiteral {
            keys = List.copyOf(keys);
            values = List.copyOf(values);
        }

        /// Returns the keys and values in evaluation order: each key, then its value.
        public List<BoundExpression> operands() {
            var operands = new ArrayList<BoundExpression>();
            for (var index = 0; index < keys.size(); index++) {
                operands.add(keys.get(index));
                operands.add(values.get(index));
            }
            return operands;
        }
    }

    /// `Array.filled(length, value)` or `List.filled(length, value)` (milestone 5 design 1.2): a new array or list of
    /// `length` copies of `value`, evaluated in that order; an `invalid argument` trap for a negative length, a
    /// `collection too large` trap for one above the maximum (design 4.3).
    ///
    /// @param type the result's type: an `Array` for `Array.filled`, a `List` for `List.filled`
    record FilledCollection(CollectionType type, BoundExpression length, BoundExpression value, SourceSpan span)
            implements CollectionExpression {}

    /// The text form of `collection`, an array, a list or a map whose elements have one (milestone 5 design 1.6), as
    /// `print`, `string(...)` and interpolation give it: a `string`. Its element texts come from the unit's helper
    /// `$text$n`, which calls the `toString` of struct and sum-type elements, so it may run script code
    /// (design 5.3).
    record CollectionText(BoundExpression collection, SourceSpan span) implements CollectionExpression {

        @Override
        public Type type() {
            return BuiltinType.STRING;
        }

        /// Returns the type of the collection whose text form this is.
        public CollectionType collectionType() {
            return (CollectionType) collection.type();
        }
    }

    /// `[]` with an expected type (milestone 5 design 1.2): the installation's immortal empty storage of the element
    /// type, which never allocates. It is a constant expression, and the folded value of a constant of a collection
    /// type.
    record EmptyCollection(CollectionType type, SourceSpan span) implements CollectionExpression {

        /// Returns this value used at `useSpan`.
        public EmptyCollection at(SourceSpan useSpan) {
            return new EmptyCollection(type, useSpan);
        }
    }

    /// `collection[index]` (milestone 5 design 1.3): element `index` of an array or a list, or an `index out of
    /// bounds` trap; for a map, the value of the key `index`, or a `key not found` trap.
    record ElementRead(BoundExpression collection, BoundExpression index, SourceSpan span)
            implements CollectionExpression {

        @Override
        public Type type() {
            return ((CollectionType) collection.type()).elementType();
        }
    }

    /// A member of an array or a list that does not change it (milestone 5 design 1.3): `length`, `get(i)`, `toList()`
    /// or `toArray()`.
    ///
    /// @param member the member
    /// @param receiver the collection
    /// @param arguments its arguments after the receiver, in written order
    /// @param type the member's result type
    record CollectionCall(
            CollectionMember member,
            BoundExpression receiver,
            List<BoundExpression> arguments,
            Type type,
            SourceSpan span)
            implements CollectionExpression {

        public CollectionCall {
            arguments = List.copyOf(arguments);
        }
    }

    /// A method that changes a collection (milestone 5 design 1.3, 1.4): `add(v)`, `insert(i, v)`, `removeAt(i)`,
    /// `swapRemove(i)`, `removeLast()` or `clear()`, on the collection at `place`, which is resolved for the change
    /// after its indices and the arguments are evaluated.
    ///
    /// @param member the method
    /// @param place the collection the method changes
    /// @param arguments its arguments, in written order
    /// @param type the method's result type
    record CollectionChange(
            CollectionMember member, ElementPlace place, List<BoundExpression> arguments, Type type, SourceSpan span)
            implements CollectionExpression {

        public CollectionChange {
            arguments = List.copyOf(arguments);
        }
    }

    /// The current value of the place that the enclosing [BoundStatement.ElementStore] stores into, as a compound
    /// assignment reads it (milestone 5 design 1.4, step 2): read once, through the indices the place's path
    /// evaluated, before the assigned value is evaluated. It stands only in the value of an element store.
    record PlaceValue(Type type, SourceSpan span) implements CollectionExpression {}

    /// A call of a member of the runtime of collections that generated code calls (milestone 5 design 8.2), which
    /// only lowering creates: a storage's method, a counting operation, a method of the VM's pin stack, or the
    /// test-only borrow checker. The operands are pushed in order, after the VM's pin stack when `onPinStack`; an
    /// instance method's receiver is the first operand otherwise.
    ///
    /// @param member the member called
    /// @param operands its operands, evaluated in order: literals, reads of locals, column reads, and runtime calls
    ///     whose own operands are such, none of which runs script code
    /// @param onPinStack whether the member is a method of the pin stack, its receiver
    /// @param type the result's type: a collection type for a storage, `i32`, `bool`, or `()` for none
    record RuntimeCall(
            RuntimeMember member, List<BoundExpression> operands, boolean onPinStack, Type type, SourceSpan span)
            implements Lowered {

        public RuntimeCall {
            operands = List.copyOf(operands);
        }
    }

    /// A new value of the slot of `lambda` (milestone 6 design F4), whose captures the `init` calls that follow
    /// write: the slot is the unit's linkage entry for the lambda, of layout `captures`, and its target the
    /// lambda's method. Owned, with one holder, or immortal when no capture is counted (F3); or, when `scoped`,
    /// the next object of the VM's arena, pushed on the pin stack and borrowed until the enclosing operation
    /// unwinds it (F11 rule 2).
    record NewFunctionValue(LambdaSymbol lambda, CaptureShape captures, boolean scoped, SourceSpan span)
            implements Lowered {

        @Override
        public Type type() {
            return lambda.type();
        }
    }

    /// The capture `capture` of the `kind` array of the function value `value` reads, in the prologue of a
    /// lambda's method (milestone 6 design 2.1): of type `type`, cast to its class for a reference.
    record CaptureRead(BoundExpression value, ScalarKind kind, int capture, Type type, SourceSpan span)
            implements Lowered {}

    /// A call of a helper of the collection type `collectionType` (milestone 5 design 5.3), a private static method of
    /// the unit, which only lowering creates. Only `$text$n` may run script code: a `toString` of its elements.
    ///
    /// @param helper which helper
    /// @param collectionType the collection type: a map type for `$find$n` and `$slot$n`
    /// @param operands for `$find$n` and `$slot$n`, the map's storage, then the key's scalars in layout order,
    ///     literals or reads of locals; for `$equals$n`, the two storages; for `$text$n`, the storage
    record HelperCall(
            CollectionHelper helper, CollectionType collectionType, List<BoundExpression> operands, SourceSpan span)
            implements Lowered {

        public HelperCall {
            operands = List.copyOf(operands);
        }

        @Override
        public Type type() {
            return switch (helper) {
                case FIND, SLOT -> BuiltinType.I32;
                case EQUALS -> BuiltinType.BOOL;
                case TEXT -> BuiltinType.STRING;
            };
        }
    }

    /// The helpers of a collection type (milestone 5 design 5.3).
    enum CollectionHelper {
        /// `$find$n` of a map type: the entry of a key, or `-1`.
        FIND,
        /// `$slot$n` of a map type: the entry of a key, or `-1 - entry` of an entry reserved for it.
        SLOT,
        /// `$equals$n`: whether two collections are equal (design 1.6).
        EQUALS,
        /// `$text$n`: the text form of a collection (design 1.6).
        TEXT
    }

    /// The installation's immortal empty storage of the shape `descriptor` (milestone 5 design 2.4, 8.4), the value
    /// of an empty literal, which only lowering creates.
    ///
    /// @param descriptor the shape descriptor of the element type (`ColumnLayout`)
    /// @param type the collection type
    record EmptyStorage(String descriptor, Type type, SourceSpan span) implements Lowered {}

    /// A new storage of the shape `descriptor` with `length` neutral elements (milestone 5 design 2.5), held once:
    /// the owned value of a literal or of `filled`, which only lowering creates.
    ///
    /// @param descriptor the shape descriptor of the element type (`ColumnLayout`)
    /// @param length the number of elements, a literal or a read of a local
    /// @param type the collection type
    record NewStorage(String descriptor, BoundExpression length, Type type, SourceSpan span) implements Lowered {}

    /// Reads one scalar of element `index` of the storage `storage` (milestone 5 design 5.1), which only lowering
    /// creates: the column is fetched by its accessor, then indexed; a tag is read with its sign masked,
    /// a reference cast to the class of `type`.
    ///
    /// @param storage a read of the local holding the storage
    /// @param column the column of the scalar
    /// @param index the index, a literal or a read of a local
    /// @param checksIndex whether the index comes from the script, and is checked against the length first
    ///     (`index out of bounds`); otherwise it was checked already
    /// @param type the scalar's type
    record ColumnRead(
            BoundExpression storage,
            ColumnAccess column,
            BoundExpression index,
            boolean checksIndex,
            Type type,
            SourceSpan span)
            implements Lowered {}

    /// A column of a storage: its kind and its number among the columns of that kind (milestone 5 design 4.1).
    ///
    /// @param kind the column's kind
    /// @param number its number within its kind
    record ColumnAccess(ColumnKind kind, int number) {}

    /// Reads return register `index` of kind `kind` (milestone 4 design 7.4), right after the call of a function
    /// whose result has more than one scalar: a reference register is taken, which clears it, and its value cast to
    /// the class of `type`.
    ///
    /// @param type the type of the scalar the register holds
    record RegisterRead(ScalarKind kind, int index, Type type, SourceSpan span) implements Lowered {}

    /// Reads the cell of one scalar of a global variable of a struct type (milestone 4 design 7.6), one of the reads
    /// a read of the whole variable is taken apart into.
    record GlobalScalarRead(GlobalScalar scalar, SourceSpan span) implements Lowered {

        @Override
        public Type type() {
            return scalar.type();
        }
    }

    /// The value of the case of `cases` whose index is the value of `selector`, an `i32`; the last case is taken for
    /// any other value (milestone 4 design 7.5, rule 5). Only the case taken is evaluated, so lowering gives it
    /// only cases without effects.
    ///
    /// @param cases at least two cases, each of type `type`
    record SwitchValue(BoundExpression selector, List<BoundExpression> cases, Type type, SourceSpan span)
            implements Lowered {

        public SwitchValue {
            cases = List.copyOf(cases);
            if (cases.size() < 2) {
                throw new IllegalArgumentException("a switch needs at least two cases");
            }
        }
    }

    /// Calls the accessor of `component` on the record object that the hidden local `record` holds (milestone 4
    /// design 8.2): one read of a component of a record that Java gave scripts. The accessor is Java code, so the
    /// call has the handler of any Java call, and a trap reports the line of `span`, the script's call or
    /// field read that gave the record. A value of a non-null reference type is checked for `null`, as a Java
    /// result is.
    ///
    /// @param record the hidden local holding the record object, which is not `null`
    /// @param component the component read
    /// @param type the type of the value as generated code holds it: the component's struct field type for a
    ///     scalar, or for a nested record, the record object ([JavaTypes#recordObjectType])
    record RecordAccessor(LocalVariable record, RecordComponent component, Type type, SourceSpan span)
            implements Lowered {}

    /// Builds a record object of `recordClass` through its canonical constructor (milestone 4 design 8.2): one
    /// record for a struct that goes to Java, as an argument or a field's value. The constructor is Java code, so
    /// the call has the handler of any Java call, and a trap reports the line of `span`, the script's call or field
    /// write that passes the record.
    ///
    /// @param recordClass the record class, declared or mapped as a struct
    /// @param components one value per component, in order, each a literal or a read of a local: the struct's
    ///     scalar for a component of a scalar type, or the record object of a nested record, which may be `null`
    ///     for a nullable one
    record RecordConstruction(Class<?> recordClass, List<BoundExpression> components, SourceSpan span)
            implements Lowered {

        public RecordConstruction {
            components = List.copyOf(components);
        }

        @Override
        public Type type() {
            return JavaTypes.recordObjectType(recordClass, false);
        }
    }

    /// A lambda that captures (milestone 6 design 1.2, 1.3, F4): evaluating it reads the value of each local it
    /// captures, in the order of its capture layout, and creates a function value holding them, owned, with one
    /// holder, or immortal when it captures no counted scalar (F3). A lambda that captures nothing is a
    /// [FunctionConstant].
    ///
    /// @param captures the reads of the captured locals where the lambda stands, one per capture of `lambda`, in
    ///     order
    record Lambda(LambdaSymbol lambda, List<BoundExpression> captures, SourceSpan span) implements BoundExpression {

        public Lambda {
            captures = List.copyOf(captures);
        }

        @Override
        public Type type() {
            return lambda.type();
        }
    }

    /// Reads a local variable.
    record LocalRead(LocalVariable variable, SourceSpan span) implements Leaf {

        @Override
        public Type type() {
            return variable.type();
        }
    }

    /// Reads a module variable from its cell.
    record ModuleVariableRead(ModuleVariableSymbol variable, SourceSpan span) implements Leaf {

        @Override
        public Type type() {
            return variable.type();
        }
    }

    /// Reads a global variable from its cell (design 3.2).
    ///
    /// @param path the variable's path, such as `character.current.MOD`
    /// @param signature its signature when the module was compiled, which gives its type
    record GlobalVariableRead(String path, VariableSignature signature, SourceSpan span) implements Leaf {

        @Override
        public Type type() {
            return signature.type();
        }
    }

    /// Reads the VM's storage of a host array (milestone 5 design 6.3): an `Array<T>` global that the VM holds,
    /// always pinned, whose elements are places but which cannot be assigned.
    ///
    /// @param path the host array's path, such as `particles`
    /// @param signature its signature, an engine definition, which gives its type
    record HostArrayRead(String path, HostArraySignature signature, SourceSpan span) implements Leaf {

        @Override
        public Type type() {
            return signature.type();
        }
    }

    /// Reads a visible Java field (milestone 3 design 4.1): an instance field of `receiver`, or a static field. Each
    /// read executes the field instruction, so it sees what Java wrote since.
    ///
    /// @param field the field, listed by the model of the receiver's class or of the class named; its declaring
    ///     class is the owner of the read (design 7.1)
    /// @param receiver the object whose field is read, or `null` for a static field
    record JavaFieldRead(JavaField field, @Nullable BoundExpression receiver, SourceSpan span)
            implements BoundExpression {

        @Override
        public Type type() {
            return JavaTypes.resultType(field.type());
        }

        /// Returns the type of the value as generated code holds it: a record object for a record declared or
        /// mapped as a struct, which lowering takes apart (milestone 4 design 8.2).
        public Type heldType() {
            return JavaTypes.heldType(field.type());
        }
    }

    /// An expression that has an error; its diagnostic has been reported already.
    record ErrorExpression(SourceSpan span) implements Leaf {

        @Override
        public Type type() {
            return BuiltinType.ERROR;
        }
    }
}
