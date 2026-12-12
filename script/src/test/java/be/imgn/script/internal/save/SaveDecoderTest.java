package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.List;
import org.junit.jupiter.api.Test;

/// What the decoder delivers to its sink, in order (milestone 7 design 6.3): the schema first, the module
/// directory and the host variables, the Java table before any object, the objects in post-order with their
/// sequences, each column whole, then the roots, the registry lists, the generator and the host arrays.
class SaveDecoderTest {

    private static Vm vmOf(String script) {
        var vm = Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareStruct(SaveFixtures.Marker.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .declareEvent("hit", ScriptType.I32)
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .build()
                .newVm(_ -> {});
        vm.hostArray("speeds").bind(2, new float[] {0.5f, 1.5f});
        vm.defineVariable("player.gold", ScriptType.I32, 12);
        vm.load(Source.of("m.script", script));
        return vm;
    }

    private static List<String> decoded(Vm vm) {
        var sink = new RecordingSink();
        SaveDecoder.decode(vm.save(), sink);
        return sink.lines();
    }

    /// A sum type's tag column comes whole, then the fields of each selected variant in variant order; a map's
    /// keys, then its values; a capturing lambda after the list it captures, and the subscription after its
    /// handler (post-order); the roots after every object.
    @Test
    void everyPartComesInFileOrderEachObjectAfterThoseItRefersTo() {
        var lines = decoded(vmOf("""
                enum Shape { Dot, Circle(f32), Box { w: f32, h: f32 } }
                struct Pair { name: string, count: i32 }
                var shapes = [Shape.Dot, Shape.Circle(2.0), Shape.Box { w: 1.0, h: 2.0 }, Shape.Circle(3.0)];
                var stock = ["x": Pair { name: "a", count: 1 }, "y": Pair { name: "b", count: 2 }];
                var held = [item(4), item(5)];
                fn make(k: List<i32>) -> fn(i32) { return fn(x: i32) => print("${x + k.length}"); }
                var ints = [1, 2];
                var handle = events.hit.subscribe(make(ints));
                """));

        assertThat(String.join("\n", lines)).isEqualTo("""
                schema: 13 types, 2 functions, 1 events, 1 codecs, 0 enum classes
                modules: [m]
                host variables: [player.gold]
                codec value 0: codec 0, 4 bytes
                codec value 1: codec 0, 4 bytes
                list 0: type 0, length 4
                  sequence of type 1 x4
                    tags [0, 1, 2, 1]
                    variant 0 x1
                    variant 1 x2
                  sequence of type 2 x2
                    f32 [2.0, 3.0]
                  end of sequence
                    variant 2 x1
                  sequence of type 2 x1
                    f32 [1.0]
                  end of sequence
                  sequence of type 2 x1
                    f32 [2.0]
                  end of sequence
                  end of sequence
                end of object 0
                map 1: type 3, 2 entries
                  sequence of type 4 x2
                    strings [x, y]
                  end of sequence
                  sequence of type 5 x2
                  sequence of type 4 x2
                    strings [a, b]
                  end of sequence
                  sequence of type 6 x2
                    i32 [1, 2]
                  end of sequence
                  end of sequence
                end of object 1
                list 2: type 7, length 2
                  sequence of type 8 x2
                    references [1, 2]
                  end of sequence
                end of object 2
                list 3: type 9, length 2
                  sequence of type 6 x2
                    i32 [1, 2]
                  end of sequence
                end of object 3
                function value 4: function 1
                  sequence of type 9 x1
                    references [4]
                  end of sequence
                end of object 4
                subscription 5: event 0, owner 0
                  sequence of type 12 x1
                    references [16]
                  end of sequence
                end of object 5
                variable 0 of module 0
                  sequence of type 0 x1
                    references [1]
                  end of sequence
                variable 1 of module 0
                  sequence of type 3 x1
                    references [2]
                  end of sequence
                variable 2 of module 0
                  sequence of type 7 x1
                    references [3]
                  end of sequence
                variable 3 of module 0
                  sequence of type 9 x1
                    references [4]
                  end of sequence
                variable 4 of module 0
                  sequence of type 10 x1
                    references [5]
                  end of sequence
                host variable 0
                  sequence of type 6 x1
                    i32 [12]
                  end of sequence
                registry list of event 0: [5]
                generator 1a08ee1184ba6d32
                host array speeds, length 2
                column value: [0.5, 1.5]
                end""");
    }

    /// A sequence of no values is begun and ended without entering its type, and a struct without fields
    /// reports nothing between its begin and its end.
    @Test
    void emptySequencesAndFieldlessStructsReportOnlyTheirBounds() {
        var lines = decoded(vmOf("""
                struct Pair { name: string, count: i32 }
                struct H { m: Marker, v: i32 }
                var pairs = [Pair { name: "a", count: 1 }];
                pairs.clear();
                var h = H { m: Marker {}, v: 1 };
                """));

        assertThat(lines)
                .containsSubsequence(
                        "list 0: type 0, length 0", "  sequence of type 1 x0", "  end of sequence", "end of object 0")
                .containsSubsequence(
                        "variable 1 of module 0",
                        "  sequence of type 4 x1",
                        "  sequence of type 5 x1",
                        "  end of sequence",
                        "  end of sequence");
    }
}
