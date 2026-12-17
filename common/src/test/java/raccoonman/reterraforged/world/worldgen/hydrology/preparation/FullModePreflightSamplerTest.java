package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FullModePreflightSamplerTest {
	@TempDir Path directory;

	@Test
	void lookaheadNeedsASpareWorkerAndAnUnmeteredSingleIsland() throws Exception {
		var store = FluvialPreparationServiceTest.store(this.directory);
		assertNull(new FluvialPreparationService(store, 1).preflightSamplers(1));
		var parallel = new FluvialPreparationService(store, 2);
		try (var single = parallel.preflightSamplers(1); var neighbors = parallel.preflightSamplers(2)) {
			assertNotNull(single);
			assertNull(neighbors);
		}
	}
}
