package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Table 4 of milestone 6 design 13: the actions of design 4.2's table × the receiver's form × the function's
/// form, inlined or called through its value, for each search, `removeWhere`, `sortBy` and `sortByDescending`.
/// The receiver holds `1, 2, 3, 4`; the function makes the action when it is passed `2`, then answers `x >= 3`
/// (a predicate) or the key that sorts the list in reverse. The run prints the member's result, the receiver
/// and the list the action may have stored; a later function grows the receiver, which works only if nothing
/// stayed pinned or lent. [VmInvariants#check] runs after each step, and the borrow checker is on.
class FunctionMemberCoverageTest {

    /// The module of every case: `@R@` is the receiver, `@MEMBER@` the member's statement, `@FUNCTION@` the
    /// called function's declaration, `@ACTION@` the action and `@RUN@` the code calling `member`.
    private static final String PROGRAM = """
            struct Bag { items: List<i32> }
            var xs = [1, 2, 3, 4];
            var bag = Bag { items: [1, 2, 3, 4] };
            var rows = [[1, 2, 3, 4]];
            var saved: List<i32> = [];
            fn count(values: List<i32>) -> i32 { return values.length; }
            fn show(values: List<i32>) -> string {
                var text = "";
                for v in values { text = "${text}${v}"; }
                return text;
            }
            @FUNCTION@
            fn member() {
                @MEMBER@
            }
            export fn run() {
                @RUN@
                print(show(@R@));
                print(show(saved));
            }
            export fn after() {
                @R@.add(5);
                saved = [];
                print(show(@R@));
            }
            """;

    private static final List<Member> MEMBERS = List.of(
            new Member(
                    "indexWhere", "print(match @R@.indexWhere(@F@) { Some(i) => i, None => -1 });", "2", Kind.SEARCH),
            new Member("find", "print(match @R@.find(@F@) { Some(v) => v, None => -1 });", "3", Kind.SEARCH),
            new Member("any", "print(@R@.any(@F@));", "true", Kind.SEARCH),
            new Member("removeWhere", "print(@R@.removeWhere(@F@));", "2", Kind.REMOVAL),
            new Member("sortBy", "@R@.sortBy(@F@);", null, Kind.ASCENDING),
            new Member("sortByDescending", "@R@.sortByDescending(@F@);", null, Kind.DESCENDING));

    private static final List<Receiver> RECEIVERS = List.of(
            new Receiver("module variable", "xs", false),
            new Receiver("field of a module struct", "bag.items", false),
            new Receiver("element of a module list", "rows[0]", false),
            new Receiver("pinned by an enclosing for var", "xs", true));

