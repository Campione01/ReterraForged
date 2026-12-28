package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/** The census steps that moved from the coordinator to the workers, against the walk the coordinator used to make. */
class NativeCensusHeadTest {
	private static final int[] WORKERS = {1, 16};
	private static final long IDLE_BYTES = 16L << 20;
	private static final ArtifactFingerprint PRESET = ArtifactFingerprint.hashUtf8("census head");

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	/** The control walk as it was on one thread: height, ownership and drivers of one control after the other. */
	private static String serialControls(PreparationLattice lattice, NativeAdaptiveTerrain terrain, long seed) {
		int x0 = Math.floorDiv(lattice.originX(), 64) * 64, z0 = Math.floorDiv(lattice.originZ(), 64) * 64;
		int width = Math.ceilDiv(lattice.maxX() - x0, 64) + 1, height = Math.ceilDiv(lattice.maxZ() - z0, 64) + 1;
		var digest = ArtifactFingerprint.sha256();
		var bytes = ByteBuffer.allocate(Long.BYTES + 6 * Integer.BYTES);
		byte[] key = terrain.domainKey().getBytes(StandardCharsets.UTF_8);
		digest.update("raccoonman.reterraforged/fluvial/native-material-controls/v1".getBytes(StandardCharsets.US_ASCII));
		digest.update(PRESET.bytes());
		bytes.putLong(seed).putInt(64).putInt(x0).putInt(z0).putInt(width).putInt(height).putInt(key.length);
		digest.update(bytes.array(), 0, bytes.position());
		digest.update(key);
		var sample = new FluvialDriverSampler.Sample();
		var cell = new Cell();
		int owned = 0;
		for (int row = 0; row < height; row++) {
			for (int column = 0; column < width; column++) {
				int x = x0 + column * 64, z = z0 + row * 64;
				boolean belongs = terrain.sample(x, z).owned();
				if (belongs) {
					FluvialDriverSampler.sample(terrain.heightmap(), cell, x, z, sample);
					owned++;
				}
				bytes.clear();
				bytes.put((byte) (belongs ? 1 : 0)).putInt(belongs ? sample.terrainClass() : 0)
					.putInt(belongs ? Float.floatToRawIntBits(sample.moisture()) : 0);
				digest.update(bytes.array(), 0, bytes.position());
			}
		}
		assertTrue(owned > 0 && owned < width * height);
		return ArtifactFingerprint.ofBytes(digest.digest()).value();
	}

	private static CanonicalLandmassResolver.Scope scope(CanonicalLandmassResolver resolver, Preset preset, long seed, TerrainSurfaceSampler sampler) {
		return resolver.scope(new IslandDomainResolver.Request(seed, IslandDomainFingerprint.from(preset), 0, 0, sampler, () -> false, ignored -> {}));
	}

