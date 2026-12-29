package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.SnowCaps;

/** Whether a summit is small follows from its place alone, whoever has asked before and from whichever thread. */
class WorldLookupSummitsTest {
	/** Windows of 32 quarts along a side of the area: half as many again as the table has, so that places share a slot. */
	private static final int SIDE = 12;
	private static final int WINDOW = 32, THREADS = 4, AREAS = 12;

	@Test
	void theAnswerIsThatOfThePlaceWhoeverAskedBefore() throws Exception {
		TestContexts.bootstrapMinecraft();
		var context = TestContexts.cached(42);
		try (var pool = Executors.newFixedThreadPool(THREADS)) {
			var windows = new ArrayList<SnowCaps.Direct>();
			int small = 0;
			for (int area = 0; small == 0 && area < AREAS; area++) {
				windows.clear();
				for (int i = 0; i < SIDE * SIDE; i++) {
					var window = SnowCaps.Direct.make(context.lookup.getHeightmap(), (area * SIDE + i % SIDE - SIDE / 2) * WINDOW, (i / SIDE - SIDE / 2) * WINDOW, false);
					windows.add(window);
					for (int at = 0; at < WINDOW * WINDOW; at++) if (window.caps().small(window.left() + at % WINDOW, window.top() + at / WINDOW)) small++;
				}
			}
			assertTrue(small > 0, "land without a small summit proves nothing");

			List<Future<?>> asked = new ArrayList<>();
			for (int thread = 0; thread < THREADS; thread++) {
				int first = thread * 31;
				asked.add(pool.submit(() -> {
					for (int i = 0; i < windows.size(); i++) {
						var window = windows.get((first + i * 5) % windows.size());
						for (int at = 0; at < WINDOW * WINDOW; at++) {
							int x = window.left() + at % WINDOW, z = window.top() + at / WINDOW;
							assertEquals(window.caps().small(x, z), context.lookup.smallSummit(x, z), () -> x + ", " + z);
						}
					}
				}));
			}
			for (var answer : asked) answer.get();
		} finally {
			context.close();
		}
	}
}