    static Stream<Arguments> cases() {
        var cases = new ArrayList<Arguments>();
        for (var member : MEMBERS) {
            for (var receiver : RECEIVERS) {
                for (var action : Action.values()) {
                    for (var inlined : List.of(true, false)) {
                        var name = member.name() + ", " + receiver.name() + ", "
                                + action.name().toLowerCase(Locale.ROOT) + (inlined ? ", inlined" : ", called");
                        cases.add(Arguments.of(name, member, receiver, action, inlined));
                    }
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void eachActionOfTheFunctionHasTheEffectOfTheTable(
            String name, Member member, Receiver receiver, Action action, boolean inlined) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("members.script", programOf(member, receiver, action, inlined)));
        VmInvariants.check(vm);
        var expected = Expected.of(member, receiver, action);

        TrapKind trapped = null;
        try {
            vm.function("members", "run", Runnable.class).run();
        } catch (ScriptTrap trap) {
            trapped = trap.kind();
        }
        VmInvariants.check(vm);
        assertThat(trapped).as(name).isEqualTo(expected.trap());
        assertThat(lines).as(name).containsExactlyElementsOf(expected.lines());
        lines.clear();
        vm.function("members", "after", Runnable.class).run();
        VmInvariants.check(vm);
        assertThat(lines).as(name).containsExactly(expected.receiver() + "5");
    }

    private static String programOf(Member member, Receiver receiver, Action action, boolean inlined) {
        var place = receiver.place();
        var effect = action.code().replace("@R@", place);
        var key = member.kind() == Kind.DESCENDING ? "x" : "0 - x";
        var function = member.kind().keyed()
                ? "fn key(x: i32) -> i32 { if x == 2 { @ACTION@ } return " + key + "; }"
                : "fn pick(x: i32) -> bool { if x == 2 { @ACTION@ } return x >= 3; }";
        var lambda = member.kind().keyed()
                ? "fn(x) -> i32 { if x == 2 { @ACTION@ } if x > 0 { return " + key + "; } return 0; }"
                : "fn(x) => { if x == 2 { @ACTION@ } if x >= 3 { return true; } false }";
        var named = member.kind().keyed() ? "key" : "pick";
        var statement = member.statement().replace("@F@", inlined ? lambda : named);
        var run = receiver.pinned() ? "for var e in xs { e += 0; member(); break; }" : "member();";
        return PROGRAM.replace("@FUNCTION@", function)
                .replace("@MEMBER@", statement)
                .replace("@RUN@", run)
                .replace("@ACTION@", effect)
                .replace("@R@", place);
    }

    /// What a member does with the function's answers.
    enum Kind {
        SEARCH,
        REMOVAL,
        ASCENDING,
        DESCENDING;

        boolean keyed() {
            return this == ASCENDING || this == DESCENDING;
        }
    }

    /// The actions of design 4.2's table, made when the function is passed `2`.
    enum Action {
        NONE(""),
        WRITES_AN_ELEMENT("@R@[0] = 9;"),
        CHANGES_THE_LENGTH("@R@.add(9);"),
        STORES_THE_COLLECTION("saved = @R@;"),
        PASSES_THE_COLLECTION("print(count(@R@));"),
        TRAPS("print(10 / (x - 2));");

        private final String code;

        Action(String code) {
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    /// A member under test: its statement, where `@F@` is the function, and the result it prints, `null` for a
    /// sort, which prints none.
    record Member(String name, String statement, @Nullable String result, Kind kind) {

        @Override
        public String toString() {
            return name;
        }
    }

    /// A receiver form: the place, and whether an enclosing `for var` over it pins it while the member runs.
    record Receiver(String name, String place, boolean pinned) {

        @Override
        public String toString() {
            return name;
        }
    }

    /// The outcome design 4.2's table gives a case: the trap, the lines `run` prints, and the receiver's elements
    /// once `run` ends.
    record Expected(@Nullable TrapKind trap, List<String> lines, String receiver) {

        private static final String UNCHANGED = "1234";

        static Expected of(Member member, Receiver receiver, Action action) {
            var pins = member.kind() != Kind.SEARCH;
            if (pins && receiver.pinned()) {
                // The pinned list fails the check of step 2, before the function runs.
                return trapped(TrapKind.COLLECTION_MODIFIED_DURING_ITERATION);
            }
            return switch (action) {
                case NONE -> printed(member, "", null, kept(member));
                case WRITES_AN_ELEMENT -> writes(member, receiver);
                case CHANGES_THE_LENGTH ->
                    pins
                            ? trapped(TrapKind.COLLECTION_MODIFIED_DURING_ITERATION)
                            : receiver.pinned()
                                    ? trapped(TrapKind.COLLECTION_BORROWED)
                                    : printed(member, "", null, UNCHANGED + "9");
                case STORES_THE_COLLECTION -> printed(member, UNCHANGED, null, kept(member));
                case PASSES_THE_COLLECTION -> printed(member, "", "4", kept(member));
                case TRAPS -> trapped(TrapKind.INTEGER_DIVISION_BY_ZERO);
            };
        }

        /// A write of element 0 when the function is passed `2`: a search copies the collection first and
        /// searches the old value, or traps when the collection is lent; `removeWhere` and the sorts keep the
        /// write, made after element 0 was answered.
        private static Expected writes(Member member, Receiver receiver) {
            if (receiver.pinned()) {
                return trapped(TrapKind.COLLECTION_BORROWED);
            }
            var written = switch (member.kind()) {
                case SEARCH -> "9234";
                case REMOVAL -> "92";
                case ASCENDING, DESCENDING -> "4329";
            };
            return printed(member, "", null, written);
        }

        private static String kept(Member member) {
            return switch (member.kind()) {
                case SEARCH -> UNCHANGED;
                case REMOVAL -> "12";
                case ASCENDING, DESCENDING -> "4321";
            };
        }

        private static Expected trapped(TrapKind kind) {
            return new Expected(kind, List.of(), UNCHANGED);
        }

        private static Expected printed(Member member, String saved, @Nullable String passed, String receiver) {
            var lines = new ArrayList<String>();
            if (passed != null) {
                lines.add(passed);
            }
            if (member.result() != null) {
                lines.add(member.result());
            }
            lines.add(receiver);
            lines.add(saved);
            return new Expected(null, lines, receiver);
        }
    }
}
