package be.imgn.script.testsuite;

import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.RuntimeHooks;

/// A hook that traces the charges of every metered VM a run creates on its thread (milestone 8 design 16.3,
/// `DeterminismTest`): after each charge of the execution budget or the allocation budget and each addition to the
/// depth, it folds the steps and the bytes left in the share and the depth into a fingerprint, so that two runs
/// with equal fingerprints charged the same amounts in the same order, and trapped at the same charge.
final class ChargeTrace implements RuntimeHooks.Hook {

    /// The multiplier of the fingerprint's polynomial hash, a large odd constant.
    private static final long MULTIPLIER = 0x9E37_79B9_7F4A_7C15L;

    private long fingerprint;
    private long charges;

    @Override
    public void reached(String point) {
        // A trace only follows the meters.
    }

    @Override
    public Meter newMeter() {
        return new Traced(this);
    }

    /// Returns the number of charges traced and their fingerprint.
    String fingerprint() {
        return charges + " charges, " + Long.toHexString(fingerprint);
    }

    private void fold(Meter meter) {
        charges++;
        fingerprint = (fingerprint * MULTIPLIER) + meter.stepsLeft();
        fingerprint = (fingerprint * MULTIPLIER) + meter.depth();
        fingerprint = (fingerprint * MULTIPLIER) + meter.bytesLeft();
    }

    /// The meter of a VM of a traced run: each charge folds the meter's state into the trace once it is made, or
    /// once it traps.
    private static final class Traced extends Meter {

        private final ChargeTrace trace;

        Traced(ChargeTrace trace) {
            this.trace = trace;
        }

        @Override
        public void enter(int weight, int depthWeight) {
            try {
                super.enter(weight, depthWeight);
            } finally {
                trace.fold(this);
            }
        }

        @Override
        public void allocate(long amount) {
            try {
                super.allocate(amount);
            } finally {
                trace.fold(this);
            }
        }

        @Override
        public void charge(int weight) {
            try {
                super.charge(weight);
            } finally {
                trace.fold(this);
            }
        }

        @Override
        public int chunk(int previous, int weight) {
            try {
                return super.chunk(previous, weight);
            } finally {
                trace.fold(this);
            }
        }

        @Override
        public void chargeIterations(long iterations, int weight) {
            try {
                super.chargeIterations(iterations, weight);
            } finally {
                trace.fold(this);
            }
        }

        @Override
        public int enterHost() {
            try {
                return super.enterHost();
            } finally {
                trace.fold(this);
            }
        }
    }
}
