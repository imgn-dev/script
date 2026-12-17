package be.imgn.script.benchmarks;

/// The Java baseline of [CoroutineBenchmark#tick()]: the coroutine `loop`, which adds its parameter to a total each
/// time it resumes, written by hand as a state machine, as a Java game would write it without coroutines, and a
/// scheduler that resumes each machine in start order once per tick.
final class JavaStateMachine {

    private static final int STARTED = 0;
    private static final int WAITING = 1;

    private final int increment;
    private int state = STARTED;

    private JavaStateMachine(int increment) {
        this.increment = increment;
    }

    /// Runs the machine to its next suspension and returns what it adds to the total.
    int resume() {
        if (state == STARTED) {
            state = WAITING;
            return 0;
        }
        return increment;
    }

    /// The machines of a tick, in start order, and the total they add to.
    static final class Scheduler {

        private final JavaStateMachine[] machines;
        private int total;

        private Scheduler(JavaStateMachine[] machines) {
            this.machines = machines;
        }

        /// Returns a scheduler of `count` machines, each run to its first suspension.
        static Scheduler of(int count) {
            var machines = new JavaStateMachine[count];
            for (var index = 0; index < count; index++) {
                machines[index] = new JavaStateMachine(1);
                machines[index].resume();
            }
            return new Scheduler(machines);
        }

        /// Resumes every machine once and returns the total.
        int tick() {
            for (var machine : machines) {
                total += machine.resume();
            }
            return total;
        }
    }
}
