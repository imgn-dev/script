package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.java.JavaValueType;
import be.imgn.script.internal.layout.Layout;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MappingConstant;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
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
/// handler of a call that maps exceptions to results first tests the exception against the member's mapping, and
/// when it is mapped, materialises the `Result` as the normal path does (milestone 4 design 7.8).
///
/// A value of a record declared or mapped as a struct stays the record object, checked for `null` in a non-null
/// position, which lowering stores in a hidden local; the reads of its components are Java calls of their own, each
/// with its handler (milestone 4 design 8.2). A record that goes to Java is built by its canonical constructor, a
/// Java call with its handler too.
///
/// A member of a type the host opened through a lookup, or one whose signature names such a type, and the canonical
/// constructor and accessors of such a record, go through the `invokedynamic` of a host member instead
/// ([HostMemberEmitter]), under the same handler: no `new` before a constructor, and a result typed as its carrier.
final class JavaEmitter {

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    JavaEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Emits `new Type(arguments)`: the object is created, then its constructor called with the arguments, left
    /// to right. A constructor never returns `null`, so its result is not checked. A constructor that maps
    /// exceptions to results is emitted by [#emitMaterialised(BoundStatement.MaterialisedCall)].
    void emitNew(BoundExpression.JavaNew construction) {
        requireUnmapped(construction.mapping(), construction);
        emitHandler(invokeConstructor(construction));
    }

