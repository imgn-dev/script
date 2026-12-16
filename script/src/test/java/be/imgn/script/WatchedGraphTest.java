package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Watches of values whose collections nest deeply or share storages (milestone 9 design 3.3): a comparison costs
/// what the state reachable from the value holds, each storage once, and never recursion as deep as the value, so
/// that no host call fails because a mod's variable is watched.
@ParameterizedClass
@EnumSource(Metering.class)
class WatchedGraphTest {

    private static final String TREE = """
            struct Node { v: i32, kids: List<Node> }
            var root = Node { v: 0, kids: [] };
            export fn chain(n: i32) {
                var i = 0;
                while i < n {
                    root = Node { v: i, kids: [root] };
                    i += 1;
                }
            }
            export fn widen(n: i32, width: i32) {
                var i = 0;
                while i < n {
                    var kids: List<Node> = [];
                    var j = 0;
                    while j < width {
                        kids.add(root);
                        j += 1;
                    }
                    root = Node { v: i, kids: kids };
                    i += 1;
                }
            }
            export fn bumpDeep() { root.kids[0].kids[0].kids[0].v += 1; }
            export fn bumpOneCopy() { root.kids[1].kids[0].v += 1; }
            export fn rewrite() { root.kids[0].kids[0].v = root.kids[0].kids[0].v; }
            export fn touch() {}
            """;

    private static final String NESTED = """
            var nest: List<List<List<List<List<i32>>>>> = [];
            export fn build(width: i32) {
                var a: List<i32> = [];
                var b: List<List<i32>> = [];
                var c: List<List<List<i32>>> = [];
                var d: List<List<List<List<i32>>>> = [];
                var i = 0;
                while i < width { a.add(i); i += 1; }
                i = 0;
                while i < width { b.add(a); i += 1; }
                i = 0;
                while i < width { c.add(b); i += 1; }
                i = 0;
                while i < width { d.add(c); i += 1; }
                i = 0;
                while i < width { nest.add(d); i += 1; }
            }
            export fn bumpInnermost() { nest[3][2][1][0][7] += 1; }
            export fn touch() {}
            """;

    private final Metering metering;
    private final List<String> heard = new ArrayList<>();

    WatchedGraphTest(Metering metering) {
        this.metering = metering;
    }

    /// A chain of 200,000 nested lists: neither the watch's creation nor any later call overflows the stack, and a
    /// change three lists down is reported.
    @Test
    void aDeepValueIsComparedWithoutRecursion() {
        var vm = loaded(TREE);
        vm.call("m", "chain", 200_000);
        vm.watch("m", "root", () -> heard.add("root"));

        vm.call("m", "touch");
        vm.call("m", "rewrite");
        vm.call("m", "bumpDeep");
        vm.call("m", "touch");

        assertThat(heard).containsExactly("root");
    }

    /// A watched value whose deeper and deeper lists hold the level below twice, 40 times over, is 2^40 nodes as a
    /// tree but 40 storages: the watch compares each storage once.
    @Test
    void aSharedStorageIsComparedOnce() {
        var vm = loaded(TREE);
        vm.watch("m", "root", () -> heard.add("root"));
        vm.call("m", "widen", 40, 2);
        heard.add("built");

        vm.call("m", "touch");
        vm.call("m", "bumpOneCopy");
        vm.call("m", "touch");

        assertThat(heard).containsExactly("root", "built", "root");
    }

    /// Five levels of lists of 100 entries, each holding the level below 100 times: 10^10 integers as a tree, 500 in
    /// storage.
    @Test
    void sharedNestedListsAreComparedOnceEach() {
        var vm = loaded(NESTED);
        vm.call("m", "build", 100);
        vm.watch("m", "nest", () -> heard.add("nest"));

        vm.call("m", "touch");
        vm.call("m", "bumpInnermost");
        vm.call("m", "touch");

        assertThat(heard).containsExactly("nest");
    }

    private Vm loaded(String source) {
        var vm = metering.builder().build().newVm(_ -> {});
        if (metering == Metering.METERED) {
            vm.setLimits(ResourceLimits.NONE);
        }
        vm.load(Source.of("m.script", source));
        return vm;
    }
}
