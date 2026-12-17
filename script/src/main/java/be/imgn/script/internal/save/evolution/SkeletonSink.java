package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SaveSink;
import be.imgn.script.internal.save.SavedCoroutineEntry;
import be.imgn.script.internal.save.SavedHostVariable;
import be.imgn.script.internal.save.SavedModule;
import be.imgn.script.internal.save.SavedSchema;
import be.imgn.script.internal.save.SavedType;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The sink of the first decoding of a save being matched (milestone 7 design 9): records its [SaveSkeleton],
/// the references each holder's values make and where, and nothing of the scalar values but a map's keys, whose
/// texts paths name map values by.
final class SkeletonSink extends SequenceFrames<Object> implements SaveSink {

    private static final int FUNCTION_FLAGS = (1 << SaveFormat.REFERENCE_FLAG_BITS) - 1;
    private static final String HANDLER = "handler";

    private SavedSchema schema = new SavedSchema(List.of(), List.of(), List.of(), List.of(), List.of());
    private List<SavedModule> modules = List.of();
    private List<SavedHostVariable> hostVariables = List.of();
    private final SaveSkeleton.Parts parts = new SaveSkeleton.Parts(
            new ArrayList<>(),
            new ArrayList<>(),
            new ArrayList<>(),
            new ArrayList<>(),
            new ArrayList<>(),
            new ArrayList<>());
    private long generator;
    private double clock;
    private long tick;
    private boolean[] @Nullable [] usedVariants = new boolean[0][];
    private @Nullable SaveSkeleton skeleton;

    /// The references of the holder whose values are being read.
    private References current = new References();

    /// The object whose sequences are being read; `null` for a root.
    private SaveSkeleton.@Nullable SavedObject object;

    /// Whether the next top sequence is a map's keys, and whether the one open is.
    private boolean keysNext;

    private boolean inKeys;

    /// The function of the function value whose captures are being read, and its next capture.
    private int capturesOf = -1;

    private int nextCapture;

    /// The host array being read.
    private @Nullable String hostArrayName;

    private int hostArrayLength;
    private List<SaveSkeleton.HostColumn> hostColumns = new ArrayList<>();

    /// Returns the skeleton, once the decoding ended.
    SaveSkeleton skeleton() {
        return Objects.requireNonNull(skeleton, "the decoding has not ended");
    }

    @Override
    public void schema(SavedSchema savedSchema) {
        schema = savedSchema;
        usedVariants = new boolean[savedSchema.types().size()][];
        useSchema(savedSchema);
    }

    @Override
    public void modules(List<SavedModule> savedModules) {
        modules = savedModules;
    }

    @Override
    public void hostVariables(List<SavedHostVariable> savedHostVariables) {
        hostVariables = savedHostVariables;
    }

    @Override
    public void codecValue(int index, int codec, byte[] block) {
        parts.javaEntries().add(new SaveSkeleton.JavaEntry(true, codec, ""));
    }

    @Override
    public void enumConstant(int index, int enumClass, String name) {
        parts.javaEntries().add(new SaveSkeleton.JavaEntry(false, enumClass, name));
    }

    @Override
    public void identityValue(int index, Object object) {
        parts.javaEntries().add(new SaveSkeleton.JavaEntry(false, -1, ""));
    }

    @Override
    public void subscriptionIdentity(int index, Subscription subscription) {
        // Known to the building sink, which pairs it with its rebuilt handler.
    }

    @Override
    public void beginList(int index, int type, boolean immortal, int length) {
        beginObject(SaveSkeleton.SavedObject.collection(SaveFormat.OBJECT_LIST, type, immortal, length));
        nextTop(consecutive(length), null);
    }

    @Override
    public void beginMap(int index, int type, boolean immortal, int count) {
        beginObject(SaveSkeleton.SavedObject.collection(SaveFormat.OBJECT_MAP, type, immortal, count));
        keysNext = true;
        nextTop(consecutive(count), null);
    }

    @Override
    public void beginFunction(int index, int function) {
        var type = schema.functions().get(function).type();
        beginObject(SaveSkeleton.SavedObject.functionValue(SaveFormat.OBJECT_FUNCTION, type, function));
        capturesOf = function;
        nextCapture = 0;
        nextCaptureTop();
    }

    private void nextCaptureTop() {
        var captures = schema.functions().get(capturesOf).captures();
        if (nextCapture < captures.size()) {
            nextTop(new int[1], new PathStep(null, captures.get(nextCapture).name()));
        }
    }

    @Override
    public void beginSubscription(int index, boolean active, int event, int owner) {
        beginObject(SaveSkeleton.SavedObject.subscription(SaveFormat.OBJECT_SUBSCRIPTION, active, event, owner));
        nextTop(new int[1], new PathStep(null, HANDLER));
    }

    private void beginObject(SaveSkeleton.SavedObject saved) {
        parts.objects().add(saved);
        object = saved;
        current = saved.references();
    }

    @Override
    public void endObject(int index) {
        object = null;
        capturesOf = -1;
    }

    @Override
    public void moduleVariable(int module, int variable) {
        beginRoot(SaveSkeleton.Root.MODULE_VARIABLE, module, variable);
    }

    @Override
    public void hostVariable(int hostVariable) {
        beginRoot(SaveSkeleton.Root.HOST_VARIABLE, hostVariable, 0);
    }

    private void beginRoot(int kind, int owner, int position) {
        var root = new SaveSkeleton.Root(kind, owner, position, new References());
        parts.roots().add(root);
        current = root.references();
        nextTop(new int[1], null);
    }

