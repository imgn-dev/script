package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.SaveFixtures.Item;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.ValueCodec;
import java.io.DataInput;
import java.io.DataOutput;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The registration of codecs and of saved host arrays on the engine builder (milestone 7 design 8.1, K1, K8),
/// and the choice of a codec for an object by its class (K4).
class CodecRegistrationTest {

    private static final ValueCodec<Item> ITEM_CODEC = new SaveFixtures.ItemCodec();

    @Test
    void aCodecNameIsUniqueOnTheBuilder() {
        var builder = Engine.builder().declareCodec("item", Item.class, ITEM_CODEC);

        assertThatThrownBy(() ->
                        builder.declareCodec("item", SaveFixtures.Monster.class, new Recording("x", new ArrayList<>())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a codec named 'item' is registered already");
    }

    @Test
    void aClassHasAtMostOneCodec() {
        var builder = Engine.builder().declareCodec("item", Item.class, ITEM_CODEC);

        assertThatThrownBy(() -> builder.declareCodec("other", Item.class, ITEM_CODEC))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a codec for " + Item.class.getName() + " is registered already: 'item'");
    }

    @Test
    void aCodecNameIsAnIdentifier() {
        var builder = Engine.builder();

        assertThatThrownBy(() -> builder.declareCodec("two words", Item.class, ITEM_CODEC))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("'two words' is not a valid codec name: it must be an identifier and not a keyword");
        assertThatThrownBy(() -> builder.declareCodec("fn", Item.class, ITEM_CODEC))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("'fn' is not a valid codec name: it must be an identifier and not a keyword");
    }

    /// `String`, the primitive and boxed classes and the forbidden types have no codec: their values are script
    /// values, or must never be built from a save.
    @Test
    void scriptValueClassesAndForbiddenTypesHaveNoCodec() {
        var builder = Engine.builder();
        var codec = new Recording("any", new ArrayList<>());

        assertThatThrownBy(() -> builder.declareCodec("text", String.class, codec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot register a codec for java.lang.String: it is the script type 'string'");
        assertThatThrownBy(() -> builder.declareCodec("number", Integer.class, codec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot register a codec for java.lang.Integer: it is a boxed primitive class");
        assertThatThrownBy(() -> builder.declareCodec("number", int.class, codec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot register a codec for int: it is a primitive type");
        assertThatThrownBy(() -> builder.declareCodec("method", Method.class, codec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot register a codec for java.lang.reflect.Method: it leads to reflection, class "
                        + "loading or method handles");
    }

    /// A record declared or mapped as a struct is a struct value, saved field by field: no codec, whichever of
    /// the two calls comes first.
    @Test
    void aRecordDeclaredOrMappedAsAStructHasNoCodec() {
        var codec = new Recording("any", new ArrayList<>());
        var declared = Engine.builder().declareStruct(SaveFixtures.Marker.class);
        var mapped = Engine.builder().mapRecord(CallbackFixtures.Spot.class, "vec3");
        var codecFirst = Engine.builder()
                .declareCodec("spot", CallbackFixtures.Spot.class, codec)
                .mapRecord(CallbackFixtures.Spot.class, "vec3");

        assertThatThrownBy(() -> declared.declareCodec("marker", SaveFixtures.Marker.class, codec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot register a codec for " + SaveFixtures.Marker.class.getName()
                        + ": it is declared or mapped as a struct");
        assertThatThrownBy(() -> mapped.declareCodec("spot", CallbackFixtures.Spot.class, codec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot register a codec for " + CallbackFixtures.Spot.class.getName()
                        + ": it is declared or mapped as a struct");
        assertThatThrownBy(codecFirst::build)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot register a codec for " + CallbackFixtures.Spot.class.getName()
                        + ": it is declared or mapped as a struct");
    }

    @Test
    @SuppressWarnings("NullAway")
    void theArgumentsAreNotNull() {
        var builder = Engine.builder();

        assertThatThrownBy(() -> builder.declareCodec(null, Item.class, ITEM_CODEC))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("name");
        assertThatThrownBy(() -> builder.declareCodec("item", null, ITEM_CODEC))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("type");
        assertThatThrownBy(() -> builder.declareCodec("item", Item.class, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("codec");
        assertThatThrownBy(() -> builder.saveHostArray(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("name");
    }

    /// An object is written by the codec of its class, else of its nearest superclass with one, else of the first
    /// interface with one, breadth first; superclasses come before interfaces (K4).
    @Test
    void theCodecOfAnObjectIsFoundByClassThenSuperclassThenInterfaceBreadthFirst() {
        var written = new ArrayList<String>();
        var vm = Engine.builder()
                .declareClass(SaveFixtures.Leaf.class)
                .declareClass(SaveFixtures.Badge.class)
                .declareClass(SaveFixtures.Hybrid.class)
                .declareClass(SaveFixtures.Derived.class)
                .declareCodec("base", SaveFixtures.Base.class, new Recording("base", written))
                .declareCodec("derived", SaveFixtures.Derived.class, new Recording("derived", written))
                .declareCodec("tagged", SaveFixtures.Tagged.class, new Recording("tagged", written))
                .declareCodec("ranked", SaveFixtures.Ranked.class, new Recording("ranked", written))
                .defineFunction("leaf", MethodHandles.constant(SaveFixtures.Leaf.class, new SaveFixtures.Leaf()))
                .defineFunction("badge", MethodHandles.constant(SaveFixtures.Badge.class, new SaveFixtures.Badge()))
                .defineFunction("hybrid", MethodHandles.constant(SaveFixtures.Hybrid.class, new SaveFixtures.Hybrid()))
                .defineFunction(
                        "derived", MethodHandles.constant(SaveFixtures.Derived.class, new SaveFixtures.Derived()))
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("m.script", """
                var a = leaf();
                var b = badge();
                var c = hybrid();
                var d = derived();
                """));

        vm.save();

        assertThat(written)
                .containsExactly(
                        "derived wrote Leaf", "ranked wrote Badge", "base wrote Hybrid", "derived wrote Derived");
    }

    @Test
    void aSavedHostArrayIsDeclaredByTheEngine() {
        var builder = Engine.builder()
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .saveHostArray("counts");

        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot save host array 'counts': the engine declares no host array of that name");
    }

    @Test
    void aHostArrayIsOptedInOnce() {
        var builder = Engine.builder().saveHostArray("speeds");

        assertThatThrownBy(() -> builder.saveHostArray("speeds"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("host array 'speeds' is opted into saves already");
        assertThatThrownBy(() -> builder.saveHostArray("not a path")).isInstanceOf(IllegalArgumentException.class);
    }

    /// A host array declared after it is opted in is saved: the check waits for [Engine.Builder#build()].
    @Test
    void aHostArrayMayBeDeclaredAfterItIsOptedIn() {
        var vm = Engine.builder()
                .saveHostArray("counts")
                .declareHostArray("counts", ScriptType.I32)
                .build()
                .newVm(_ -> {});
        vm.hostArray("counts").bind(1, new int[] {7});

        assertThat(SaveFiles.sections(vm.save()).get(7))
                .isEqualTo(SaveFiles.normalised("01 19 63 6f 75 6e 74 73 01 01 15 76 61 6c 75 65 00 07 00 00 00"));
    }

    /// A codec that writes nothing and records which codec wrote what.
    private record Recording(String name, List<String> written) implements ValueCodec<Object> {

        @Override
        public void write(Object value, DataOutput output) {
            written.add(name + " wrote " + value.getClass().getSimpleName());
        }

        @Override
        public Object read(DataInput input) {
            throw new UnsupportedOperationException("not read in these tests");
        }
    }
}
