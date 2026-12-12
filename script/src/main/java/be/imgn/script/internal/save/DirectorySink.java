package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The sink of `SavedVm.parse` (milestone 7 design 6.3): the decoder checks the whole file, and this sink keeps
/// only what a parsed save tells its host, the names of its modules in position order.
final class DirectorySink implements SaveSink {

    private final List<String> moduleNames = new ArrayList<>();

    /// Returns the names of the modules, in position order.
    List<String> moduleNames() {
        return moduleNames;
    }

    @Override
    public void schema(SavedSchema schema) {
        // Nothing to keep: the decoder checked it.
    }

    @Override
    public void modules(List<SavedModule> modules) {
        for (var module : modules) {
            moduleNames.add(module.name());
        }
    }

    @Override
    public void hostVariables(List<SavedHostVariable> hostVariables) {
        // Nothing to keep.
    }

    @Override
    public void codecValue(int index, int codec, byte[] block) {
        // Nothing to keep: codecs run when a save is restored.
    }

    @Override
    public void enumConstant(int index, int enumClass, String name) {
        // Nothing to keep.
    }

    @Override
    public void beginList(int index, int type, boolean immortal, int length) {
        // Nothing to keep.
    }

    @Override
    public void beginMap(int index, int type, boolean immortal, int count) {
        // Nothing to keep.
    }

    @Override
    public void beginFunction(int index, int function) {
        // Nothing to keep.
    }

    @Override
    public void beginSubscription(int index, boolean active, int event, int owner) {
        // Nothing to keep.
    }

    @Override
    public void endObject(int index) {
        // Nothing to keep.
    }

    @Override
    public void moduleVariable(int module, int variable) {
        // Nothing to keep.
    }

    @Override
    public void hostVariable(int hostVariable) {
        // Nothing to keep.
    }

    @Override
    public void registryList(int event, int[] subscriptions) {
        // Nothing to keep.
    }

    @Override
    public void generator(long state) {
        // Nothing to keep.
    }

    @Override
    public void beginHostArray(String name, int length) {
        // Nothing to keep.
    }

    @Override
    public void hostColumn(String name, int[] values) {
        // Nothing to keep.
    }

    @Override
    public void hostColumn(String name, float[] values) {
        // Nothing to keep.
    }

    @Override
    public void hostColumn(String name, boolean[] values) {
        // Nothing to keep.
    }

    @Override
    public void end() {
        // Nothing to keep.
    }

    @Override
    public void beginSequence(int type, int count) {
        // Nothing to keep.
    }

    @Override
    public void tagColumn(byte[] tags) {
        // Nothing to keep.
    }

    @Override
    public void beginVariant(int variant, int selectedCount) {
        // Nothing to keep.
    }

    @Override
    public void intColumn(int[] values) {
        // Nothing to keep.
    }

    @Override
    public void floatColumn(float[] values) {
        // Nothing to keep.
    }

    @Override
    public void boolColumn(boolean[] values) {
        // Nothing to keep.
    }

    @Override
    public void stringColumn(@Nullable String[] values) {
        // Nothing to keep.
    }

    @Override
    public void referenceColumn(int[] references) {
        // Nothing to keep.
    }

    @Override
    public void endSequence() {
        // Nothing to keep.
    }
}
