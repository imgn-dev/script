package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The refusals of a VM's uses (milestone 7 design 3.2, 10.3), which [HostEntryState] keeps in one field (milestone 9
/// design 9, P3): an exclusive VM refuses every use until its phase ends, a failed one for good, with the failure's
/// message, whatever exclusive phase ends after it.
class HostEntryRefusalTest {

    private static final String EXCLUSIVE = "the VM cannot be used while it is saved, restored or reloaded";

    private final HostEntryState state = new HostEntryState(new ReturnRegisters(), new PinStack(), List::of);

    @Test
    void anExclusiveVmRefusesEveryUseUntilItsPhaseEnds() {
        state.setExclusive(true);

        assertThatThrownBy(state::requireUsable)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(EXCLUSIVE);
        assertThatThrownBy(state::enter).hasMessage(EXCLUSIVE);
        assertThatThrownBy(() -> state.requireBetweenCalls("between calls")).hasMessage("between calls");
        assertThatThrownBy(state::beginTransaction).hasMessage("a transaction can start only between calls");
        assertThatCode(state::requireNotFailed).doesNotThrowAnyException();

        state.setExclusive(false);

        assertThatCode(state::requireUsable).doesNotThrowAnyException();
        assertThatCode(() -> state.requireBetweenCalls("between calls")).doesNotThrowAnyException();
    }

    @Test
    void aFailedVmRefusesEveryUseWithItsFailureWhateverPhaseEndsAfterIt() {
        state.setExclusive(true);
        state.markFailed("the restore failed");

        state.setExclusive(false);

        assertThatThrownBy(state::requireUsable).hasMessage("the restore failed");
        assertThatThrownBy(state::requireNotFailed).hasMessage("the restore failed");
        assertThatThrownBy(() -> state.requireBetweenCalls("between calls")).hasMessage("the restore failed");
        assertThatThrownBy(state::beginTransaction).hasMessage("the restore failed");
        state.setExclusive(true);
        assertThatThrownBy(state::enter).hasMessage("the restore failed");
    }
}
