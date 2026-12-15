package be.imgn.script;

/// The two modes of an engine (milestone 8 design MS1), for the test classes that run in both
/// (`@ParameterizedClass @EnumSource(Metering.class)`, design 16, plan refinement 12): each builds its engines
/// through [#builder()].
public enum Metering {

    /// The default engine: no meter, no limit.
    UNMETERED {
        @Override
        public Engine.Builder builder() {
            return Engine.builder();
        }
    },

    /// A metered engine under [ResourceLimits#DEFAULT].
    METERED {
        @Override
        public Engine.Builder builder() {
            return Engine.builder().metering(true).limits(ResourceLimits.DEFAULT);
        }
    };

    /// Returns a new engine builder in this mode.
    public abstract Engine.Builder builder();
}