    @Override
    public void registryList(int event, int[] subscriptions) {
        parts.registryLists().add(new SaveSkeleton.RegistryList(event, subscriptions));
        for (var position = 0; position < subscriptions.length; position++) {
            var root = new SaveSkeleton.Root(SaveSkeleton.Root.REGISTRY_ENTRY, event, position, new References());
            root.references().add(References.OBJECT, subscriptions[position], 0, null);
            parts.roots().add(root);
        }
    }

    @Override
    public void generator(long state) {
        generator = state;
    }

    @Override
    public void coroutineClock(double savedClock, long savedTick, int ticksPerSecond, int offset) {
        clock = savedClock;
        tick = savedTick;
    }

    @Override
    public void coroutine(int entry, SavedCoroutineEntry header) {
        finishHostArray();
        parts.coroutines().add(header);
    }

    @Override
    public void coroutineVariable(int entry, int variable) {
        beginRoot(SaveSkeleton.Root.COROUTINE_VARIABLE, entry, variable);
    }

    @Override
    public void coroutineResult(int entry) {
        beginRoot(SaveSkeleton.Root.COROUTINE_RESULT, entry, 0);
    }

    @Override
    public void beginHostArray(String name, int length) {
        finishHostArray();
        hostArrayName = name;
        hostArrayLength = length;
        hostColumns = new ArrayList<>();
    }

    private void finishHostArray() {
        var name = hostArrayName;
        if (name != null) {
            parts.hostArrays().add(new SaveSkeleton.HostArray(name, hostArrayLength, hostColumns));
            hostArrayName = null;
        }
    }

    @Override
    public void hostColumn(String name, int[] values) {
        hostColumns.add(new SaveSkeleton.HostColumn(name, values));
    }

    @Override
    public void hostColumn(String name, long[] values) {
        hostColumns.add(new SaveSkeleton.HostColumn(name, values));
    }

    @Override
    public void hostColumn(String name, float[] values) {
        hostColumns.add(new SaveSkeleton.HostColumn(name, values));
    }

    @Override
    public void hostColumn(String name, boolean[] values) {
        hostColumns.add(new SaveSkeleton.HostColumn(name, values));
    }

    @Override
    public void end() {
        finishHostArray();
        skeleton = new SaveSkeleton(
                schema, modules, hostVariables, parts, generator, new SaveSkeleton.Clock(clock, tick), usedVariants);
    }

    @Override
    @Nullable
    Object enterTop(Frame<Object> frame) {
        inKeys = keysNext;
        keysNext = false;
        return null;
    }

    @Override
    @Nullable
    Object enterField(Frame<Object> parent, int field, Frame<Object> frame) {
        return null;
    }

    @Override
    void onTags(Frame<Object> frame, byte[] tags) {
        keyColumn(frame, tags);
    }

    @Override
    void onVariant(Frame<Object> frame, int variant) {
        var used = usedVariants;
        var type = frame.type();
        var flags = used[type];
        if (flags == null) {
            flags = new boolean[SavedTypes.variantCount(savedSchema().type(type))];
            used[type] = flags;
        }
        flags[variant] = true;
    }

    @Override
    void onInts(Frame<Object> frame, int[] values) {
        keyColumn(frame, values);
    }

    @Override
    void onLongs(Frame<Object> frame, long[] values) {
        keyColumn(frame, values);
    }

    @Override
    void onFloats(Frame<Object> frame, float[] values) {
        keyColumn(frame, values);
    }

    @Override
    void onBools(Frame<Object> frame, boolean[] values) {
        keyColumn(frame, values);
    }

    @Override
    void onStrings(Frame<Object> frame, @Nullable String[] values) {
        keyColumn(frame, values);
    }

    private void keyColumn(Frame<Object> frame, Object values) {
        var saved = object;
        if (inKeys && saved != null) {
            saved.keyColumns().add(new SaveSkeleton.KeyColumn(frame.entries(), values));
        }
    }

    @Override
    void onReferences(Frame<Object> frame, int[] references) {
        var type = savedSchema().type(frame.type());
        for (var index = 0; index < references.length; index++) {
            addReference(type, references[index], frame.entries()[index], frame.step());
        }
    }

    private void addReference(SavedType type, int reference, int entry, @Nullable PathStep step) {
        switch (type) {
            case SavedType.Simple simple
            when simple.kind() == SaveFormat.TYPE_COROUTINE ->
                current.add(References.COROUTINE, reference, entry, step);
            case SavedType.Simple _ -> current.add(References.OBJECT, reference, entry, step);
            case SavedType.JavaClass _ -> {
                if (reference > 0) {
                    current.add(References.JAVA, reference - 1, entry, step);
                }
            }
            case SavedType.Function _ -> {
                var function = reference >>> SaveFormat.REFERENCE_FLAG_BITS;
                switch (reference & FUNCTION_FLAGS) {
                    case SaveFormat.REFERENCE_OBJECT -> current.add(References.OBJECT, function, entry, step);
                    case SaveFormat.REFERENCE_CONSTANT -> current.add(References.FUNCTION, function, entry, step);
                    default -> {
                        // An unavailable value stays unavailable whatever the code (B5): its function is not bound.
                    }
                }
            }
            default -> {
                if (reference > 0) {
                    current.add(References.OBJECT, reference - 1, entry, step);
                }
            }
        }
    }

    @Override
    void onEnd(Frame<Object> frame) {
        if (frame.field() >= 0) {
            return;
        }
        inKeys = false;
        if (capturesOf >= 0) {
            nextCapture++;
            nextCaptureTop();
        }
    }
}
