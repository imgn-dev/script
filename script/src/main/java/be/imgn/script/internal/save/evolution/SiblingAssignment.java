package be.imgn.script.internal.save.evolution;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/// The assignment of the saved lambdas of one enclosing function to the current lambda literals of the function
/// it binds to, or of the saved declared handlers of one event in one module to the current ones (milestone 7
/// design B2, R2-S4, R2-m11), each side in source order. Computed once, whole, so that no saved lambda is bound
/// to its neighbour by an ordinal that an insertion shifted:
///
/// 1. **Exact**: a saved function and a current one of equal fingerprints and the same whole function type,
///    several of one fingerprint paired by rank in source order; first the saved ones that values hold with
///    the current ones that have a slot, then the others with what is left, so that a value never pairs with a
///    twin of identical code that has no value form.
/// 2. **Substitution**: each saved function left, with the current ones left of the same function type and
///    logical captures (with a slot if values hold it): **unique** when it has exactly one such candidate and
///    no other saved function left has it as a candidate; otherwise **ambiguous**, the saved and current ones
///    of a signature pairing by relative source order.
/// 3. Anything left has no partner.
///
/// Two saved functions never pair with one current function. Linear in the product of the two sides' sizes.
final class SiblingAssignment {

    private static final int NONE = -1;

    private final int[] partners;
    private final Kind[] kinds;
    private final boolean[] claimed;
    private final boolean[] otherType;

    private SiblingAssignment(int savedCount, int currentCount) {
        partners = new int[savedCount];
        Arrays.fill(partners, NONE);
        kinds = new Kind[savedCount];
        claimed = new boolean[currentCount];
        otherType = new boolean[savedCount];
    }

    /// Computes the assignment of `sides`.
    static SiblingAssignment of(Sides sides) {
        var assignment = new SiblingAssignment(sides.savedCount(), sides.currentCount());
        assignment.pairExactly(sides, true);
        assignment.pairExactly(sides, false);
        assignment.substitute(sides);
        assignment.noteOtherTypes(sides);
        return assignment;
    }

    /// Pairs, by rank, the saved functions left that values hold (`valued`) or that none holds with the current
    /// functions left of their fingerprint and type.
    private void pairExactly(Sides sides, boolean valued) {
        for (var saved = 0; saved < partners.length; saved++) {
            if (partners[saved] != NONE || sides.needsSlot(saved) != valued) {
                continue;
            }
            for (var current = 0; current < claimed.length; current++) {
                if (!claimed[current]
                        && fits(sides, saved, current)
                        && sides.savedFingerprint(saved) == sides.currentFingerprint(current)
                        && sides.sameType(saved, current)) {
                    pair(saved, current, Kind.EXACT);
                    break;
                }
            }
        }
    }

    private void substitute(Sides sides) {
        var candidates = new ArrayList<List<Integer>>();
        var claims = new int[claimed.length];
        for (var saved = 0; saved < partners.length; saved++) {
            var found = new ArrayList<Integer>();
            if (partners[saved] == NONE) {
                for (var current = 0; current < claimed.length; current++) {
                    if (!claimed[current] && isCandidate(sides, saved, current)) {
                        found.add(current);
                        claims[current]++;
                    }
                }
            }
            candidates.add(found);
        }
        for (var saved = 0; saved < partners.length; saved++) {
            var found = candidates.get(saved);
            var unique = found.size() == 1 && claims[found.getFirst()] == 1;
            for (var current : found) {
                if (!claimed[current]) {
                    pair(saved, current, unique ? Kind.UNIQUE : Kind.AMBIGUOUS);
                    break;
                }
            }
        }
    }

    /// Notes each saved function left without a partner for which a current function of its fingerprint has
    /// another type: why it is missing.
    private void noteOtherTypes(Sides sides) {
        for (var saved = 0; saved < partners.length; saved++) {
            for (var current = 0; current < claimed.length && partners[saved] == NONE; current++) {
                if (sides.savedFingerprint(saved) == sides.currentFingerprint(current)
                        && !sides.sameType(saved, current)) {
                    otherType[saved] = true;
                    break;
                }
            }
        }
    }

    private static boolean isCandidate(Sides sides, int saved, int current) {
        return fits(sides, saved, current) && sides.sameType(saved, current) && sides.sameCaptures(saved, current);
    }

    private static boolean fits(Sides sides, int saved, int current) {
        return !sides.needsSlot(saved) || sides.hasSlot(current);
    }

    private void pair(int saved, int current, Kind kind) {
        partners[saved] = current;
        kinds[saved] = kind;
        claimed[current] = true;
    }

    /// Returns the current function the saved function `saved` pairs with, or -1 if none.
    int partner(int saved) {
        return partners[saved];
    }

    /// Returns whether the saved function `saved`, which has no partner, has the fingerprint of a current
    /// function of another type.
    boolean hasFingerprintOfAnotherType(int saved) {
        return otherType[saved];
    }

    /// Returns how the saved function `saved`, which has a partner, is paired.
    Kind kind(int saved) {
        return kinds[saved];
    }

    /// How a saved function is paired.
    enum Kind {
        /// By fingerprint and type.
        EXACT,
        /// With its only candidate, which no other saved function claims.
        UNIQUE,
        /// By relative source order among several candidates or claimants.
        AMBIGUOUS
    }

    /// What the assignment compares of the two sides, saved functions and current ones each numbered from 0 in
    /// source order.
    interface Sides {

        int savedCount();

        int currentCount();

        long savedFingerprint(int saved);

        long currentFingerprint(int current);

        /// Returns whether values hold the saved function `saved`: it binds only to a current one with a slot.
        boolean needsSlot(int saved);

        /// Returns whether the current function `current` has a value form.
        boolean hasSlot(int current);

        /// Returns whether the two have the same whole function type.
        boolean sameType(int saved, int current);

        /// Returns whether the two have the same logical captures, by name and type.
        boolean sameCaptures(int saved, int current);
    }
}
