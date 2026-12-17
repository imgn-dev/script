package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/// Emits a method body with its pool of counted slots and its cleanup handler (milestone 5 design 5.4 rules 6 and
/// 7): the prologue sets every slot of the pool to `null`; the body follows; then the handler, which one
/// `java/lang/Exception` entry, added last to the exception table, covers from after the prologue to the end of the
/// body, releases every slot and rethrows. A trap leaving the method thus releases every counted reference it held,
/// and the counts stay exact; an `Error` leaves them dirty, for the next host entry to recount (design 8.6).
///
/// A body without counted locals has neither pool nor handler.
final class CleanupHandlerEmitter {

    private static final ClassDesc EXCEPTION = ClassDesc.of("java.lang.Exception");

    private CleanupHandlerEmitter() {}

    /// Emits `body`, whose code `emitter` emits, with the pool of its counted locals and the cleanup handler; the
    /// method's parameters are declared.
    static void emit(EmissionContext context, BoundBlock body, Runnable emitter) {
        emit(context, body, List.of(), emitter);
    }

    /// Emits `body`, whose code `emitter` emits, as [#emit(EmissionContext, BoundBlock, Runnable)] does, `owned`
    /// taking slots of the pool too: the counted parameters of a coroutine's resume method, which own what they
    /// hold (milestone 10 design 4.3). `emitter` declares them.
    static void emit(EmissionContext context, BoundBlock body, List<LocalVariable> owned, Runnable emitter) {
        var counted = new ArrayList<>(owned);
        counted.addAll(countedLocalsOf(new BoundStatement.BlockStatement(body)));
        emitWithPool(context, counted, emitter);
    }

    /// Emits `statements`, top-level statements of a module whose code `emitter` emits, with the pool of their
    /// counted locals and the handler. The initialiser of a module variable runs in a method of its own.
    static void emit(EmissionContext context, List<BoundStatement> statements, Runnable emitter) {
        var walked = new CountedLocals();
        for (var statement : statements) {
            if (!(statement instanceof BoundStatement.ModuleVariableDeclaration)) {
                walked.walker.walk(statement);
            }
        }
        emitWithPool(context, walked.locals, emitter);
    }

    /// Emits the value `value`, whose code `emitter` emits, with the pool of its counted locals and the handler.
    static void emit(EmissionContext context, BoundExpression value, Runnable emitter) {
        var walked = new CountedLocals();
        walked.walker.walk(value);
        emitWithPool(context, walked.locals, emitter);
    }

    private static void emitWithPool(EmissionContext context, List<LocalVariable> counted, Runnable emitter) {
        var slots = context.slots();
        slots.reservePool(counted);
        if (counted.isEmpty()) {
            emitter.run();
            return;
        }
        var code = context.code();
        for (var slot : slots.pool()) {
            code.aconst_null();
            code.astore(slot);
        }
        var start = code.newLabel();
        var end = code.newLabel();
        var handler = code.newLabel();
        code.labelBinding(start);
        emitter.run();
        code.labelBinding(end);
        code.labelBinding(handler);
        // Stack: the exception, which stays under each release.
        for (var slot : slots.pool()) {
            code.aload(slot);
            RuntimeReferences.invokeStatic(code, CollectionEmitter.releaseOf(slots.storageClassOf(slot)));
            code.pop();
        }
        code.athrow();
        code.exceptionCatch(start, end, handler, EXCEPTION);
    }

    /// Returns the counted locals of `statement`, in the order of their first mention.
    static List<LocalVariable> countedLocalsOf(BoundStatement statement) {
        var walked = new CountedLocals();
        walked.walker.walk(statement);
        return walked.locals;
    }

    /// Returns the pool slots that a `break` or `continue` of `loop` releases: those of the counted locals its
    /// condition, body or step declares, and of the owned values it assigns, which all live inside the loop.
    static List<Integer> slotsLeftBy(LocalSlots slots, BoundStatement.Looping loop) {
        var released = new ArrayList<Integer>();
        for (var local : countedLocalsLeftBy(loop)) {
            released.add(slots.slotOf(local));
        }
        return released;
    }

    /// Returns the counted locals that a `break` or `continue` of `loop` releases: those its condition, body or
    /// step declares, the counted bindings of its `match`es, and the owned values it assigns.
    static List<LocalVariable> countedLocalsLeftBy(BoundStatement.Looping loop) {
        var walked = new LoopLocals();
        walked.walker.walk(loop);
        return walked.locals;
    }

    /// Returns the counted scalars of the bindings of `match`'s arms, which retain what they bind (milestone 5
    /// design 1.7).
    private static List<LocalVariable> countedBindingsOf(BoundStatement.LoweredMatch match) {
        var counted = new ArrayList<LocalVariable>();
        for (var arm : match.arms()) {
            for (var binding : arm.bindings()) {
                for (var scalar : binding.scalars()) {
                    if (scalar.isCounted()) {
                        counted.add(scalar);
                    }
                }
            }
        }
        return counted;
    }

    /// Walks a loop and records the counted locals its code declares, the counted bindings of its `match`es, and
    /// the owned values it assigns.
    private static final class LoopLocals {

        private final List<LocalVariable> locals = new ArrayList<>();

        /// Only looked up, never iterated.
        private final Set<LocalVariable> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        private final BoundTreeWalker walker = new BoundTreeWalker(this::visit, LoopLocals::ignore);

        private void visit(BoundStatement statement) {
            if (statement instanceof BoundStatement.LoweredMatch match) {
                for (var binding : countedBindingsOf(match)) {
                    if (seen.add(binding)) {
                        locals.add(binding);
                    }
                }
            }
            var declared = switch (statement) {
                case BoundStatement.VariableDeclaration declaration -> declaration.variable();
                case BoundStatement.Assignment assignment
                when assignment.variable().kind() == LocalKind.OWNED -> assignment.variable();
                default -> null;
            };
            if (declared != null && declared.isCounted() && seen.add(declared)) {
                locals.add(declared);
            }
        }

        private static void ignore(BoundExpression expression) {
            // A read leaves its local's ownership where it is.
        }
    }

    /// Walks a lowered tree and records the counted locals it declares, assigns or reads, and the counted bindings
    /// of its `match`es.
    private static final class CountedLocals {

        private final List<LocalVariable> locals = new ArrayList<>();

        /// Only looked up, never iterated.
        private final Set<LocalVariable> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        private final BoundTreeWalker walker = new BoundTreeWalker(this::visit, this::visit);

        private void visit(BoundStatement statement) {
            if (statement instanceof BoundStatement.Store store) {
                add(store.variable());
            }
            if (statement instanceof BoundStatement.LoweredMatch match) {
                for (var binding : countedBindingsOf(match)) {
                    add(binding);
                }
            }
        }

        private void visit(BoundExpression expression) {
            if (expression instanceof BoundExpression.LocalRead read) {
                add(read.variable());
            }
        }

        private void add(LocalVariable variable) {
            if (variable.isCounted() && seen.add(variable)) {
                locals.add(variable);
            }
        }
    }
}
