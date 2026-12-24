package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

class NativeCensusWiringTest {
	@Test
	void editorReportsCompletedBandsBetweenCensusStartAndFinish(@TempDir Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		var request = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false);
		// Straddle the native band boundary at z = 0 even on this small island.
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 2L << 30,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		var census = new ArrayList<Double>();
		var stop = new AtomicBoolean();
		assertThrows(CancellationException.class, () -> service.prepare(request, stop::get, event -> {
			if (event.stage() == Stage.CENSUS) {
				census.add(event.stageProgress());
				if (event.stageProgress() == 1) stop.set(true);
			}
			// Bound the run even if the entire census observer goes missing.
			if (event.stage() == Stage.EXCLUSION) stop.set(true);
		}));
		assertTrue(census.stream().anyMatch(done -> done > 0 && done < 1), () -> "Editor census bands " + census);
		assertEquals(0.0, census.getFirst());
		assertEquals(1.0, census.getLast());
	}
}
