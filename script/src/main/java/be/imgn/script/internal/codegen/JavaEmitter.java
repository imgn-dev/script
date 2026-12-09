package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MappingConstant;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Emits the uses of the members of declared Java classes (milestone 3 design 7.1 to 7.5): construction with `new`,
/// method calls with `invokevirtual`, `invokeinterface` or `invokestatic`, field reads with `getfield` or
/// `getstatic`, and field stores with `putfield` or `putstatic`, each naming the declared class that declares the
/// member as its owner.
///
/// After a result or field value of a type scripts see as another class (an undeclared class seen as its declared
/// supertype, or as an accessible opaque class) comes a `checkcast` to that class, so that neither the verifier nor
/// a stack map frame ever names the undeclared class (design 7.2). After a reference declared non-null comes the
/// null check of design 7.4. Each method and constructor call has its own exception-table entry, covering exactly
/// its invoke instruction and catching `Exception`, whose handler, emitted after the normal path and jumped over,
/// throws the trap `JavaBoundary.trap` returns (design 7.5); it is under the call's line, as is the call itself. The
/// handler of a call that maps exceptions to results, the scrutinee of an `if let`, first tests the exception
/// against the member's mapping, and resumes at the arm or after it when the exception is mapped.
final class JavaEmitter {

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    JavaEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Emits `new Type(arguments)`: the object is created, then its constructor called with the arguments, left to
    /// right. A constructor never returns `null`, so its result is not checked.
    void emitNew(BoundExpression.JavaNew construction) {
        emitHandler(invokeConstructor(construction));
    }

    /// Emits the construction of `new Type(arguments)` and returns the label of its handler, which the caller emits
    /// after the normal path.
    private Label invokeConstructor(BoundExpression.JavaNew construction) {
        var constructor = construction.constructor();
        var owner = ownerOf(constructor);
        var code = context.code();
        context.markLine(construction.span());
        // Stack: object (uninitialised), object (uninitialised).
        code.new_(owner).dup();
        emitAll(construction.arguments());
        // Stack: object (uninitialised), object (uninitialised), arguments.
        context.markLine(construction.span());
        var handler = invokeCovered(() -> code.invokespecial(owner, constructor.name(), constructor.descriptor()));
        // Stack: object.
        return handler;
    }

    /// Emits a call of a Java method: its receiver, if any, then its arguments, left to right, the invocation, and
    /// the adaptation of its result.
    void emitCall(BoundExpression.JavaCall call) {
        emitHandler(invokeMethod(call));
    }

    /// Emits the call of a Java method up to the adaptation of its result, and returns the label of its handler,
    /// which the caller emits after the normal path.
    private Label invokeMethod(BoundExpression.JavaCall call) {
        var method = call.method();
        var receiver = call.receiver();
        if (receiver != null) {
            expressions.emit(receiver);
        }
        emitAll(call.arguments());
        // Stack: receiver (unless static), arguments.
        context.markLine(call.nameSpan());
        var handler = invokeCovered(() -> invoke(method));
        // Stack: result, as the method's descriptor types it (nothing for a void method).
        adaptResult(method.result().descriptor(), call.valueType());
        // Stack: result, as the script types it.
        return handler;
    }

    /// Emits the test of an `if let` over a call that maps exceptions to results (milestone 3 design 7.5), which
    /// starts with an empty operand stack. The normal path stores the call's value in the `Ok` binding, or discards
    /// it. The handler tests the exception against the member's mapping: a mapped one is converted to the error
    /// (`E`: a cast to its declared class, or its message) and stored in the `Err` binding, or discarded; any other
    /// one traps. Each path ends with a jump, to `matched` for the outcome the arm tests and to `unmatched` for the
    /// other, with an empty operand stack and the variable the arm binds, whose slot the caller declared, stored.
    void emitResultTest(BoundCondition.ResultMatch match, Label matched, Label unmatched) {
        var code = context.code();
        var isOk = match.variant() == BoundCondition.ResultVariant.OK;
        var head = match.head();
        var handler = switch (head) {
            case BoundExpression.JavaCall call -> invokeMethod(call);
            case BoundExpression.JavaNew construction -> invokeConstructor(construction);
            default -> throw new IllegalStateException("not a mapped call: " + head);
        };
        // Stack: the call's value, as the script types it (nothing for a void method).
        storeValue(((ResultType) head.type()).valueType(), isOk ? match.binding() : null);
        // Stack: empty.
        code.goto_(isOk ? matched : unmatched);
        code.labelBinding(handler);
        var trap = code.newLabel();
        // Stack: exception.
        emitMappingTest(match.mapping(), trap);
        // Stack: the mapped exception.
        storeError(isOk ? null : match.binding(), trap);
        // Stack: empty.
        code.goto_(isOk ? unmatched : matched);
        code.labelBinding(trap);
        // Stack: exception -> trap.
        RuntimeReferences.invokeStatic(code, CompilerRuntime.JAVA_BOUNDARY_TRAP);
        code.athrow();
    }

