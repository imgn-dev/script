package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;

/// What the decoder is reading, for the context of its messages (milestone 7 design V13): the section, then, where
/// known, the module, the object, the type, the part of the section (a variable, a capture, an entry of a table)
/// and the field of the value, as in `OBJECTS, object 17, List<combat.Damage>, field 'amount'`. The decoder only
/// sets references and numbers as it goes; the text is built when a message needs it.
final class DecodeContext {

    private static final int NONE = -1;

    private String section = "header";
    private @Nullable String module;
    private int object = NONE;
    private int type = NONE;
    private @Nullable String partLabel;
    private @Nullable String partName;
    private int partNumber = NONE;
    private boolean inField;
    private @Nullable String fieldName;
    private int fieldNumber = NONE;
    private @Nullable IntFunction<String> typeNames;

    /// Enters the section `name`: no module, object, type, part or field yet.
    void enterSection(String name) {
        section = name;
        module = null;
        object = NONE;
        type = NONE;
        clearPart();
    }

    /// Sets the function that names types, once the schema is read.
    void nameTypesWith(IntFunction<String> names) {
        typeNames = names;
    }

    /// Sets the module being read, `null` for none.
    void setModule(@Nullable String name) {
        module = name;
    }

    /// Sets the object being read, `-1` for none.
    void setObject(int index) {
        object = index;
    }

    /// Sets the type of the object or the value being read, `-1` for none.
    void setType(int index) {
        type = index;
    }

    /// Sets the part being read, without a field: `label` and `name` quoted (`variable 'gold'`), or `label` and
    /// `number` if `name` is `null` (`type 3`).
    void setPart(String label, @Nullable String name, int number) {
        partLabel = label;
        partName = name;
        partNumber = number;
        clearField();
    }

    /// Sets the part being read, without a field, named by `label` alone (`keys`).
    void setPart(String label) {
        setPart(label, null, NONE);
    }

    /// Clears the part being read and its field.
    void clearPart() {
        partLabel = null;
        partName = null;
        partNumber = NONE;
        clearField();
    }

    /// Sets the field of the value being read: `name` quoted, or its position if `name` is `null`.
    void setField(@Nullable String name, int number) {
        inField = true;
        fieldName = name;
        fieldNumber = number;
    }

    private void clearField() {
        inField = false;
        fieldName = null;
        fieldNumber = NONE;
    }

    /// Returns the text of the context.
    String describe() {
        var parts = new ArrayList<String>();
        parts.add(section);
        if (module != null) {
            parts.add("module " + BoundedText.quoted(module));
        }
        if (object != NONE) {
            parts.add("object " + object);
        }
        // An object's type names the object, whose parts follow; a root's type is that of its part.
        if (object != NONE) {
            addType(parts);
        }
        if (partLabel != null) {
            parts.add(labelled(partLabel, partName, partNumber));
        }
        if (object == NONE) {
            addType(parts);
        }
        if (inField) {
            parts.add(labelled("field", fieldName, fieldNumber));
        }
        return String.join(", ", parts);
    }

    private void addType(List<String> parts) {
        var names = typeNames;
        if (type != NONE && names != null) {
            parts.add(names.apply(type));
        }
    }

    private static String labelled(String label, @Nullable String name, int number) {
        if (name != null) {
            return label + " " + BoundedText.quoted(name);
        }
        return number == NONE ? label : label + " " + number;
    }
}
