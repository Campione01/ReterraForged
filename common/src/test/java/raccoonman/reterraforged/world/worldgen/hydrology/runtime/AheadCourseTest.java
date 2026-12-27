package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead.Player;

class AheadCourseTest {
	@Test
	void theFirstTouchOfTheMovingDiscOrdersSitesAndIncludesTheSeaReach() {
		var course = StartAhead.course(new Player(0, 0, 78, 0, 256));
		var sites = StartAhead.sites(course, LocalSeaRules.PROVISIONAL.trigger());
		assertEquals(new StartAhead.Site(0, 0, 0, 0), sites.getFirst());
		// A directly approached site is needed before a closer one almost abeam at the edge of the corridor.
		var centre = sites.stream().filter(s -> s.x() == 12 && s.z() == 0).findFirst().orElseThrow();
		var edge = sites.stream().filter(s -> s.x() == 9 && s.z() == 7).findFirst().orElseThrow();
		assertTrue(edge.distance() < centre.distance());
		assertTrue(sites.indexOf(centre) < sites.indexOf(edge));
		assertTrue(sites.stream().anyMatch(s -> s.x() == 35 && s.z() == 0));
		assertTrue(sites.stream().noneMatch(s -> s.x() > 35));
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_S6_PRESET", matches = ".+")
	void firstContainingCourseFindsTheSameOwnerWithoutTheCellSurvey() throws Exception {
		TestContexts.bootstrapMinecraft();
		var json = JsonParser.parseString(Files.readString(Path.of(System.getenv("RTF_S6_PRESET"))));
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = true;
		// S6.tsv 06:36:49, eastbound, view distance 16 chunks. No chunk or solver asks for the target.
		var course = StartAhead.course(new Player(33333, 36500, 77.6, 0, 16 * 16));
		Result before = locate(preset, course, false);
		Result after = locate(preset, course, true);
		assertEquals(before.id, after.id);
		assertTrue(before.cells > 0);
		assertEquals(0, after.cells);
		assertTrue(after.sites > 0);
		assertTrue(after.grid < before.cells * 256L + before.grid);
	}

	private static Result locate(Preset preset, LazyFluvialOverlay.Wanted course, boolean coarse) throws Exception {
		var noise = TestContexts.noise(preset);
		var preparation = new LandmassPreparation(preset, noise, 42L, true);
		var probe = GeneratorContext.makeUncached(preset.copy(), noise, 42L, 3, 0, 2, null);
		var source = new CanonicalLandmassSource(preset, 42L, probe, preparation);
		var flight = new Flight(source, preparation, coarse);
		try (var overlay = new LazyFluvialOverlay(source.bitmap(), flight, LocalSeaRules.PROVISIONAL, 256,
				Exploration.inMemory(1).withKeeper(flight))) {
			overlay.enqueue(course);
			TestDeadlines.await(() -> overlay.pendingRequests() == 0, 300, TimeUnit.SECONDS, "course lookup");
			Result result = flight.result;
			assertNotNull(result, "no plan for 41472,36864");
			return result;
		}
	}

	private record Result(String id, int cells, int sites, long grid) {}

	// Compare the original cell path and coarse hints in the same locator, each with a fresh topology.
	private static final class Flight implements LandmassSource, LandmassKeeper {
		private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
		private final CanonicalLandmassSource source;
		private final LandmassPreparation preparation;
		private final boolean coarse;
		private long startCpu, startWall;
		private int cells, sites;
		private volatile Result result;

		Flight(CanonicalLandmassSource source, LandmassPreparation preparation, boolean coarse) {
			this.source = source;
			this.preparation = preparation;
			this.coarse = coarse;
		}

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return this.source.discoveryCellSize(); }
		@Override public void samplingWorkers(int workers) { this.source.samplingWorkers(workers); }
		@Override public List<Plan> locate(int x, int z) { throw new AssertionError("legacy grid"); }

		@Override public CoarseHints coarseHints() {
			this.startWall = System.nanoTime();
			this.startCpu = this.threads.getCurrentThreadCpuTime();
			if (!this.coarse) return null;
			var hints = this.source.coarseHints();
			return (x, z, discarded, checkpoint) -> {
				if (this.result != null) throw new CancellationException();
				this.sites++;
				return hints.locate(x, z, discarded, checkpoint);
			};
		}

		@Override public CellDiscovery discoverCell(int x, int z, int reach, BooleanSupplier discarded) {
			if (this.result != null) throw new CancellationException();
			this.cells++;
			return this.source.discoverCell(x, z, reach, discarded);
		}

		@Override public Kept recall(Plan plan) {
			if (plan.startBlockX() == 41472 && plan.startBlockZ() == 36864) {
				long cpu = this.threads.getCurrentThreadCpuTime() - this.startCpu;
				long wall = System.nanoTime() - this.startWall;
				var topology = this.preparation.topology();
				this.result = new Result(plan.id(), this.cells, this.sites, topology.gridTerrainSamples());
				// No attached store, so normalCell always misses and every exact cell requests all 16 x 16 columns.
				System.out.printf(Locale.ROOT, "S6 %s owner=%s sites=%d cells=%d exactColumns=%d gridSamples=%d floods=%d locatorCPU=%.3fs wall=%.3fs%n",
					this.coarse ? "coarse" : "exact", plan.id(), this.sites, this.cells, 256L * this.cells,
					this.result.grid, this.source.geodesicBuilds(), cpu / 1e9, wall / 1e9);
			}
			return new Kept(null, new Refused("TEST", "discovery only"), false, true, 0, null, 0);
		}

		@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("solve"); }
		@Override public Kept keep(Plan plan, int budget, Computed result, int workers) { throw new AssertionError("keep"); }
		@Override public Kept refuse(Plan plan, int budget, Refused refusal) { throw new AssertionError("refuse"); }
		@Override public void close() { this.source.close(); }
	}
}
