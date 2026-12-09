package be.imgn.script.internal.java;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/// Classes whose static initialisers record that they ran, so the tests can check that building an engine
/// initialises its declared classes, in declaration order.
public final class InitialisationFixtures {

    /// The simple names of the classes whose static initialisers ran, in that order.
    public static final List<String> INITIALISED = new CopyOnWriteArrayList<>();

    private InitialisationFixtures() {}

    /// Records its initialisation.
    public static final class First {

        static {
            INITIALISED.add("First");
        }
    }

    /// Records its initialisation.
    public static final class Second {

        static {
            INITIALISED.add("Second");
        }
    }

    /// Fails its initialisation.
    public static final class Failing {

        public static final int VALUE = fail();

        private static int fail() {
            throw new IllegalStateException("the static initialiser failed");
        }
    }
}
