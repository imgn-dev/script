package be.imgn.script.internal.save;

import be.imgn.script.HostColumn;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// What matching a save to the current code and building its state need of the restoring VM and its engine
/// (milestone 7 plan refinement 3): the function slots the saved values bind to, created unlinked, one per
/// identity, for the installation that follows to link; the VM-wide shapes and empty constants of storages; and
/// the declared events, codecs, Java types, host variables and host arrays. The runtime implements it, so that
/// nothing package-private of the runtime becomes public. Used on the VM's thread, while nothing in the VM
/// changes.
public interface SlotProvider {

    /// Returns the immortal value of the function `identity` of a restoring module that has no captures: a
    /// named function, a lambda that captures nothing, or a declared handler; the same value at every call.
    FunctionValue constantValue(FunctionIdentity identity);

    /// Returns the slot of the lambda `identity` of a restoring module, whose values have captures laid out as
    /// `shape` says; the same slot at every call.
    FunctionSlot lambdaSlot(FunctionIdentity identity, CaptureShape shape);

    /// Returns the type of the function the VM defines at the global path `path`, a host function or one a
    /// module published, or `null` if it defines none there.
    @Nullable
    FunctionType globalFunctionType(String path);

    /// Returns the VM's value of the function at the global path `path` (milestone 6 design 1.4), which a
    /// restoring module publishes or the VM defines; the same value at every call.
    FunctionValue pathValue(String path);

    /// Returns a value of the unavailable slot of the identity and type of `chain`'s first function (milestone 7
    /// design B5), whose calls trap with `function unavailable` naming its module; the same slot at every call.
    /// The VM keeps the descriptions of `chain`, the function then its enclosing functions, innermost first,
    /// which a later save writes again for the slot's values.
    FunctionValue unavailableValue(List<SavedFunction> chain);

    /// Returns whether the engine declares an engine struct named `name` whose record has no components: the
    /// only struct a save may hold without fields (V4, R2-S1).
    boolean isFieldlessEngineStruct(String name);

    /// Returns the types of the structs the engine declares, in declaration order: types of the current code
    /// whether or not a restoring module mentions them.
    List<Type> engineStructTypes();

    /// Returns the VM-wide shape of the storages whose shape descriptor is `descriptor`.
    ColumnShape shape(String descriptor);

    /// Returns the VM-wide immortal empty storage of the shape descriptor `descriptor`, an empty constant: a
    /// map's if the descriptor is a map's, a list's otherwise.
    Storage emptyStorage(String descriptor);

    /// Returns the parameter types of the event `path` the engine declares, or `null` if it declares none.
    @Nullable
    List<Type> eventParameterTypes(String path);

    /// Returns a new active subscription to the event `path`, which the engine declares, holding `handler`,
    /// owned by the module `owner` in its installation `installation`, at position `sequence` among its
    /// subscriptions: not listed in the event's registry until the restore attaches it.
    Subscription subscription(String path, FunctionValue handler, String owner, long installation, long sequence);

    /// Returns the resume slot of the restoring coroutine function `identity`, whose frames have the shape `frame`
    /// (milestone 10 design 6.4).
    FunctionSlot coroutineSlot(FunctionIdentity identity, CaptureShape frame);

    /// Returns the index the restoring module `name` has in the VM.
    int moduleIndex(String name);

    /// Returns a coroutine of the function whose resume slot is `slot`, started by the module of index
    /// `startingModule`, with a result of `resultInts`, `resultFloats`, `resultLongs` and `resultReferences`
    /// scalars, which keeps its result if `keepsResult`: not started, the restore setting its state.
    CoroutineFrame restoredCoroutine(
            FunctionSlot slot,
            int startingModule,
            int resultInts,
            int resultFloats,
            int resultLongs,
            int resultReferences,
            boolean keepsResult);

    /// Returns the handle of a coroutine that ended, finished if `finished`, else cancelled, which keeps no frame.
    CoroutineHandle endedCoroutine(boolean finished);

    /// Returns what the VM defines at the global path `path`, as a saved host variable sees it.
    HostVariable hostVariable(String path);

    /// Returns the engine's codecs.
    CodecTable codecs();

    /// Returns the type of the Java class the engine declares under the script name `scriptName`, or `null` if
    /// it declares none.
    @Nullable
    Type declaredClassType(String scriptName);

    /// Returns the type of the opaque class whose binary name is `binaryName` among the classes the engine's
    /// declarations reach, or `null` if there is none. No class is loaded by name (V6).
    @Nullable
    Type opaqueType(String binaryName);

    /// Returns the host array the engine declares under `name`, or `null` if it declares none.
    @Nullable
    HostArray hostArray(String name);

    /// What the VM defines at a saved host variable's path.
    ///
    /// @param status whether it is a writable variable, and of what type
    /// @param type its type; `null` if it is not a variable or a constant
    record HostVariable(Status status, @Nullable Type type) {

        /// What the VM defines at a path.
        public enum Status {
            /// Nothing, or something that is not a variable or a constant.
            MISSING,
            /// A read-only variable.
            READ_ONLY,
            /// A constant.
            CONSTANT,
            /// A writable variable of a type that is not a script-value type (design 3.1, R2-S9).
            JAVA_TYPED,
            /// A writable variable of a script-value type.
            WRITABLE
        }
    }

    /// A host array the engine declares.
    ///
    /// @param elementType the type of its elements
    /// @param columns its columns, in layout order
    /// @param saved whether the engine opts it into saves (K8)
    /// @param boundLength how many elements the arrays the host bound hold, 0 if it bound none
    record HostArray(Type elementType, List<HostColumn> columns, boolean saved, int boundLength) {

        public HostArray {
            columns = List.copyOf(columns);
        }
    }
}