    /// Emits the construction of `new Type(arguments)` and returns the label of its handler, which the caller emits
    /// after the normal path.
    private Label invokeConstructor(BoundExpression.JavaNew construction) {
        var constructor = construction.constructor();
        var owner = ownerOf(constructor);
        var code = context.code();
        context.markLine(construction.span());
        if (HostLookups.isHostMember(constructor)) {
            emitAll(construction.arguments());
            context.markLine(construction.span());
            // Stack: arguments -> object.
            return invokeCovered(() -> HostMemberEmitter.invoke(code, constructor));
        }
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
    /// the adaptation of its result. A method that maps exceptions to results is emitted by
    /// [#emitMaterialised(BoundStatement.MaterialisedCall)].
    void emitCall(BoundExpression.JavaCall call) {
        requireUnmapped(call.mapping(), call);
        emitHandler(invokeMethod(call));
    }

    private static void requireUnmapped(@Nullable MappingConstant mapping, BoundExpression call) {
        if (mapping != null) {
            throw new IllegalStateException("a mapped call that lowering did not materialise: " + call);
        }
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
        adaptResult(resultDescriptorOf(method, method.result()), call.heldValueType());
        // Stack: result, as the script types it, or the record object of a record declared or mapped as a struct.
        return handler;
    }

    /// Emits a call that maps exceptions to results, its `Result` materialised into the hidden locals `targets`
    /// of `materialised`, in the layout of the call's type (milestone 4 design 7.8), on an empty operand stack.
    /// The normal path stores the call's value in the slot of `Ok`, if it has one; the handler tests the
    /// exception against the member's mapping, converts a mapped one to the error (`E`: a cast to its declared
    /// class, or its message; `null` when nothing reads it) and stores it in the slot of `Err`, and traps any
    /// other one. Each path then stores the neutral value of every other slot and its tag, and both join after
    /// the trap. Only the invoke instruction is covered: what checks the value is on the normal path, where an
    /// exception traps.
    void emitMaterialised(BoundStatement.MaterialisedCall materialised) {
        var code = context.code();
        var targets = materialised.targets();
        for (var target : targets) {
            context.slots().declare(target);
        }
        var call = materialised.call();
        var handler = switch (call) {
            case BoundExpression.JavaCall javaCall -> invokeMethod(javaCall);
            case BoundExpression.JavaNew construction -> invokeConstructor(construction);
            default -> throw new IllegalStateException("not a mapped call: " + call);
        };
        var layout = context.descriptors().layouts().layoutOf(materialised.heldType());
        var join = code.newLabel();
        // Stack: the call's value, as the script types it (nothing for a void method).
        storeOutcome(layout, BuiltinVariants.OK_TAG, targets);
        // Stack: empty.
        code.goto_(join);
        code.labelBinding(handler);
        var trap = code.newLabel();
        // Stack: exception.
        emitMappingTest(materialised.mapping(), trap);
        // Stack: the mapped exception.
        if (materialised.errorRead()) {
            convertError(((ResultType) call.type()).errorType(), trap);
        } else {
            // Stack: exception -> null, the neutral value of the unread error.
            code.pop();
            code.aconst_null();
        }
        // Stack: error.
        storeOutcome(layout, BuiltinVariants.ERR_TAG, targets);
        // Stack: empty.
        code.goto_(join);
        code.labelBinding(trap);
        // Stack: exception -> trap.
        RuntimeReferences.invokeStatic(code, CompilerRuntime.JAVA_BOUNDARY_TRAP);
        code.athrow();
        code.labelBinding(join);
    }

    /// Stores the outcome of tag `tag` of a `Result` whose layout is `layout` into `targets`, its scalar locals:
    /// the value on the stack, if the variant has one, into the variant's slot, then the neutral value (`0`,
    /// `0.0f` or `null`) of every other slot but the tag, then the tag.
    private void storeOutcome(Layout layout, int tag, List<LocalVariable> targets) {
        var code = context.code();
        var variantSlots = layout.variants().get(tag).slots();
        if (variantSlots.size() > 1) {
            throw new IllegalStateException("a mapped call's outcome has more than one scalar: " + layout.type());
        }
        if (!variantSlots.isEmpty()) {
            // Stack: value -> empty.
            storeLocal(targets.get(variantSlots.getFirst()));
        }
        for (var slot = 1; slot < targets.size(); slot++) {
            if (!variantSlots.contains(slot)) {
                pushNeutral(layout.scalars().get(slot).kind());
                storeLocal(targets.get(slot));
            }
        }
        code.loadConstant(tag);
        storeLocal(targets.getFirst());
    }

    /// Pushes the neutral value of a scalar of kind `kind`, which a slot no variant uses holds (design 7.1).
    private void pushNeutral(ScalarKind kind) {
        // loadConstant emits iconst_0, fconst_0 and aconst_null for these.
        ConstantDesc neutral = switch (kind) {
            case INT -> 0;
            case FLOAT -> 0.0f;
            case LONG -> 0L;
            case REFERENCE -> null;
        };
        context.code().loadConstant(neutral);
    }

    private void storeLocal(LocalVariable local) {
        context.code()
                .storeLocal(JvmTypes.typeKindOf(local.type()), context.slots().slotOf(local));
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

    /// Converts the mapped exception on the stack to the error of type `errorType`: a cast to the declared
    /// exception class, or the exception's message (milestone 3 design 6.2). Reading the message runs the host's
    /// `getMessage()`, so what it throws goes to `trap`, the call's trap sequence, like any other Java exception
    /// reaching script code.
    private void convertError(Type errorType, Label trap) {
        var code = context.code();
        if (errorType == BuiltinType.STRING) {
            var start = code.newBoundLabel();
            // Stack: exception -> message.
            RuntimeReferences.invokeStatic(code, CompilerRuntime.JAVA_BOUNDARY_MESSAGE_OF);
            code.exceptionCatch(start, code.newBoundLabel(), trap, CompilerRuntime.EXCEPTION);
        } else {
            // Stack: exception -> error, of the declared exception class.
            code.checkcast(JvmTypes.descriptorOf(errorType));
        }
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
        if (HostLookups.isHostMember(field)) {
            // Stack: receiver, if any -> value.
            HostMemberEmitter.access(code, field, false);
        } else if (field.isStatic()) {
            code.getstatic(owner, field.name(), field.descriptor());
        } else {
            // Stack: receiver -> value.
            code.getfield(owner, field.name(), field.descriptor());
        }
        adaptResult(resultDescriptorOf(field, field.type()), read.heldType());
    }

    /// Emits the read of a component of a record that Java gave scripts (milestone 4 design 8.2): the record object
    /// from its hidden local, then the `invokevirtual` of the accessor, covered by a handler of its own, as
    /// any Java call, and under the line of the script's call or field read. A value of a non-null reference type,
    /// a nested record included, is then checked for `null`.
    void emitRecordAccessor(BoundExpression.RecordAccessor accessor) {
        var component = accessor.component();
        var code = context.code();
        var owner = component.getDeclaringRecord().describeConstable().orElseThrow();
        var componentType = component.getType().describeConstable().orElseThrow();
        // Stack: record.
        code.aload(context.slots().slotOf(accessor.record()));
        context.markLine(accessor.span());
        var handler = HostLookups.isHostRecord(component.getDeclaringRecord())
                ? invokeCovered(() -> HostMemberEmitter.readComponent(code, component))
                : invokeCovered(() -> code.invokevirtual(owner, component.getName(), MethodTypeDesc.of(componentType)));
        // Stack: component, as the accessor's descriptor types it, its carrier through a handle.
        adaptResult(JvmTypes.describe(HostLookups.carrierOf(component.getType())), accessor.type());
        emitHandler(handler);
    }

    /// Emits the construction of a record that scripts give Java (milestone 4 design 8.2): `new R; dup`, its
    /// components, each a literal or a read of a local, then the `invokespecial` of its canonical constructor,
    /// covered by a handler of its own, as any Java call, and under the line of the script's call or field write.
    /// A constructor never returns `null`, so the record is not checked.
    void emitRecordConstruction(BoundExpression.RecordConstruction construction) {
        var recordClass = construction.recordClass();
        var owner = recordClass.describeConstable().orElseThrow();
        var code = context.code();
        context.markLine(construction.span());
        if (HostLookups.isHostRecord(recordClass)) {
            emitAll(construction.components());
            // Stack: components -> record.
            emitHandler(invokeCovered(() -> HostMemberEmitter.construct(code, recordClass)));
            return;
        }
        // Stack: record (uninitialised), record (uninitialised).
        code.new_(owner).dup();
        emitAll(construction.components());
        // Stack: record (uninitialised), record (uninitialised), components.
        var descriptor = canonicalConstructorDescriptor(recordClass);
        var handler = invokeCovered(() -> code.invokespecial(owner, ConstantDescs.INIT_NAME, descriptor));
        // Stack: record.
        emitHandler(handler);
    }

    /// Returns the descriptor of the canonical constructor of `recordClass`: its component types, in order.
    static MethodTypeDesc canonicalConstructorDescriptor(Class<?> recordClass) {
        var parameters = new ArrayList<ClassDesc>();
        for (var component : recordClass.getRecordComponents()) {
            parameters.add(component.getType().describeConstable().orElseThrow());
        }
        return MethodTypeDesc.of(ConstantDescs.CD_void, parameters);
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
        if (HostLookups.isHostMember(field)) {
            // Stack: receiver, if any, value -> empty.
            HostMemberEmitter.access(code, field, true);
        } else if (field.isStatic()) {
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

    /// Emits the conversion of a function value to the host functional interface Java expects (milestone 6 design
    /// 5.2): the value, then the VM's converter to the interface, a linkage entry, whose `toJava` freezes the
    /// value and gives the interface's proxy over it, cast to the interface.
    void emitCallback(BoundExpression.JavaCallback callback) {
        var code = context.code();
        expressions.emit(callback.function());
        var target = callback.type().declaredClass();
        // Stack: value, converter -> converter, value.
        RuntimeReferences.loadJavaAdapter(context, new LinkageRequest.JavaAdapter(target));
        code.swap();
        context.markLine(callback.span());
        // Stack: proxy, as an Object.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.JAVA_ADAPTER_TO_JAVA);
        code.checkcast(JvmTypes.describe(HostLookups.carrierOf(target.javaClass())));
    }

    /// Emits the invocation of `method`, with its receiver and arguments on the stack.
    private void invoke(JavaMethod method) {
        var code = context.code();
        var owner = ownerOf(method);
        var isInterface = method.ownerIsInterface();
        if (HostLookups.isHostMember(method)) {
            HostMemberEmitter.invoke(code, method);
        } else if (method.isStatic()) {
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

    /// Returns the class a reference to `member` types its result or value `type` as: its descriptor's, or the
    /// carrier of a host member's ([HostLookups#carrierOf(Class)]), whose handle returns that.
    private static ClassDesc resultDescriptorOf(JavaMember member, JavaValueType type) {
        return HostLookups.isHostMember(member)
                ? JvmTypes.describe(HostLookups.carrierOf(type.javaClass()))
                : type.descriptor();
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
