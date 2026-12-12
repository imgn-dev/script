package be.imgn.script.benchmarks;

import java.lang.System.Logger.Level;

/// Logs the sizes of the saves of the [RealisticState]: the whole save, the save of the same modules with an
/// empty state, the bytes of each entity of `world.entities`, against the bytes of its scalars, the numbers of
/// objects and Java objects the save holds, and the size of the same data written by hand ([JavaState]).
///
/// The bytes of an entity are the difference between the save of the realistic state and the save of the same
/// state with `world.entities` cleared, divided by the number of entities. The numbers of objects are the counts
/// that begin the save's `OBJECTS` and `JAVA` sections (milestone 7 design 4.1), read from the bytes.
public final class SaveSizes {

    private static final System.Logger LOGGER = System.getLogger(SaveSizes.class.getName());

    /// The bytes before the first section: the magic number and the version.
    private static final int HEADER_BYTES = 12;

    /// The bytes after the last section: the checksum.
    private static final int TRAILER_BYTES = 4;

    private static final int JAVA_SECTION = 4;
    private static final int OBJECTS_SECTION = 5;

    private static final int BYTE_MASK = 0xFF;
    private static final int VARINT_PAYLOAD_BITS = 7;
    private static final int VARINT_PAYLOAD_MASK = 0x7F;
    private static final int VARINT_CONTINUATION = 0x80;

    private SaveSizes() {}

    /// Logs the sizes.
    ///
    /// @param args ignored
    public static void main(String[] args) {
        var engine = SaveBenchmark.newEngine();
        var empty = RealisticState.loaded(engine).save().length;
        var vm = RealisticState.loaded(engine);
        RealisticState.populate(vm);
        var save = vm.save();
        vm.call("world", "clearEntities");
        var withoutEntities = vm.save().length;
        var perEntity = (double) (save.length - withoutEntities) / RealisticState.ENTITIES;
        var java = JavaState.populated().write().length;
        LOGGER.log(
                Level.INFO,
                String.format(
                        "save of the realistic state: %d bytes, %d objects and %d Java objects; of the same modules"
                                + " with an empty state: %d bytes; without the entities: %d bytes; per entity: %.4f"
                                + " bytes against %d bytes of scalars, a ratio of %.4f; the same data written by"
                                + " hand: %d bytes",
                        save.length,
                        sectionCount(save, OBJECTS_SECTION),
                        sectionCount(save, JAVA_SECTION),
                        empty,
                        withoutEntities,
                        perEntity,
                        RealisticState.ENTITY_SCALAR_BYTES,
                        perEntity / RealisticState.ENTITY_SCALAR_BYTES,
                        java));
    }

    /// Returns the count that begins the section of kind `kind` of `save`.
    private static int sectionCount(byte[] save, int kind) {
        var position = new int[] {HEADER_BYTES};
        while (position[0] < save.length - TRAILER_BYTES) {
            var sectionKind = save[position[0]];
            position[0]++;
            var length = readVarint(save, position);
            if (sectionKind == kind) {
                return readVarint(save, position);
            }
            position[0] += length;
        }
        throw new IllegalArgumentException("the save has no section of kind " + kind);
    }

    private static int readVarint(byte[] bytes, int[] position) {
        var value = 0;
        var shift = 0;
        int next;
        do {
            next = bytes[position[0]] & BYTE_MASK;
            position[0]++;
            value |= (next & VARINT_PAYLOAD_MASK) << shift;
            shift += VARINT_PAYLOAD_BITS;
        } while ((next & VARINT_CONTINUATION) != 0);
        return value;
    }
}
