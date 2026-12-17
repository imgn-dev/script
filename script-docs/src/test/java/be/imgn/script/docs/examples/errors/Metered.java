package be.imgn.script.docs.examples.errors;

import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.docs.Fixture;

/// A metered engine whose VMs have an execution budget of 100,000 steps per call and lists of at most 1,000
/// elements.
final class Metered implements Fixture {

    @Override
    public Engine engine() {
        return Engine.builder()
                .metering(true)
                .limits(ResourceLimits.DEFAULT.withExecutionBudget(100_000).withMaxCollectionLength(1_000))
                .build();
    }
}