    /// Tests the exception on the stack against the exception mapping of the member `constant` names, and jumps to
    /// `trap`, the exception still on the stack, when it is not mapped.
    private void emitMappingTest(MappingConstant constant, Label trap) {
        var code = context.code();
        var member = constant.member();
        var request = new LinkageRequest.ExceptionMapping(constant.seenThrough(), member.name(), member.descriptor());
        // Stack: exception -> exception, exception.
        code.dup();
        // Stack: exception, exception, mapping.
        RuntimeReferences.loadExceptionMapping(context, request, constant.name());
        // Stack: exception, mapping, exception.
        code.swap();
        // Stack: exception, mapping, exception -> exception, matches.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.EXCEPTION_MAPPING_MATCHES);
        // Stack: exception, matches -> exception.
        code.ifeq(trap);
    }

    /// Stores the value of type `type` on the stack in `binding`, or discards it if `binding` is `null`.
    private void storeValue(Type type, @Nullable LocalVariable binding) {
        var code = context.code();
        var typeKind = JvmTypes.typeKindOf(type);
        if (binding != null) {
            // Stack: value -> empty.
            code.storeLocal(typeKind, context.slots().slotOf(binding));
        } else if (typeKind != TypeKind.VOID) {
            // Stack: value -> empty.
            code.pop();
        }
    }

    /// Converts the mapped exception on the stack to the error `binding` holds and stores it there: a cast to the
    /// declared exception class, or the exception's message (design 6.2); discards it if `binding` is `null`.
    /// Reading the message runs the host's `getMessage()`, so what it throws goes to `trap`, the call's trap
    /// sequence, like any other Java exception reaching script code.
    private void storeError(@Nullable LocalVariable binding, Label trap) {
        var code = context.code();
        if (binding == null) {
            // Stack: exception -> empty.
            code.pop();
            return;
        }
        var errorType = binding.type();
        if (errorType == BuiltinType.STRING) {
            var start = code.newBoundLabel();
            // Stack: exception -> message.
            RuntimeReferences.invokeStatic(code, CompilerRuntime.JAVA_BOUNDARY_MESSAGE_OF);
            code.exceptionCatch(start, code.newBoundLabel(), trap, CompilerRuntime.EXCEPTION);
        } else {
            // Stack: exception -> error, of the declared exception class.
            code.checkcast(JvmTypes.descriptorOf(errorType));
        }
        // Stack: error -> empty.
        code.astore(context.slots().slotOf(binding));
    }

    /// Emits the read of a Java field: its receiver, if any, the field instruction, and the adaptation of its value.
    /// A field read cannot throw an exception, so it has no handler (design 6.1).
    void emitFieldRead(BoundExpression.JavaFieldRead read) {
        var field = read.field();
        var owner = ownerOf(field);
        var receiver = read.receiver();
        var code = context.code();
        if (receiver != null) {
            expressions.emit(receiver);
        }
        context.markLine(read.span());
        if (field.isStatic()) {
            code.getstatic(owner, field.name(), field.descriptor());
        } else {
            // Stack: receiver -> value.
            code.getfield(owner, field.name(), field.descriptor());
        }
        adaptResult(field.descriptor(), read.type());
    }

    /// Emits the store of a value in a Java field (design 4.1): its receiver, if any, then the value, and the field
    /// instruction. The value is already of a class the field's type accepts (design 2.4), so it needs no cast. A
    /// field store cannot throw an exception, so it has no handler.
    void emitFieldStore(BoundStatement.JavaFieldStore store) {
        if (!(store instanceof BoundStatement.JavaFieldAssignment assignment)) {
            throw new IllegalStateException("code generation reached a statement lowering removes: " + store);
        }
        var field = assignment.field();
        var owner = ownerOf(field);
        var receiver = assignment.receiver();
        var code = context.code();
        if (receiver != null) {
            expressions.emit(receiver);
        }
        expressions.emit(assignment.value());
        if (field.isStatic()) {
            // Stack: value -> empty.
            code.putstatic(owner, field.name(), field.descriptor());
        } else {
            // Stack: receiver, value -> empty.
            code.putfield(owner, field.name(), field.descriptor());
        }
    }

