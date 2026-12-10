package be.imgn.script.internal.java;

import be.imgn.script.internal.semantics.StructSymbol;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;

/// The records of an engine that stand for structs (milestone 4 design 8.1): the struct of each record, and the
/// records of each struct, the first being its **primary record** (design 8.3): the record of `declareStruct`, then
/// those mapped to the struct in the order the builder mapped them. Computed when the engine is built, then
/// immutable; the structs it holds are complete before any compilation sees them, and are reached only through
/// final fields, so that compilations on other threads see them complete.
public final class StructRecords {

    /// The table of an engine that declares no struct and maps no record.
    public static final StructRecords EMPTY = new StructRecords(List.of(), List.of());

    private final List<StructSymbol> engineStructs;
    private final SequencedMap<Class<?>, StructRecord> recordsByClass;

    /// The records of each struct, in declaration order; only looked up, never iterated.
    private final Map<StructSymbol, List<StructRecord>> recordsByStruct;

    /// Creates the table of the engine structs `engineStructs`, in declaration order, and of `records`: those of
    /// `declareStruct` in declaration order, then the mapped ones in the order the builder mapped them.
    StructRecords(List<StructSymbol> engineStructs, List<StructRecord> records) {
        this.engineStructs = List.copyOf(engineStructs);
        var byClass = new LinkedHashMap<Class<?>, StructRecord>();
        var byStruct = new IdentityHashMap<StructSymbol, List<StructRecord>>();
        for (var structRecord : records) {
            byClass.put(structRecord.record(), structRecord);
            byStruct.computeIfAbsent(structRecord.struct(), _ -> new ArrayList<>())
                    .add(structRecord);
        }
        byStruct.replaceAll((_, structRecords) -> List.copyOf(structRecords));
        this.recordsByClass = Collections.unmodifiableSequencedMap(byClass);
        this.recordsByStruct = Collections.unmodifiableMap(byStruct);
    }

    /// Returns the engine struct types, those `declareStruct` declares, in declaration order.
    public List<StructSymbol> engineStructs() {
        return engineStructs;
    }

    /// Returns the struct records by record class: those of `declareStruct` in declaration order, then the mapped
    /// ones in the order the builder mapped them.
    public SequencedMap<Class<?>, StructRecord> byClass() {
        return recordsByClass;
    }

    /// Returns the struct record of `javaClass`, if it is one.
    public Optional<StructRecord> of(Class<?> javaClass) {
        return Optional.ofNullable(recordsByClass.get(javaClass));
    }

    /// Returns the records of `struct`, its primary record first; empty for a struct without a record.
    public List<StructRecord> recordsOf(StructSymbol struct) {
        return recordsByStruct.getOrDefault(struct, List.of());
    }

    /// Returns the primary record of `struct` (design 8.3): the record of `declareStruct`, or for a built-in type
    /// the first record mapped to it.
    public Optional<StructRecord> primaryRecord(StructSymbol struct) {
        var records = recordsOf(struct);
        return records.isEmpty() ? Optional.empty() : Optional.of(records.getFirst());
    }
}
