package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.semantics.CaptureShape;
import java.lang.invoke.MethodHandles;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The function slots of a unit (milestone 6 design 2.1, 2.2, F3): one per installation for each function of
/// the module the unit takes as a value and each of its lambdas, keyed by the function's identity. The linkage
/// entry of a named function or of a lambda that captures nothing is the slot's immortal value, the
/// installation's constant; that of a lambda that captures is the slot itself, from which generated code
/// creates values.
/// A coroutine function's resume slot (milestone 10 design 4.1) is an entry too, the slot itself, from which its
/// start method creates coroutines.
///
/// A slot is created with the unit's linkage, before the unit's class exists, and linked once the unit is
/// defined, before any of its code runs. Its target is looked up through the module class ([ModuleLinks]): a
/// named function's method with the `FunctionValue` parameter dropped (`MethodHandles.dropArguments`), so that a
/// call through the value runs the method itself, which writes the return registers as a direct call does
/// (design 2.3); a lambda's method as it is, since it takes the value first and reads its captures from it.
///
/// A function or lambda constant of another module, which an import or an imported constant names (design 6.6),
/// is that module's installation's: the unit neither creates, links nor retires it.
final class FunctionConstants {

    private FunctionConstants() {}

    /// Returns whether `request` is the request of a function slot of the module `moduleName`: of one of its
    /// functions or lambdas, never of another module's.
    static boolean isOwn(String moduleName, LinkageRequest request) {
        return switch (request) {
            case LinkageRequest.FunctionConstant function -> function.module().equals(moduleName);
            case LinkageRequest.LambdaConstant lambda ->
                lambda.identity().module().equals(moduleName);
            case LinkageRequest.DeclaredHandler handler ->
                handler.identity().module().equals(moduleName);
            case LinkageRequest.FunctionSlotEntry _ -> true;
            case LinkageRequest.CoroutineSlot _ -> true;
            default -> false;
        };
    }

    /// Returns the entry of `request`, a function slot's request of the unit whose module's links are `links`,
    /// whose slot is not linked yet: the immortal value of a named function or of a lambda that captures
    /// nothing, or the slot of a lambda that captures.
    static Object create(ModuleLinks links, LinkageRequest request) {
        return switch (request) {
            case LinkageRequest.FunctionConstant _, LinkageRequest.LambdaConstant _, LinkageRequest.DeclaredHandler _ ->
                links.ownValue(ModuleLinks.identityOf(request));
            case LinkageRequest.FunctionSlotEntry slot -> links.lambdaSlot(slot.identity(), layoutOf(slot.captures()));
            case LinkageRequest.CoroutineSlot slot -> links.coroutineSlot(slot.identity(), layoutOf(slot.frame()));
            default -> throw new IllegalArgumentException("not the request of a function slot: " + request);
        };
    }

    /// Returns the runtime capture layout of a lambda whose captures lowering laid out as `shape`.
    static CaptureLayout layoutOf(CaptureShape shape) {
        var counted = new int[shape.countedReferences().size()];
        for (var index = 0; index < counted.length; index++) {
            counted[index] = shape.countedReferences().get(index);
        }
        return new CaptureLayout(
                shape.intNames(), shape.floatNames(), shape.longNames(), shape.referenceNames(), counted);
    }

    /// Records `loader`, which defines the unit's classes, in `links`, then links the slot of each function
    /// constant, lambda constant and lambda slot of the module among `requests`, whose resolved entries
    /// `linkageTable` holds, to its method.
    ///
    /// @throws IllegalStateException if a method cannot be found, which a unit the compiler generated never
    ///     causes
    static void link(
            ScriptClassLoader loader, ModuleLinks links, List<LinkageRequest> requests, List<Object> linkageTable) {
        links.define(loader);
        for (var index = 0; index < requests.size(); index++) {
            var request = requests.get(index);
            var slot = slotOf(links.moduleName(), request, linkageTable.get(index));
            if (slot == null) {
                continue;
            }
            links.targetOf(request).link(slot);
        }
    }

    /// Returns a lookup with private access to the module class, whose methods are private unless exported.
    static MethodHandles.Lookup moduleLookup(ScriptClassLoader loader, String moduleName) {
        try {
            // Initialised now, which runs nothing since a module class has no static initialiser, so that the handles
            // of its methods carry no initialisation barrier, which their first call would replace by allocating.
            var moduleClass = Class.forName(ModuleClassEmitter.classNameOf(moduleName), true, loader);
            return MethodHandles.privateLookupIn(moduleClass, MethodHandles.lookup());
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated module class is not loadable: " + moduleName, exception);
        }
    }

    /// Retires the slot of each function constant, lambda constant and lambda slot of the module among
    /// `requests`, whose resolved and linked entries `linkageTable` holds, for the installation of the module
    /// `moduleName` that failed (design 2.5 rule 1): a value of one of them that the initialiser stored where it
    /// outlives the installation, in a global, a host array, a Java object, behind a Java proxy or in a variable
    /// of a module it imports, then traps with `function unavailable` when it is called, naming the module. The
    /// slots of the modules it imports are theirs, and stay.
    static void retire(String moduleName, List<LinkageRequest> requests, List<Object> linkageTable) {
        for (var index = 0; index < requests.size(); index++) {
            var slot = slotOf(moduleName, requests.get(index), linkageTable.get(index));
            if (slot != null) {
                slot.retire(moduleName);
            }
        }
    }

    /// Returns the slots of the function constants, lambda constants and lambda slots of the module `moduleName`
    /// among `requests`, whose resolved entries `linkageTable` holds: those of its installation, which failed,
    /// whose registry entries are cancelled (design 2.5 rule 3). An identity set, looked up only.
    static Set<FunctionSlot> slotsOf(String moduleName, List<LinkageRequest> requests, List<Object> linkageTable) {
        Set<FunctionSlot> slots = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var index = 0; index < requests.size(); index++) {
            var slot = slotOf(moduleName, requests.get(index), linkageTable.get(index));
            if (slot != null) {
                slots.add(slot);
            }
        }
        return slots;
    }

    /// Returns the slot that `entry`, the resolved entry of `request`, holds or is, if `request` is one of a
    /// function slot of the module `moduleName`; `null` for any other request.
    private static @Nullable FunctionSlot slotOf(String moduleName, LinkageRequest request, Object entry) {
        if (!isOwn(moduleName, request)) {
            return null;
        }
        return switch (request) {
            case LinkageRequest.FunctionConstant _, LinkageRequest.LambdaConstant _, LinkageRequest.DeclaredHandler _ ->
                ((FunctionValue) entry).slot();
            case LinkageRequest.FunctionSlotEntry _, LinkageRequest.CoroutineSlot _ -> (FunctionSlot) entry;
            default -> null;
        };
    }
}