    /// Emits a value widened for a Java parameter or field (design 7.6): `i2l`, `i2f`, `i2d` or `f2d`, or nothing
    /// between the types the JVM holds as an `int` (`short`, `byte` and `char` to `int`, `byte` to `short`).
    void emitWidening(BoundExpression.JavaWidening widening) {
        expressions.emit(widening.operand());
        var operandKind = JvmTypes.typeKindOf(widening.operand().type()).asLoadable();
        var widenedKind = JvmTypes.typeKindOf(widening.type()).asLoadable();
        if (operandKind != widenedKind) {
            // Stack: value -> value, widened.
            context.code().conversion(operandKind, widenedKind);
        }
    }

    /// Emits the invocation of `method`, with its receiver and arguments on the stack.
    private void invoke(JavaMethod method) {
        var code = context.code();
        var owner = ownerOf(method);
        var isInterface = method.ownerIsInterface();
        if (method.isStatic()) {
            code.invokestatic(owner, method.name(), method.descriptor(), isInterface);
        } else if (isInterface) {
            code.invokeinterface(owner, method.name(), method.descriptor());
        } else {
            code.invokevirtual(owner, method.name(), method.descriptor());
        }
    }

    /// Emits the invoke instruction `invoke` covered by an exception-table entry of its own, catching `Exception`;
    /// returns the label of its handler, which [#emitHandler(Label)] emits once the normal path is complete.
    private Label invokeCovered(Runnable invoke) {
        var code = context.code();
        var handler = code.newLabel();
        var start = code.newBoundLabel();
        invoke.run();
        var end = code.newBoundLabel();
        code.exceptionCatch(start, end, handler, CompilerRuntime.EXCEPTION);
        return handler;
    }

    /// Emits the jump over the handler, then the handler: it throws the trap of the exception the call threw. The
    /// handler follows the call's code with no line entry in between, so it is under the call's line, and the trap
    /// it creates reports that line.
    private void emitHandler(Label handler) {
        var code = context.code();
        var done = code.newLabel();
        code.goto_(done);
        code.labelBinding(handler);
        // Stack: exception -> trap.
        RuntimeReferences.invokeStatic(code, CompilerRuntime.JAVA_BOUNDARY_TRAP);
        code.athrow();
        code.labelBinding(done);
    }

    /// Adapts a value Java gave back, typed `javaType` by the member's descriptor, to its script type `scriptType`:
    /// a `checkcast` when the script sees it as another class (design 7.2), then a null check when the script type
    /// is a reference type that is not nullable (design 7.4).
    private void adaptResult(ClassDesc javaType, Type scriptType) {
        if (JvmTypes.typeKindOf(scriptType) != TypeKind.REFERENCE) {
            return;
        }
        var code = context.code();
        var castClass = castClassOf(javaType, scriptType);
        if (castClass != null) {
            // Stack: value, of the member's type -> value, of the class the script sees.
            code.checkcast(castClass);
        }
        if (!(scriptType instanceof NullableType)) {
            // Stack: value, value -> value.
            code.dup();
            RuntimeReferences.invokeStatic(code, CompilerRuntime.JAVA_BOUNDARY_CHECK_RETURNED);
        }
    }

    private void emitAll(List<BoundExpression> expressionsToEmit) {
        for (var expression : expressionsToEmit) {
            expressions.emit(expression);
        }
    }

    /// Returns the owner of the reference to `member`: the declared class that declares it (design 7.1).
    static ClassDesc ownerOf(JavaMember member) {
        return member.declaringClass().javaClass().describeConstable().orElseThrow();
    }

    /// Returns the class a value of a Java member typed `javaType` by the member's descriptor is cast to for its
    /// script type `scriptType`, or `null` if it needs no cast: it is not a reference, or the script sees it as
    /// the class the descriptor names.
    static @Nullable ClassDesc castClassOf(ClassDesc javaType, Type scriptType) {
        if (JvmTypes.typeKindOf(scriptType) != TypeKind.REFERENCE) {
            return null;
        }
        var scriptClass = JvmTypes.descriptorOf(scriptType);
        return scriptClass.equals(javaType) ? null : scriptClass;
    }
}
