package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeCensusPipelineTest {
	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void dryRunsSkipEveryInteriorHeightAndRecallFilledHolesAfterEviction(@TempDir Path dir) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var prep = CanonicalWorldFixture.preparation(preset, 42, () -> 512L << 20, land, new AtomicInteger());
		var domain = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var reads = new AtomicInteger();
		Set<Thread> threads = ConcurrentHashMap.newKeySet();
		var world = CanonicalWorldFixture.context(preset, 42, (x, z) -> {
			reads.incrementAndGet();
			threads.add(Thread.currentThread());
			return land.land(x, z);
		}, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(domain, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("dry census demand"), ignored -> 16L << 30);
			try (var terrain = new NativeAdaptiveTerrain(heightmap, domain, owner.adaptiveScope(), SolveControl.NONE, 2, null, scratch)) {
				var bounds = new Bounds(-40, 0, 40, 32);
				var census = terrain.census(bounds);
				reads.set(0);
				census.sampleBand(0, 32, true, (x0, z0, x1, z1) -> x0 >= -96 && z0 >= -96 && x1 <= 97 && z1 <= 97);
				assertEquals(bounds.area(), census.metrics.dryOwnedColumns);
				assertEquals(0, census.metrics.heightReads);
				assertEquals(0, reads.get());
				census.ownedRun(-40, 40);
				census.rememberBand();
				threads.clear();
				terrain.prefill(new Bounds(-40, 0, -8, 32));
				assertEquals(1024, reads.get());
				assertFalse(threads.contains(Thread.currentThread()), "the recalled raw frame must still prefill on the workers");
				float west = terrain.base(-23, 12);
				float[] row = new float[34];
				assertTrue(terrain.copyLoadedRow(-40, 12, row, 1, 32));
				for (int i = 0; i < 32; i++) {
					assertEquals(Float.floatToRawIntBits(terrain.base(-40 + i, 12)), Float.floatToRawIntBits(row[i + 1]));
				}
				assertFalse(terrain.copyLoadedRow(-40, 12, row, 0, 33), "missing column still requires a terrain read");
				assertFalse(terrain.copyLoadedRow(-1, 12, row, 0, 2), "a row cannot span two frames");
				terrain.base(3, 12);
				assertEquals(1025, reads.get());
				assertEquals(Float.floatToRawIntBits(west), Float.floatToRawIntBits(terrain.base(-23, 12)));
				assertEquals(1025, reads.get(), "filled columns survive an eviction on the same disk slot");
				var explicit = terrain.census(bounds);
				explicit.sampleBand(0, 32, false, (x0, z0, x1, z1) -> { throw new AssertionError("explicit callback needs every height"); });
				assertEquals(bounds.area(), explicit.metrics.heightReads);
				assertEquals(0, explicit.metrics.dryOwnedColumns);
			}
		} finally {
			world.close();
		}
	}

	@Test
	void anUnresolvedParentKeepsTheCertifiedQuarterAndEachMeasuredHeight() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96 && (x != -20 || z != -5);
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var prep = CanonicalWorldFixture.preparation(preset, 42, () -> 512L << 20, land, new AtomicInteger());
		var domain = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var reads = new AtomicInteger();
		var world = CanonicalWorldFixture.context(preset, 42, (x, z) -> {
			reads.incrementAndGet();
			return land.land(x, z);
		}, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(domain, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			try (var terrain = new NativeAdaptiveTerrain(heightmap, domain, owner.adaptiveScope(), SolveControl.NONE, 2, null, null)) {
				var census = terrain.census(new Bounds(-32, -32, 0, 0));
				reads.set(0);
				census.sampleBand(-32, 0, true, (x0, z0, x1, z1) -> x1 <= -15 && z1 <= -15);
				assertEquals(256, census.metrics.dryOwnedColumns);
				assertEquals(768, census.metrics.heightReads);
				assertEquals(768, reads.get());
				assertEquals(Kind.SEA, census.kindAt(-20, -5));
				assertEquals(Kind.OWNED, census.kindAt(-27, -24));
				double first = census.baseAt(-27, -24);
				assertEquals(first, census.baseAt(-27, -24));
				double raw = census.baseAt(-20, -5);
				assertEquals(769, reads.get(), "one certified pin, the measured wet column is already cached");
				assertEquals(Double.doubleToRawLongBits(terrain.sample(-27, -24).base()), Double.doubleToRawLongBits(first));
				assertEquals(Double.doubleToRawLongBits(terrain.sample(-20, -5).base()), Double.doubleToRawLongBits(raw));
			}
		} finally {
			world.close();
		}
	}

	@Test
	void orderedExplicitGuardsAndExactSampledFixedPinsSurviveRunEncoding() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(z) <= 16 && (Math.abs(x) <= 16 || Math.abs(x - 96) <= 16);
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var prep = CanonicalWorldFixture.preparation(preset, 42, () -> 512L << 20, land, new AtomicInteger());
		var descriptor = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var world = CanonicalWorldFixture.context(preset, 42, land, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 4, null, null)) {
				var lattice = new PreparationLattice(-32, -32, 16, 11, 5, true);
				int n = lattice.nodes(), fixed = 2 * lattice.width() + 8;
				byte[] kinds = new byte[n];
				kinds[fixed] = HydrologyInput.FOREIGN_LAND;
				var input = input(lattice, kinds);
				var limits = new NativeAdaptiveDrainage.Limits(new AdaptiveDrainage.Profile(128, 32, 4), 32000, 20000);
				NativeAdaptiveDrainage.EpochProjection projection = (state, topology) -> (x, z, raw, runoff) -> new AdaptiveDrainage.Sample(raw, runoff);
				var at = new AtomicInteger();
				Thread coordinator = Thread.currentThread();
				var outcome = NativeAdaptiveDrainage.create(input, lattice, terrain, limits, (x, z, column) -> {
					assertSame(coordinator, Thread.currentThread());
					assertEquals((z + 32) * 161 + x + 32, at.getAndIncrement());
					if (x == 0 && z == 0) return new NativeAdaptiveDrainage.Outlet(Terminal.AUTHORIZED_PARTITION, 7, (float) column.base());
					if (x == 96 && z == 0) return new NativeAdaptiveDrainage.Outlet(Terminal.FOREIGN_FIXED, 8, (float) column.base());
					return null;
				}, projection, null, null, NativeAdaptiveDrainage.estimatedBytes(lattice, limits), ignored -> {});
				assertEquals(161 * 65, at.get());
				var source = (NativeAdaptiveDrainage) outcome.domain().source();
				assertEquals(at.get(), source.censusMetrics().explicitCalls);
				assertEquals(Kind.GUARD, source.exactSample(0, 0).kind());
				assertEquals(Terminal.AUTHORIZED_PARTITION, source.exactSample(0, 0).terminal());
				assertEquals(Terminal.FOREIGN_FIXED, source.exactSample(96, 0).terminal());
				var sampled = NativeAdaptiveDrainage.sampledTerminals(input, lattice);
				assertEquals(Reason.UNCERTIFIED_TERMINAL, assertThrows(Refusal.class, () ->
					NativeAdaptiveDrainage.create(input, lattice, terrain, limits, sampled, projection, null, null,
						NativeAdaptiveDrainage.estimatedBytes(lattice, limits, false), ignored -> {})).reason());
			}
		} finally {
			world.close();
		}
	}

	@Test
	void compactPinsKeepTheSameSeaTiesAndFlowWhenTheFrameExceedsTheLinearLimit() throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1;
		var prep = CanonicalWorldFixture.preparation(preset, 30, () -> 512L << 20, land, new AtomicInteger());
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var descriptor = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var world = CanonicalWorldFixture.context(preset, 30, land, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 1, null, null)) {
				var lattice = new PreparationLattice(-16, -16, 16, 3, 3, true);
				byte[] kinds = new byte[lattice.nodes()];
				kinds[4] = HydrologyInput.LAND;
				var input = input(lattice, kinds);
				var profile = new AdaptiveDrainage.Profile(256, 64, 8);
				long columns = NativeAdaptivePreparation.censusColumns(lattice);
				var ordinary = new NativeAdaptiveDrainage.Limits(profile, 4096, columns);
				var compact = new NativeAdaptiveDrainage.Limits(profile, 4096, columns, ordinary.epochColumnLimit(), 4096, 16);
				var seaPin = NativeAdaptiveDrainage.class.getDeclaredMethod("directSeaPin", int.class, int.class);
				seaPin.setAccessible(true);
				AdaptiveDrainage.Snapshot reference = null;
				for (var limits : List.of(ordinary, compact)) {
					NativeAdaptiveDrainage.EpochProjection epoch = (s, t) -> (x, z, raw, runoff) -> new AdaptiveDrainage.Sample(raw, runoff);
					var layout = NativeAdaptiveDrainage.create(input, lattice, terrain, limits,
						NativeAdaptiveDrainage.sampledTerminals(input, lattice), epoch, null, null,
						NativeAdaptiveDrainage.estimatedBytes(lattice, limits, false), ignored -> {});
					var source = layout.domain().source();
					// The public ID is 8 with either encoding. Inspect the actual one-based token as well.
					assertEquals(limits == compact ? 9 : 33 * 33, seaPin.invoke(source, 16, 16));
					assertEquals(0L, source.exactSample(-16, -16).outletId());
					assertEquals(8L, source.exactSample(16, 16).outletId());
					assertEquals(1L, source.exactSample(2, -2).outletId(), "north precedes east at equal distance");
					var flow = new AdaptiveDrainage(layout.domain(), SolveControl.NONE).solveBase(new EpochKey(terrain.domainKey(), 15, 0));
					if (reference != null) {
						assertEquals(reference.nodeCount(), flow.nodeCount());
						assertEquals(reference.ports(), flow.ports());
						for (int node = 0; node < flow.nodeCount(); node++) {
							assertEquals(reference.leaf(node), flow.leaf(node));
							assertEquals(reference.outletId(node), flow.outletId(node));
							assertEquals(reference.receiver(node), flow.receiver(node));
							assertEquals(reference.flatRank(node), flow.flatRank(node));
							assertEquals(Float.floatToRawIntBits(reference.spill(node)), Float.floatToRawIntBits(flow.spill(node)));
							assertEquals(Double.doubleToRawLongBits(reference.weightedArea(node)), Double.doubleToRawLongBits(flow.weightedArea(node)));
						}
					}
					reference = flow;
				}
			}
		} finally {
			world.close();
		}
	}

	@Test
	void aDrySpeckAcrossAnUnpinnedPoolHasNoDrainageClaimOnTheMainland() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		// A 5x5 dry rim joins the anchor at (0,0). Eight submerged neighbors separate
		// (0,8) from that rim. None is a registered sea outlet on the 16-block lattice.
		CanonicalWorldFixture.Land land = (x, z) -> x == 0 && z >= 0 && z < 6
			|| Math.max(Math.abs(x), Math.abs(z - 8)) == 2 || x == 0 && z == 8;
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var prep = CanonicalWorldFixture.preparation(preset, 29, () -> 512L << 20, land, new AtomicInteger());
		var descriptor = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var world = CanonicalWorldFixture.context(preset, 29, land, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 2, null, null)) {
				var lattice = new PreparationLattice(-16, -16, 16, 3, 3, true);
				byte[] kinds = new byte[lattice.nodes()];
				kinds[4] = HydrologyInput.LAND;
				var input = input(lattice, kinds);
				var limits = new NativeAdaptiveDrainage.Limits(new AdaptiveDrainage.Profile(256, 64, 8), 4096, 2048);
				NativeAdaptiveDrainage.EpochProjection projection = (state, topology) -> (x, z, raw, runoff) -> new AdaptiveDrainage.Sample(raw, runoff);
				var layout = NativeAdaptiveDrainage.create(input, lattice, terrain, limits,
					NativeAdaptiveDrainage.sampledTerminals(input, lattice), projection, null, null,
					NativeAdaptiveDrainage.estimatedBytes(lattice, limits, false), ignored -> {});
				var flow = new AdaptiveDrainage(layout.domain(), SolveControl.NONE).solveBase(new EpochKey(terrain.domainKey(), 15, 0));
				assertEquals(22, flow.coverage().owned(), "the six stem and sixteen rim columns still drain");
				assertEquals(1, flow.coverage().foreign());
				assertFalse(owner.land(0, 8));
				assertEquals(Kind.FOREIGN, terrain.sample(0, 8).kind());
				var speck = layout.domain().source().exactSample(0, 8);
				assertEquals(Kind.FOREIGN, speck.kind());
				assertEquals(Terminal.NONE, speck.terminal());
				assertEquals(Terminal.NONE, layout.domain().source().exactSample(0, 7).terminal());
				assertEquals(Kind.OWNED, layout.domain().source().exactSample(2, 8).kind(), "a dry path to the rim exists");
			}
		} finally {
			world.close();
		}
	}

	@Test
	void boundedHitsAndTheBeyond64WitnessUseTheirRespectiveProjectors() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var land = NativeAdaptiveTerrainTest.TWO_ISLANDS_WITH_TONGUE;
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var prep = CanonicalWorldFixture.preparation(preset, 0, () -> 512L << 20, land, new AtomicInteger());
		var world = CanonicalWorldFixture.context(preset, 0, land, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			for (int anchor : new int[] {0, 512}) {
				var descriptor = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(new BlockPos(anchor, 0, 0), work)).descriptor();
				var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
				owner.prepare();
				try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 4, null, null)) {
					var bounds = new Bounds(400, -96, 560, 97);
					var census = terrain.census(bounds);
					census.sampleBand(-96, 97, true);
					boolean ownsTongue = anchor == 512;
					for (int x = 426; x <= 496; x++) {
						var column = terrain.sample(x, 1);
						assertEquals(ownsTongue ? Kind.OWNED : Kind.FOREIGN, census.kindAt(x, 1));
						assertEquals(column.kind(), census.kindAt(x, 1));
						assertEquals(ownsTongue && x < 433, census.unattachedAt(x, 1), "tongue x=" + x);
						assertEquals(column.unattached(), census.unattachedAt(x, 1));
					}
					assertTrue(census.metrics.boundedHits > 0);
					assertTrue(census.metrics.fullProjections > 0);
					assertTrue(census.metrics.beyondLimit > 0);
					if (ownsTongue) assertTongueFlow(terrain);
				}
			}
		} finally {
			world.close();
		}
	}

	private static HydrologyInput input(PreparationLattice lattice, byte[] kinds) {
		int n = lattice.nodes();
		return new HydrologyInput(lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height(),
			63, new float[n], kinds, new byte[n], new float[n], new float[n], ErosionParameters.builder().build(),
			new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
	}

	private static void assertTongueFlow(NativeAdaptiveTerrain terrain) {
		var lattice = new PreparationLattice(416, -32, 16, 9, 5, true);
		var input = input(lattice, new byte[lattice.nodes()]);
		var limits = new NativeAdaptiveDrainage.Limits(new AdaptiveDrainage.Profile(128, 32, 4), 32000, 20000);
		long workspace = NativeAdaptiveDrainage.estimatedBytes(lattice, limits);
		NativeAdaptiveDrainage.EpochProjection projection = (state, topology) -> (x, z, raw, runoff) -> new AdaptiveDrainage.Sample(raw, runoff);
		NativeAdaptiveDrainage.Boundary sea = (x, z, column) -> x == 425 && z == 1
			? new NativeAdaptiveDrainage.Outlet(Terminal.SEA, 7, (float) input.seaLevel) : null;
		var valid = NativeAdaptiveDrainage.create(input, lattice, terrain, limits, sea, projection, null, null, workspace, ignored -> {});
		var published = ((NativeAdaptiveDrainage) valid.domain().source()).censusMetrics().exactOwnership;
		assertTrue(published.unattachedAt(426, 1));
		assertFalse(published.unattachedAt(433, 1));
		var flow = new AdaptiveDrainage(valid.domain(), SolveControl.NONE).solveBase(new EpochKey(terrain.domainKey(), 15, 0));
		assertEquals(33L * 33 + 70, flow.coverage().owned(), "the 71-step tip and all other land columns contribute area");
		int tip = -1;
		for (int i = 0; i < flow.nodeCount(); i++) {
			if (flow.leaf(i).bounds().contains(426, 1)) { tip = i; break; }
		}
		assertTrue(tip >= 0);
		assertTrue(flow.owned(tip));
		assertEquals(Terminal.NONE, flow.terminal(tip));
		assertTrue(flow.receiver(tip) >= 0);
		assertTrue(flow.weightedArea(tip) > 0);
		assertEquals(7L, flow.outletId(tip));
		NativeAdaptiveDrainage.Boundary badPin = (x, z, column) -> {
			if (x != 426 || z != 1) return sea.at(x, z, column);
			return new NativeAdaptiveDrainage.Outlet(Terminal.AUTHORIZED_PARTITION, 8, (float) column.base());
		};
		assertEquals(Reason.UNCERTIFIED_TERMINAL, assertThrows(Refusal.class, () ->
			NativeAdaptiveDrainage.create(input, lattice, terrain, limits, badPin, projection, null, null, workspace, ignored -> {})).reason());
	}

	@Test
	void encodedCoverageAgreesAcrossOverlappingFramesAndWorkerCounts() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var land = NativeAdaptiveTerrainTest.TWO_ISLANDS_WITH_TONGUE;
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var prep = CanonicalWorldFixture.preparation(preset, 0, () -> 512L << 20, land, new AtomicInteger());
		var west = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var east = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(new BlockPos(512, 0, 0), work)).descriptor();
		var world = CanonicalWorldFixture.context(preset, 0, land, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var first = new Bounds(-19, -9, 531, 17);
			var shifted = new Bounds(-7, -4, 537, 25);
			var overlap = new Bounds(shifted.x0(), shifted.z0(), first.x1(), first.z1());
			for (var descriptor : List.of(west, east)) {
				var firstSerial = encodeTongue(heightmap, descriptor, east, first, 1);
				var firstParallel = encodeTongue(heightmap, descriptor, east, first, 16);
				var shiftedSerial = encodeTongue(heightmap, descriptor, east, shifted, 1);
				var shiftedParallel = encodeTongue(heightmap, descriptor, east, shifted, 16);
				assertEquals(firstSerial.fingerprint(), firstParallel.fingerprint());
				assertEquals(shiftedSerial.fingerprint(), shiftedParallel.fingerprint());
				for (int z = overlap.z0(); z < overlap.z1(); z++) {
					int[] expected = firstSerial.encodedRow(overlap.x0(), overlap.x1(), z);
					assertArrayEquals(expected, shiftedParallel.encodedRow(overlap.x0(), overlap.x1(), z), "overlap z=" + z);
				}
			}
		} finally {
			world.close();
		}
	}

	private static NativeAdaptiveCoverage encodeTongue(Heightmap heightmap, HydrologyDomainDescriptor descriptor,
		HydrologyDomainDescriptor east, Bounds bounds, int workers) {
		var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
		owner.prepare();
		try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, workers, null, null)) {
			var census = terrain.census(bounds);
			var coverage = new NativeAdaptiveCoverage(bounds, SolveControl.NONE, NativeAdaptiveTerrain.bandRows(bounds), terrain.parallel(),
				census.metrics, (fromZ, toZ) -> {
					census.sampleBand(fromZ, toZ, true);
					return new NativeAdaptiveCoverage.EncodedBand() {
						@Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) { census.encodeRow(z, row); }
						@Override public void accept(int z, int x0, int x1, Kind kind) {}
						@Override public void finish() { census.rememberBand(); }
					};
				});
			var far = terrain.farWitness(426, 1);
			assertNotNull(far);
			assertEquals(east.id(), far.ownerId());
			boolean ownsTongue = descriptor.id().equals(east.id());
			assertEquals(ownsTongue ? Kind.FOREIGN : Kind.OWNED, coverage.kindAt(0, 0));
			assertFalse(coverage.unattachedAt(0, 0));
			assertEquals(Kind.SEA, coverage.kindAt(425, 1));
			assertFalse(coverage.unattachedAt(425, 1));
			for (int x = 426; x <= 496; x++) {
				assertEquals(ownsTongue ? Kind.OWNED : Kind.FOREIGN, coverage.kindAt(x, 1));
				assertEquals(ownsTongue && x < 433, coverage.unattachedAt(x, 1), "encoded tongue x=" + x);
			}
			assertEquals(ownsTongue ? Kind.OWNED : Kind.FOREIGN, coverage.kindAt(512, 0));
			assertFalse(coverage.unattachedAt(512, 0));
			return coverage;
		}
	}
}
