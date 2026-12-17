package be.imgn.script.internal.vm;

import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeOrigin;
import be.imgn.script.internal.semantics.TypeSymbol;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/// Computes the deep layout fingerprints of one module's state schema (milestone 7 design 7.3, 11.2): what
/// decides whether a reload keeps a variable's cells or a function's slot, since a changed layout changes the
/// columns the code reads or the scalarised method type while the type's name stays.
///
/// A fingerprint is the first 64 bits of the SHA-256 of a canonical text, in UTF-8:
///
/// - of a **type**: its name, then the layout of every struct and sum type of a module it reaches at any depth,
///   through fields, variants, `Option`, `Result`, collections and function types, each once, in the order of a
///   breadth-first walk. A layout is the type's fields in order with their types, or its variants in order as
///   declared ([TypeFingerprint], without the defaults, which are not layout);
/// - of a **function**: its parameter and result types, its captures by name with their types (sorted by name),
///   its **physical capture layout** (per kind, `int[]`, `float[]` and `Object[]`, the scalars' names in array
///   order, and the numbers of the counted reference captures), so that two captures swapped change it, then
///   the layouts its parameters, result and captures reach.
///
/// Types are named outside every module (`a.Damage`), as interface fingerprints name them, so that a type of
/// another module of the same name differs. The types of the engine and the built-in types are named but have
/// no layout, since every VM of an engine shares them. Each type's layout text, and each type's fingerprint, is
/// computed once per instance. Not thread-safe: one instance serves one compilation.
public final class DeepLayoutFingerprint {

    private static final String DIGEST = "SHA-256";

    /// The layout text of each type of a module met so far. Only looked up, never iterated.
    private final Map<TypeSymbol, String> layoutTexts = new HashMap<>();

    /// The fingerprint of each type computed so far. Only looked up, never iterated.
    private final Map<Type, Long> typeFingerprints = new HashMap<>();

    /// Returns the deep layout fingerprint of `type`, the type of a variable.
    public long ofType(Type type) {
        var known = typeFingerprints.get(type);
        if (known != null) {
            return known;
        }
        var fingerprint = CompilingModule.outsideEveryModule(() -> hashOf(typeText(type)));
        typeFingerprints.put(type, fingerprint);
        return fingerprint;
    }

    /// Returns the deep layout fingerprint of a function of type `type` whose captures are `captures`, in
    /// capture order, laid out as `captureLayout` says; a function without captures has none and an empty
    /// layout.
    public long ofFunction(FunctionType type, List<ModuleStateSchema.Capture> captures, CaptureShape captureLayout) {
        return CompilingModule.outsideEveryModule(() -> hashOf(functionText(type, captures, captureLayout)));
    }

    private String typeText(Type type) {
        var text = new StringBuilder("type ").append(type.displayName()).append('\n');
        appendLayouts(text, List.of(type));
        return text.toString();
    }

    private String functionText(
            FunctionType type, List<ModuleStateSchema.Capture> captures, CaptureShape captureLayout) {
        var text = new StringBuilder("function ").append(type.displayName()).append('\n');
        var byName = new ArrayList<>(captures);
        byName.sort(Comparator.comparing(ModuleStateSchema.Capture::name));
        var capturesText = new ArrayList<String>();
        for (var capture : byName) {
            capturesText.add(capture.name() + ": " + capture.type().displayName());
        }
        text.append("captures {").append(String.join(", ", capturesText)).append("}\n");
        appendCaptureLayout(text, captureLayout);
        var reachingTypes = new ArrayList<>(type.parameterTypes());
        reachingTypes.add(type.resultType());
        for (var capture : byName) {
            reachingTypes.add(capture.type());
        }
        appendLayouts(text, reachingTypes);
        return text.toString();
    }

    /// Appends the physical capture layout: each kind's scalar names in the order of its array, which is what
    /// a value's captures are read by, and the counted reference captures.
    private static void appendCaptureLayout(StringBuilder text, CaptureShape captureLayout) {
        text.append("int [")
                .append(String.join(", ", captureLayout.intNames()))
                .append("]\n")
                .append("float [")
                .append(String.join(", ", captureLayout.floatNames()))
                .append("]\n");
        if (!captureLayout.longNames().isEmpty()) {
            // Only when there is one, so that the text of a layout without `long` captures stays what it was.
            text.append("long [")
                    .append(String.join(", ", captureLayout.longNames()))
                    .append("]\n");
        }
        text.append("reference [")
                .append(String.join(", ", captureLayout.referenceNames()))
                .append("]\n")
                .append("counted ")
                .append(captureLayout.countedReferences())
                .append('\n');
    }

    /// Appends the layout of each type of a module that `types` reach at any depth, each once, in the order of
    /// a breadth-first walk.
    private void appendLayouts(StringBuilder text, List<Type> types) {
        var seen = new HashSet<TypeSymbol>();
        var pending = new ArrayDeque<>(types);
        while (!pending.isEmpty()) {
            var type = pending.removeFirst();
            var symbol = TypeSymbol.of(type);
            if (symbol != null && symbol.origin() instanceof TypeOrigin.ModuleOrigin && seen.add(symbol)) {
                text.append(layoutTextOf(symbol)).append('\n');
                pending.addAll(TypeFingerprint.fieldTypesOf(symbol));
            }
            pending.addAll(TypeFingerprint.typeArgumentsOf(type));
        }
    }

    private String layoutTextOf(TypeSymbol symbol) {
        var known = layoutTexts.get(symbol);
        if (known != null) {
            return known;
        }
        var layout = TypeFingerprint.of(symbol, DeepLayoutFingerprint::fieldText);
        var text = layout.name() + " {" + String.join("; ", layout.parts()) + "}";
        layoutTexts.put(symbol, text);
        return text;
    }

    /// Returns `amount: i32`: a field's name and type, without its default.
    private static String fieldText(FieldSymbol field) {
        return field.name() + ": " + field.type().displayName();
    }

    private static long hashOf(String text) {
        try {
            var digest = MessageDigest.getInstance(DIGEST).digest(text.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest).getLong();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("every Java platform supports " + DIGEST, exception);
        }
    }
}
