package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

class LandmassWorkControlTest {
	@Test
	void existingSourcesDoNotOptIntoSuspensionImplicitly() {
		assertFalse(new SyntheticLandmasses().supportsInPlaceSuspension());
	}

	@Test
	void unwatchedWorkHasLiveCheckpointsAndDefaultOrExplicitJavaPriority() {
		LandmassSource.Work defaults = LandmassSource.Work.of(1234, 3);
		assertEquals(1234, defaults.nodeBudget());
		assertEquals(3, defaults.checkpoint(false));
		assertEquals(3, defaults.checkpoint(true));
		assertEquals(4, defaults.threadPriority());
		assertFalse(defaults.cancelled());
		LandmassSource.Work explicit = LandmassSource.Work.of(4321, 7, 2);
		assertEquals(7, explicit.checkpoint(true));
		assertEquals(2, explicit.threadPriority());
		assertThrows(IllegalArgumentException.class, () -> LandmassSource.Work.of(1234, 3, 11));
	}

	@Test
	void defaultCheckpointHonorsLegacyCancellation() {
		LandmassSource.Work cancelled = new LandmassSource.Work() {
			@Override
			public int nodeBudget() {
				return 1234;
			}

			@Override
			public int workers() {
				return 3;
			}

			@Override
			public boolean cancelled() {
				return true;
			}

			@Override
			public void progress(String stage, double fraction) {
			}
		};
		assertThrows(CancellationException.class, () -> cancelled.checkpoint(false));
		assertThrows(CancellationException.class, () -> cancelled.checkpoint(true));
	}
}