	private static HydrologyDomainDescriptor owner(CanonicalLandmassResolver.Scope scope, int x, int z) {
		return assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(x, z)).descriptor();
	}

	@Test
	void theControlsOfARealCoastMatchTheSerialWalk() {
		int seed = 1189627736;
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var world = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 3, 0, 2, null);
		try {
			var map = world.generator.getHeightmap();
			var sampler = TerrainSurfaceSampler.heightmap(map);
			// Off the coastal windows on both axes, over two coasts and the sea between them.
			var lattice = new PreparationLattice(-4672, 1600, 16, 180, 140, true);
			var serial = scope(new CanonicalLandmassResolver(), preset, seed, sampler);
			var descriptor = owner(serial, -3072, 3328);
			String expected;
			try (var terrain = new NativeAdaptiveTerrain(map, descriptor, serial, SolveControl.NONE, 1, null, null)) {
				expected = serialControls(lattice, terrain, seed);
			}
			for (int workers : WORKERS) {
				var scope = scope(new CanonicalLandmassResolver(), preset, seed, sampler);
				owner(scope, -3072, 3328);
				var serialBits = serial.cache().landBits();
				var aheadBits = scope.cache().landBits();
				try (var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, SolveControl.NONE, workers, null, null)) {
					terrain.ownerTerrain((x, z, sample) -> {
						sampler.sample(x, z, sample);
						int gx = x / CanonicalLandmassResolver.CONNECTION_SPACING;
						int gz = z / CanonicalLandmassResolver.CONNECTION_SPACING;
						// Each tile has one writer. Only the two test cursors are shared between tiles.
						synchronized (aheadBits) {
							assertEquals(-1, aheadBits.peek(gx, gz), "look-ahead must not reread a known site");
							assertEquals(sample.land() ? 1 : 0, serialBits.peek(gx, gz), "same site and LAND bit as the serial walk");
						}
					}, IDLE_BYTES);
					assertEquals(expected, NativeAdaptiveDriverControls.build(lattice, terrain, seed, PRESET, SolveControl.NONE).sha256());
				}
				// On this coast the serial flood answers 8,192 sites by square proofs before asking for heights.
				assertSameLabels(serial, scope, 8_192);
			}
		} finally {
			world.close();
		}
	}

	private static void assertSameLabels(CanonicalLandmassResolver.Scope expected, CanonicalLandmassResolver.Scope actual) {
		assertSameLabels(expected, actual, 0);
	}

	private static void assertSameLabels(CanonicalLandmassResolver.Scope expected, CanonicalLandmassResolver.Scope actual, int serialProofSavings) {
		assertEquals(expected.cache().ownerships().stream().map(labels -> labels.key()).toList(),
			actual.cache().ownerships().stream().map(labels -> labels.key()).toList());
		assertEquals(expected.cache().landTiles(), actual.cache().landTiles(), "the look-ahead stays inside the regions the floods read");
		assertEquals(expected.cache().geodesicStats().samples(), actual.cache().geodesicStats().samples(), "same classified sites, including proofs");
		assertEquals(expected.cache().gridTerrainSamples() + serialProofSavings, actual.cache().gridTerrainSamples());
	}

	@Test
	void theFirstRefusalInRowOrderIsReported() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var lattice = new PreparationLattice(-256, -256, 16, 97, 73, true);
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 64 && Math.abs(z) <= 64 || x >= 512 && x <= 1024 && z >= 128 && z <= 640;
		// The foreign region passes the limit at its first control (512, 128). A hole before or after it changes the answer.
		for (int[] hole : new int[][] {{640, 64}, {-128, 192}}) {
			var world = CanonicalWorldFixture.context(preset, 42, (x, z, cell, water) -> {
				boolean dry = CanonicalWorldFixture.flat(land).apply(x, z, cell, water);
				if (x == hole[0] && z == hole[1] || x == 1088 && z == 704) cell.height = Float.NaN;
				return dry;
			}, new AtomicInteger());
			try {
				var map = world.generator.getHeightmap();
				var sampler = TerrainSurfaceSampler.heightmap(map);
				var resolver = new CanonicalLandmassResolver(new CanonicalLandmassResolver.Limits(400, 100_000));
				String expected = null;
				for (int workers : new int[] {0, 1, 16}) {
					var scope = scope(resolver, preset, 42, sampler);
					var descriptor = owner(scope, 0, 0);
					try (var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, SolveControl.NONE, Math.max(1, workers), null, null)) {
						terrain.ownerTerrain(sampler, IDLE_BYTES);
						String message = assertThrows(Refusal.class, workers == 0 ? () -> serialControls(lattice, terrain, 42)
							: () -> NativeAdaptiveDriverControls.build(lattice, terrain, 42, PRESET, SolveControl.NONE)).getMessage();
						if (workers == 0) expected = message;
						else assertEquals(expected, message);
					}
				}
				assertTrue(expected.contains(hole[1] < 128 ? "640, 64" : "512, 128"), expected);
			} finally {
				world.close();
			}
		}
	}

	/** The heightmap with a climate that gives one block no moisture. Its height and ownership stay readable. */
	private static Heightmap dryAt(GeneratorContext world, Preset preset, int blockX, int blockZ) {
		var map = world.generator.getHeightmap();
		var climate = map.climate();
		var module = new ClimateModule(new Seed(42), map.continent(), map.controlPoints(), preset.climate(), map.levels()) {
			@Override
			public void apply(Cell cell, float x, float z, float originalX, float originalZ, boolean mask) {
				super.apply(cell, x, z, originalX, originalZ, mask);
				if (originalX == blockX && originalZ == blockZ) cell.moisture = Float.NaN;
			}
		};
		return new Heightmap(map.terrain(), map.region(), map.continent(),
			new Climate(climate.randomSeed(), climate.offsetX(), climate.offsetZ(), climate.offsetDistance(), climate.levels(), module),
			map.levels(), map.controlPoints(), map.terrainFrequency(), map.beachNoise(), map.fakeWaterBiomeResolver());
	}

	@Test
	void aDriverFailureIsReportedBeforeALaterRefusalOnly() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var lattice = new PreparationLattice(-256, -256, 16, 97, 73, true);
		// The foreign region is refused at its first control (512, 128). The own island has controls in rows before and after it.
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 64 && z >= -64 && z <= 192 || x >= 512 && x <= 1024 && z >= 128 && z <= 640;
		var world = CanonicalWorldFixture.context(preset, 42, land, new AtomicInteger());
		try {
			var sampler = TerrainSurfaceSampler.heightmap(world.generator.getHeightmap());
			for (int dryZ : new int[] {64, 192}) {
				var map = dryAt(world, preset, 0, dryZ);
				var resolver = new CanonicalLandmassResolver(new CanonicalLandmassResolver.Limits(400, 100_000));
				RuntimeException expected = null;
				for (int workers : new int[] {0, 1, 16}) {
					var scope = scope(resolver, preset, 42, sampler);
					var descriptor = owner(scope, 0, 0);
					try (var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, SolveControl.NONE, Math.max(1, workers), null, null)) {
						terrain.ownerTerrain(sampler, IDLE_BYTES);
						var failure = assertThrows(RuntimeException.class, workers == 0 ? () -> serialControls(lattice, terrain, 42)
							: () -> NativeAdaptiveDriverControls.build(lattice, terrain, 42, PRESET, SolveControl.NONE));
						if (workers == 0) expected = failure;
						assertEquals(expected.getClass(), failure.getClass());
						assertEquals(expected.getMessage(), failure.getMessage());
					}
				}
				if (dryZ < 128) assertEquals("Fluvial driver sample is non-finite", expected.getMessage());
				else assertTrue(assertInstanceOf(Refusal.class, expected).getMessage().contains("512, 128"), expected.getMessage());
			}
		} finally {
			world.close();
		}
	}

	@Test
	void theFloodOfALargeNeighbourFindsItsLandReadUpToTheIdleBytes() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		// One node wide lines every 512 blocks: more tiles than the shared look-ahead holds, with little land in each.
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 64 && Math.abs(z) <= 64
			|| x >= 1024 && x < 1024 + 34 * 512 && Math.abs(z) < 17 * 512 && (Math.floorMod(x, 512) < 16 || Math.floorMod(z, 512) < 16);
		var world = CanonicalWorldFixture.context(preset, 42, land, new AtomicInteger());
		try {
			var map = world.generator.getHeightmap();
			var sampler = TerrainSurfaceSampler.heightmap(map);
			var lattice = new PreparationLattice(-256, -256, 16, 97, 73, true);
			var serial = scope(new CanonicalLandmassResolver(), preset, 42, sampler);
			var descriptor = owner(serial, 0, 0);
			String expected;
			try (var terrain = new NativeAdaptiveTerrain(map, descriptor, serial, SolveControl.NONE, 1, null, null)) {
				expected = serialControls(lattice, terrain, 42);
			}
			assertTrue(serial.cache().landTiles() > LandBitPrefetch.SHARED_TILES, serial.cache().landTiles() + " tiles");
			for (long idle : new long[] {IDLE_BYTES, 64 * LandBitPrefetch.TILE_BYTES, 0}) {
				var scope = scope(new CanonicalLandmassResolver(), preset, 42, sampler);
				owner(scope, 0, 0);
				var samples = new ArrayList<Long>();
				scope.cache().probeFloods(stage -> {
					if (stage == FloodStage.CLAIMED_FIRST || stage == FloodStage.SEARCHED) samples.add(scope.cache().gridTerrainSamples());
				});
				try (var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, SolveControl.NONE, 16, null, null)) {
					terrain.ownerTerrain(sampler, idle);
					assertEquals(expected, NativeAdaptiveDriverControls.build(lattice, terrain, 42, PRESET, SolveControl.NONE).sha256());
				}
				assertSameLabels(serial, scope);
				assertEquals(2, samples.size(), "one neighbour is flooded");
				long byTheFlood = samples.get(1) - samples.get(0);
				if (idle == IDLE_BYTES) assertEquals(0, byTheFlood, "land read by the flood itself");
				else assertTrue(byTheFlood > 0, "land read ahead beyond " + idle + " idle bytes");
			}
		} finally {
			world.close();
		}
	}

	/** The bands against the resolver's own answer for each column, which goes no step of their way. */
	@Test
	void everyColumnOfABandIsWhatTheResolverFindsForIt() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		// One island with two owners around the coarse nodes 0 and 512, for 256 between them is water. The owner changes
		// between the anchors 256 and 272. In the northern half water fills the first column of a tile there, 268, so that
		// 265 to 267 reach only the farther anchor. A winding line of water passes every offset from an anchor and from a
		// tile's edge, and straight cuts end in rows.
		CanonicalWorldFixture.Land land = (x, z) -> x >= -40 && x <= 560 && Math.abs(z) <= 160
			&& (x != 256 || z != 0) && (x != 268 || z >= 0) && x != 220 + Math.floorDiv(z, 5)
			&& (x >= 108 && x < 140 || x > 250 || Math.floorMod(x, 24) != 5 || Math.floorMod(z, 40) >= 30);
		var world = CanonicalWorldFixture.context(preset, 42, land, new AtomicInteger());
		try {
			var map = world.generator.getHeightmap();
			var bounds = new Bounds(76, -145, 332, 147);
			// All of it is land. It holds the paths of one quarter of one tile, the columns 108 to 123 of the rows -49 to -34.
			NativeCensusTile.DryBox dry = (x0, z0, x1, z1) -> x0 >= 108 && z0 >= -49 && x1 <= 129 && z1 <= -31;
			var scope = scope(new CanonicalLandmassResolver(), preset, 42, TerrainSurfaceSampler.heightmap(map));
			var descriptor = owner(scope, 0, 0);
			for (int workers : WORKERS) {
				try (var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, SolveControl.NONE, workers, null, null, CensusMode.PROOF)) {
					var census = terrain.census(bounds);
					int[] kinds = new int[Kind.values().length];
					for (int from = bounds.z0(); from < bounds.z1();) {
						int to = Math.min(bounds.z1(), from + 256 - Math.floorMod(from, 256));
						census.sampleBand(from, to, true, dry);
						for (int z = from; z < to; z++) {
							for (int x = bounds.x0(); x < bounds.x1(); x++) {
								var column = terrain.sample(x, z);
								int atX = x, atZ = z;
								assertEquals(column.kind(), census.kindAt(x, z), () -> workers + " workers at " + atX + ", " + atZ);
								assertEquals(column.unattached(), census.unattachedAt(x, z), () -> workers + " workers at " + atX + ", " + atZ);
								kinds[column.kind().ordinal()]++;
							}
						}
						from = to;
					}
					assertEquals(16 * 16, census.metrics.dryOwnedColumns, "one proven quarter");
					for (var kind : List.of(Kind.SEA, Kind.OWNED, Kind.FOREIGN)) assertTrue(kinds[kind.ordinal()] > 400, kind + " columns");
				}
			}
		} finally {
			world.close();
		}
	}

	private record Census(String coverage, String metrics, List<Long> pins, Object volumes, Object costs, int scopeSamples) {}

	@Test
	void fringeAndPinsReadByTheWorkersKeepEveryAnswerAndCount() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		// Narrow cuts put water between a column and its anchor on both sides of the band edges. The specks hold no anchor.
		CanonicalWorldFixture.Land land = (x, z) -> {
			boolean cut = Math.floorMod(x, 24) == 5 && Math.floorMod(z, 40) < 30;
			if (Math.abs(x) <= 200 && Math.abs(z) <= 300 || x >= 300 && x <= 460 && z >= -100 && z <= 200) return !cut;
			return Math.floorMod(x, 64) >= 5 && Math.floorMod(x, 64) <= 7 && Math.floorMod(z, 64) >= 5 && Math.floorMod(z, 64) <= 7;
		};
		var reads = new AtomicInteger();
		var world = CanonicalWorldFixture.context(preset, 42, (x, z) -> {
			reads.incrementAndGet();
			return land.land(x, z);
		}, new AtomicInteger());
		try {
			var map = world.generator.getHeightmap();
			var lattice = new PreparationLattice(-301, -401, 12, 67, 66, true);
			var expected = this.census(map, preset, lattice, false, 1, reads);
			assertTrue(expected.metrics().matches(".* fullProjections=[1-9].* closedMisses=[1-9].*"), expected.metrics());
			assertTrue(expected.pins().size() > 100);
			for (int workers : WORKERS) {
				var actual = this.census(map, preset, lattice, true, workers, reads);
				assertEquals(expected.coverage(), actual.coverage());
				assertEquals(expected.metrics(), actual.metrics());
				assertEquals(expected.pins(), actual.pins());
				assertEquals(expected.volumes(), actual.volumes());
				assertEquals(expected.costs(), actual.costs());
				assertTrue(actual.scopeSamples() < expected.scopeSamples() / 2, "the coordinator's scope still searched the fringe");
			}
		} finally {
			world.close();
		}
	}

	/** Pauses at every fortieth probe. The waiting coordinator lets the solve go on with another allowance. */
	private static final class Pausing implements LiveSolveControl {
		private static final int[] ALLOWANCES = {3, 1, 16};
		private final AtomicInteger reads, probes = new AtomicInteger();
		private volatile int allowance = 16;
		private volatile boolean paused;
		private int pauses, readsWhilePaused;

		Pausing(AtomicInteger reads) { this.reads = reads; }

		@Override public int checkpoint(boolean await) {
			if (!await) {
				if (this.probes.incrementAndGet() % 40 == 0) this.paused = true;
				return this.paused ? 0 : this.allowance;
			}
			if (this.paused) {
				int before = this.reads.get();
				LockSupport.parkNanos(200_000L);
				this.readsWhilePaused += this.reads.get() - before;
				this.allowance = ALLOWANCES[this.pauses++ % ALLOWANCES.length];
				this.paused = false;
			}
			return this.allowance;
		}

		@Override public int threadPriority() { return Thread.currentThread().getPriority(); }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) {}
	}

	/** The pool of a real solve: shared leaves behind the wrapper that reports the census. */
	private static NativeCensusProgress production(Pausing control, PreparationLattice lattice) {
		var progress = new NativeCensusProgress(SharedRowBatches.factory(control, null), control, lattice);
		progress.begin();
		return progress;
	}

	@Test
	void aPauseOrAnotherAllowanceBetweenTwoTasksChangesNothing() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> {
			boolean cut = Math.floorMod(x, 24) == 5 && Math.floorMod(z, 40) < 30;
			return !cut && (Math.abs(x) <= 200 && Math.abs(z) <= 300 || x >= 300 && x <= 460 && z >= -100 && z <= 200);
		};
		var reads = new AtomicInteger();
		var world = CanonicalWorldFixture.context(preset, 42, (x, z) -> {
			reads.incrementAndGet();
			return land.land(x, z);
		}, new AtomicInteger());
		try {
			var map = world.generator.getHeightmap();
			var sampler = TerrainSurfaceSampler.heightmap(map);
			// Wide enough for more control tasks than one admission can take.
			var wide = new PreparationLattice(-8192, -8192, 16, 1025, 1025, true);
			var serial = scope(new CanonicalLandmassResolver(), preset, 42, sampler);
			var descriptor = owner(serial, 0, 0);
			String expected;
			try (var terrain = new NativeAdaptiveTerrain(map, descriptor, serial, SolveControl.NONE, 1, null, null)) {
				expected = serialControls(wide, terrain, 42);
			}
			var control = new Pausing(reads);
			var scope = scope(new CanonicalLandmassResolver(), preset, 42, sampler);
			owner(scope, 0, 0);
			try (var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, control, 16, production(control, wide), null)) {
				terrain.ownerTerrain(sampler, IDLE_BYTES);
				assertEquals(expected, NativeAdaptiveDriverControls.build(wide, terrain, 42, PRESET, control).sha256());
			}
			assertSameLabels(serial, scope);
			assertTrue(control.pauses > 3, control.pauses + " pauses in the control walk");
			assertEquals(0, control.readsWhilePaused);

			var lattice = new PreparationLattice(-301, -401, 12, 67, 66, true);
			var uninterrupted = this.census(map, preset, lattice, false, 1, reads);
			var pausing = new Pausing(reads);
			var actual = this.census(map, preset, lattice, true, 16, reads, pausing, production(pausing, lattice));
			assertEquals(uninterrupted.coverage(), actual.coverage());
			assertEquals(uninterrupted.metrics(), actual.metrics());
			assertEquals(uninterrupted.pins(), actual.pins());
			assertEquals(uninterrupted.volumes(), actual.volumes());
			assertEquals(uninterrupted.costs(), actual.costs());
			assertTrue(pausing.pauses > 3, pausing.pauses + " pauses in the census");
			assertEquals(0, pausing.readsWhilePaused);
		} finally {
			world.close();
		}
	}

	private Census census(Heightmap map, Preset preset, PreparationLattice lattice, boolean parallelOwners, int workers, AtomicInteger reads) {
		return this.census(map, preset, lattice, parallelOwners, workers, reads, SolveControl.NONE, null);
	}

	private Census census(Heightmap map, Preset preset, PreparationLattice lattice, boolean parallelOwners, int workers, AtomicInteger reads,
			SolveControl control, ThreadFactory threads) {
		var sampler = TerrainSurfaceSampler.heightmap(map);
		var scopeSamples = new AtomicInteger();
		var scope = scope(new CanonicalLandmassResolver(), preset, 42, (x, z, output) -> {
			scopeSamples.incrementAndGet();
			sampler.sample(x, z, output);
		});
		var descriptor = owner(scope, 0, 0);
		var bounds = new Bounds(lattice.originX(), lattice.originZ(), lattice.maxX() + 1, lattice.maxZ() + 1);
		var pins = new ArrayList<Long>();
		var point = new Cell();
		try (var pool = NativeCensusPagesTest.Pool.open(42, map.levels().worldHeight, new RawHeightPages.Capacity(1024, 512, 1024, 0, 0), true);
				var lease = pool.lease(1);
				var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, control, workers, threads, null, CensusMode.PROOF)) {
			var completed = sampled(lattice, terrain, map);
			if (parallelOwners) terrain.ownerTerrain(sampler, IDLE_BYTES);
			scopeSamples.set(0);
			var census = terrain.census(bounds, completed, pool.bind(lease, SurfaceView.Layer.RAW));
			var coverage = new NativeAdaptiveCoverage(bounds, control, NativeAdaptiveTerrain.bandRows(bounds), terrain.parallel(),
				census.metrics, (from, to) -> {
					census.sampleBand(from, to, true);
					return new NativeAdaptiveCoverage.EncodedBand() {
						@Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) { census.encodeRow(z, row); }
						@Override public void accept(int z, int x0, int x1, Kind kind) {
							if (kind != Kind.FOREIGN || (z - lattice.originZ()) % lattice.spacing() != 0) return;
							for (int x = x0 + Math.floorMod(lattice.originX() - x0, lattice.spacing()); x < x1; x += lattice.spacing()) {
								int before = reads.get();
								double height = census.baseAt(x, z);
								assertEquals(before, reads.get(), "pin read on the coordinator at " + x + ", " + z);
								map.applyLatticeTerrain(point.reset(), x, z);
								assertEquals(Double.doubleToRawLongBits(point.height * (double) map.levels().worldHeight), Double.doubleToRawLongBits(height));
								pins.add(Double.doubleToRawLongBits(height));
							}
						}
						@Override public void finish() { census.rememberBand(); }
					};
				});
			var invoice = pool.drain("CENSUS");
			return new Census(coverage.fingerprint(), census.metrics.toString(), pins, invoice.volumes(), invoice.costs(), scopeSamples.get());
		}
	}

	private static LatticeSampler.SampledLattice sampled(PreparationLattice lattice, NativeAdaptiveTerrain terrain, Heightmap map) {
		int n = lattice.nodes(), landNodes = 0;
		float[] base = new float[n];
		byte[] kinds = new byte[n], owned = new byte[n];
		for (int i = 0; i < n; i++) {
			var column = terrain.sample(lattice.blockX(i % lattice.width()), lattice.blockZ(i / lattice.width()));
			base[i] = (float) column.base();
			kinds[i] = column.kind() == Kind.SEA ? HydrologyInput.OCEAN : column.owned() ? HydrologyInput.LAND : HydrologyInput.FOREIGN_LAND;
			if (column.owned()) {
				owned[i] = 1;
				landNodes++;
			}
		}
		return new LatticeSampler.SampledLattice(lattice, new LatticeSampler.Sampled(base, kinds, owned, new float[n], new float[n],
			new long[0], landNodes, map.levels().waterY, map.levels().worldHeight, HydrologyInput.BoundaryMode.OWNED_DIVIDE), 0);
	}
}
