package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.DeclarationOptions;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.StructDeclaration;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.testsuite.ScriptField;
import java.util.List;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// A declared class whose members give and take records declared or mapped as structs (milestone 4 design 8.2), for
/// the tests of the code that reads and builds them. The tests compile against them without loading the generated
/// classes. They
/// live in this package, which holds tests, since the engine checks that a record's package is open to script
/// class loaders, and Surefire opens only the packages of the tests it runs.
@NullMarked
public final class RecordFixtures {

    public static final DeclaredClass SURVEY = new DeclaredClass(Survey.class, "Survey");

    private RecordFixtures() {}

    /// Returns the definitions of an engine that declares `Survey`, maps `Mark` to `vec3` and declares `Plot` as a
    /// struct; `locate` and `settle` map [IllegalArgumentException].
    public static GlobalScope scope() {
        var survey = new DeclarationOptions.Builder(Survey.class);
        survey.mapException("locate", IllegalArgumentException.class);
        survey.mapException("settle", IllegalArgumentException.class);
        var structs = List.of(
                new StructDeclaration(Plot.class, StructDeclaration.Kind.STRUCT, "Plot"),
                new StructDeclaration(Mark.class, StructDeclaration.Kind.MAPPING, "vec3"));
        var definitions = new EngineDefinitions.Builder();
        definitions.declareClass(SURVEY);
        definitions.declareStruct("Plot");
        return new GlobalState(definitions.build(JavaClasses.of(List.of(survey.build()), structs))).scope();
    }

    /// A record mapped to `vec3`.
    ///
    /// @param x the first coordinate
    /// @param y the second coordinate
    /// @param z the third coordinate
    public record Mark(float x, float y, float z) {}

    /// A record declared as the struct `Plot`: a text, a nested record and a nullable one.
    ///
    /// @param label a label
    /// @param at where it is
    /// @param next where it goes, if anywhere
    public record Plot(String label, Mark at, @Nullable Mark next) {}

    /// A declared class whose members give and take records.
    public static final class Survey {

        /// A field of a record type.
        @ScriptField
        public Mark origin = new Mark(0, 0, 0);

        /// A nullable field of a record type.
        @ScriptField
        public @Nullable Mark waypoint;

        /// Creates a survey.
        public Survey() {}

        /// Creates a survey whose origin is `origin`.
        public Survey(Mark origin) {
            this.origin = origin;
        }

        /// Returns a survey whose origin is `origin`.
        public static Survey at(Mark origin) {
            return new Survey(origin);
        }

        /// Moves the origin to `target`.
        public void moveTo(Mark target) {
            origin = target;
        }

        /// Sets the waypoint, or clears it for `null`.
        public void aim(@Nullable Mark target) {
            waypoint = target;
        }

        /// Moves the origin to where `plot` is.
        public void survey(Plot plot) {
            origin = plot.at();
        }

        /// Moves the origin to `target` and returns its `x`.
        ///
        /// @throws IllegalArgumentException if `target` is at a negative `x`
        public float settle(Mark target) {
            if (target.x() < 0) {
                throw new IllegalArgumentException("negative");
            }
            origin = target;
            return target.x();
        }

        /// Returns a mark.
        public Mark mark() {
            return origin;
        }

        /// Returns a mark, or `null`.
        public @Nullable Mark maybeMark() {
            return waypoint;
        }

        /// Returns a plot.
        public Plot plot() {
            return new Plot("plot", origin, null);
        }

        /// Returns a mark for a name.
        ///
        /// @throws IllegalArgumentException if `name` is empty
        public Mark locate(String name) {
            if (name.isEmpty()) {
                throw new IllegalArgumentException("empty");
            }
            return origin;
        }
    }
}
