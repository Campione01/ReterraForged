package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

class SpawnPreparationLogTest {
	private final List<String> lines = new ArrayList<>();
	private final SpawnPreparationLog log = new SpawnPreparationLog(this.lines::add);
	private long elapsedMillis;

	private void advance(long millis, double total) {
		this.elapsedMillis += millis;
		var stage = total == 1.0 ? Stage.READY : Stage.EVOLUTION;
		this.log.accept(new FluvialPreparationProgress(1, 1, stage, 1.0, total, this.elapsedMillis, 12_345L));
	}

	@Test
	void spacesLinesFromTheLastReportAndHoldsThePercentOnRetry() {
		advance(29_999, 0.1);
		assertTrue(this.lines.isEmpty());
		advance(1, 0.129);
		advance(29_999, 0.3);
		advance(100_900, 0.459);
		advance(29_999, 0.55);
		advance(1, 0.2);
		assertEquals(List.of(
			"Preparing the REALISTIC spawn island: 12 % after 30 seconds",
			"Preparing the REALISTIC spawn island: 45 % after 160 seconds",
			"Preparing the REALISTIC spawn island: 45 % after 190 seconds"
		), this.lines);
	}

	@Test
	void leavesCompletionToTheInstallationLog() {
		advance(30_000, 0.999);
		advance(30_000, 1.0);
		assertEquals(List.of("Preparing the REALISTIC spawn island: 99 % after 30 seconds"), this.lines);
	}
}
