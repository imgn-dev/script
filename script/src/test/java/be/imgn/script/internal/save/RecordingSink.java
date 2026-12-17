package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A sink that records every callback of the decoder as a line of text, in order, for the tests of the order and
/// the content of what the decoder delivers.
final class RecordingSink implements SaveSink {

    private final List<String> lines = new ArrayList<>();

    /// Returns the lines recorded, one per callback.
    List<String> lines() {
        return lines;
    }

    @Override
    public void schema(SavedSchema schema) {
        lines.add("schema: " + schema.types().size() + " types, "
                + schema.functions().size() + " functions, "
                + schema.events().size() + " events, " + schema.codecs().size() + " codecs, "
                + schema.enumClasses().size() + " enum classes");
    }

    @Override
    public void modules(List<SavedModule> modules) {
        lines.add("modules: " + modules.stream().map(SavedModule::name).toList());
    }

    @Override
    public void hostVariables(List<SavedHostVariable> hostVariables) {
        lines.add("host variables: "
                + hostVariables.stream().map(SavedHostVariable::path).toList());
    }

    @Override
    public void codecValue(int index, int codec, byte[] block) {
        lines.add("codec value " + index + ": codec " + codec + ", " + block.length + " bytes");
    }

    @Override
    public void enumConstant(int index, int enumClass, String name) {
        lines.add("enum constant " + index + ": class " + enumClass + ", " + name);
    }

    @Override
    public void beginList(int index, int type, boolean immortal, int length) {
        lines.add("list " + index + ": type " + type + (immortal ? ", immortal" : "") + ", length " + length);
    }

    @Override
    public void beginMap(int index, int type, boolean immortal, int count) {
        lines.add("map " + index + ": type " + type + (immortal ? ", immortal" : "") + ", " + count + " entries");
    }

    @Override
    public void beginFunction(int index, int function) {
        lines.add("function value " + index + ": function " + function);
    }

    @Override
    public void beginSubscription(int index, boolean active, int event, int owner) {
        lines.add("subscription " + index + (active ? ": event " + event + ", owner " + owner : ": cancelled"));
    }

    @Override
    public void endObject(int index) {
        lines.add("end of object " + index);
    }

    @Override
    public void moduleVariable(int module, int variable) {
        lines.add("variable " + variable + " of module " + module);
    }

    @Override
    public void hostVariable(int hostVariable) {
        lines.add("host variable " + hostVariable);
    }

    @Override
    public void registryList(int event, int[] subscriptions) {
        lines.add("registry list of event " + event + ": " + Arrays.toString(subscriptions));
    }

    @Override
    public void generator(long state) {
        lines.add("generator " + Long.toHexString(state));
    }

    @Override
    public void beginHostArray(String name, int length) {
        lines.add("host array " + name + ", length " + length);
    }

    @Override
    public void hostColumn(String name, int[] values) {
        lines.add("column " + name + ": " + Arrays.toString(values));
    }

    @Override
    public void hostColumn(String name, long[] values) {
        lines.add("column " + name + ": " + Arrays.toString(values));
    }

    @Override
    public void hostColumn(String name, float[] values) {
        lines.add("column " + name + ": " + Arrays.toString(values));
    }

    @Override
    public void hostColumn(String name, boolean[] values) {
        lines.add("column " + name + ": " + Arrays.toString(values));
    }

    @Override
    public void end() {
        lines.add("end");
    }

    @Override
    public void beginSequence(int type, int count) {
        lines.add("  sequence of type " + type + " x" + count);
    }

    @Override
    public void tagColumn(byte[] tags) {
        lines.add("    tags " + Arrays.toString(tags));
    }

    @Override
    public void beginVariant(int variant, int selectedCount) {
        lines.add("    variant " + variant + " x" + selectedCount);
    }

    @Override
    public void intColumn(int[] values) {
        lines.add("    i32 " + Arrays.toString(values));
    }

    @Override
    public void longColumn(long[] values) {
        lines.add("    i64 " + Arrays.toString(values));
    }

    @Override
    public void floatColumn(float[] values) {
        lines.add("    f32 " + Arrays.toString(values));
    }

    @Override
    public void boolColumn(boolean[] values) {
        lines.add("    bool " + Arrays.toString(values));
    }

    @Override
    public void stringColumn(@Nullable String[] values) {
        lines.add("    strings " + Arrays.toString(values));
    }

    @Override
    public void referenceColumn(int[] references) {
        lines.add("    references " + Arrays.toString(references));
    }

    @Override
    public void endSequence() {
        lines.add("  end of sequence");
    }
}
