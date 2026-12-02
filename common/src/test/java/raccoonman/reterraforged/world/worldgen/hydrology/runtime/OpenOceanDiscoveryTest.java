package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

/**
 * Review B M3, reviewer B's ocean probe as a gate: discovering one open-ocean 16-block cell (no LAND within 768 blocks) costs
 * about the same number of terrain samples after 200 distinct far cells as cold. Before the fix the source's caches stopped
 * caching once full and each such cell cost 1.85 million samples from the 36th cell on.
 */
class OpenOceanDiscoveryTest {
	private static final AtomicLong SAMPLES = new AtomicLong();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	static boolean island(int x, int z) {
		SAMPLES.incrementAndGet();
		return Math.abs(x) <= 160 && Math.abs(z) <= 160;
	}

	@Test
	void farOceanCellsStayNearTheColdCostAfterTwoHundredCells() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var source = new CanonicalLandmassSource(preset, 42, CanonicalWorldFixture.context(preset, 42, OpenOceanDiscoveryTest::island, new AtomicInteger()),
			CanonicalWorldFixture.preparation(preset, 42, () -> 2L << 30, OpenOceanDiscoveryTest::island, new AtomicInteger()));
		try {
			long cold = 0, worst = 0;
			for (int i = 0; i < 200; i++) {
				int cx = (20_000 + 4000 * i) / 16, cz = 30_000 / 16;
				long before = SAMPLES.get();
				var found = source.discoverCell(cx, cz, 0);
				long used = SAMPLES.get() - before;
				assertEquals(0, found.plans().size(), "open ocean has no landmass");
				if (i == 0) cold = used;
				else worst = Math.max(worst, used);
			}
			long before = SAMPLES.get();
			source.discoverCell((20_000 + 4000 * 199) / 16 + 1, 30_000 / 16, 0);
			long adjacent = SAMPLES.get() - before;
			System.out.printf("M3 open ocean: cold %d samples, worst of cells 2..200 %d, adjacent %d%n", cold, worst, adjacent);
			assertTrue(cold > 0 && cold < 10_000, "cold open-ocean cell: " + cold);
			assertTrue(worst <= 2 * cold, "far ocean cells stay near the cold figure: worst " + worst + ", cold " + cold);
			assertTrue(adjacent <= 2 * cold, "the neighbouring cell: " + adjacent);
		} finally {
			source.close();
		}
	}
}
