package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.GeodesicCost;

class PreparationDomainsTest {
	private static final long SEED = 42;
	private static final long HEAP = 256L << 20;

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void editorDiscoverySharesItsCompletedTopologyWithActualCompute() throws Exception {
		Preset preset = preset();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var closed = new AtomicInteger();
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> HEAP, land, closed);
		var discovery = discover(preparation, preset, terrain(land), FluvialNeighborAnchorSampler.none(), 1);
		var plan = discovery.plans().getFirst();
		var afterDiscovery = preparation.topology().geodesicStats();
		assertEquals(1, afterDiscovery.buildCount());
		assertEquals(1, preparation.topology().ownerships().size());
		assertCost(afterDiscovery, sum(discovery.geodesicCosts()));
		assertEquals(1, discovery.geodesicCosts().get(plan.descriptor().id().value()).regionsBuilt());
		assertEquals(0, closed.get(), "discovery uses its caller's sampler, not another generator context");

		var computed = assertInstanceOf(LandmassPreparation.Computed.class,
			preparation.compute(plan, PreparationWork.fixed(1, Thread.NORM_PRIORITY - 1, () -> false)));
		assertFalse(computed.coreResult().empty);
		assertEquals(afterDiscovery, preparation.topology().geodesicStats(), "compute must reuse editor discovery's completed region");
		assertEquals(0, computed.timings().geodesicMillis());
		assertEquals(1, closed.get());
	}

	@Test
	void twoOwnersAndRepeatedNeighborQueriesShareOneRegionWithoutDoubleCharging() throws Exception {
		Preset preset = preset();
		CanonicalWorldFixture.Land land = (x, z) -> z == 16 && x >= 0 && x <= 512 || z == 0 && (x == 0 || x == 512);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> HEAP, land, new AtomicInteger());
		FluvialNeighborAnchorSampler centers = (spawn, cancelled) -> List.of(new int[] {512, 0}, new int[] {512, 0}, new int[] {256, 16});
		var discovery = discover(preparation, preset, terrain(land), centers, 2);
		assertEquals(2, discovery.plans().size());
		String first = discovery.plans().getFirst().descriptor().id().value(), second = discovery.plans().get(1).descriptor().id().value();
		assertNotEquals(first, second);
		assertEquals(1, preparation.topology().geodesicStats().buildCount());
		assertEquals(1, discovery.geodesicCosts().get(first).regionsBuilt());
		assertEquals(GeodesicCost.NONE, discovery.geodesicCosts().get(second));
		assertCost(preparation.topology().geodesicStats(), sum(discovery.geodesicCosts()));
		assertEquals(GeodesicCost.NONE, discovery.unselectedGeodesicCost());
		assertThrows(UnsupportedOperationException.class, () -> discovery.geodesicCosts().clear());

		var stats = preparation.topology().geodesicStats();
		var reused = discover(preparation, preset, terrain(land), centers, 2);
		assertEquals(stats, preparation.topology().geodesicStats());
		assertTrue(reused.geodesicCosts().values().stream().allMatch(GeodesicCost.NONE::equals));
	}

	@Test
	void noIdSearchWorkAndUnselectedIdentityWorkRemainExplicit() throws Exception {
		Preset preset = preset();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(z) <= 32
			&& (Math.abs(x) <= 32 || Math.abs(x - 512) <= 32 || Math.abs(x - 1024) <= 32) || x == 2064 && z == 16;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> HEAP, land, new AtomicInteger());
		var discovery = discover(preparation, preset, terrain(land), (spawn, cancelled) -> List.of(new int[] {512, 0},
			new int[] {1024, 0}, new int[] {2064, 16}), 2);
		assertEquals(2, discovery.plans().size());
		assertEquals(4, preparation.topology().geodesicStats().buildCount());
		String primary = discovery.plans().getFirst().descriptor().id().value();
		assertEquals(2, discovery.geodesicCosts().get(primary).regionsBuilt(), "the no-id unowned-component search is primary discovery overhead");
		assertEquals(3, discovery.geodesicCosts().size(), "the resolved request-limit skip retains its own cost entry");
		assertEquals(1, discovery.unselectedGeodesicCost().regionsBuilt());
		assertCost(preparation.topology().geodesicStats(), sum(discovery.geodesicCosts()));
		assertEquals(1, discovery.skipped().stream().filter(skip -> skip.reason() == FluvialPreparationResult.SkipReason.NO_OWNED_LAND).count());
		assertEquals(1, discovery.skipped().stream().filter(skip -> skip.reason() == FluvialPreparationResult.SkipReason.REQUEST_LIMIT).count());
	}

	@Test
	void pauseCapableCheckpointsRunOutsideBothSharedBuildLocks() throws Exception {
		Preset preset = preset();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> HEAP, land, new AtomicInteger());
		var cache = preparation.topology();
		ReentrantLock ownership = (ReentrantLock) field(cache, "ownershipLock");
		ReentrantLock region = (ReentrantLock) field(field(cache, "regions"), "buildLock");
		var cancelled = new AtomicBoolean();
		var checkpoints = new AtomicInteger();
		Thread caller = Thread.currentThread();
		Runnable checkpoint = () -> {
			assertSame(caller, Thread.currentThread());
			assertFalse(ownership.isHeldByCurrentThread(), "cannot park while holding ownership publication");
			assertFalse(region.isHeldByCurrentThread(), "cannot park while holding geodesic discovery");
			checkpoints.incrementAndGet();
			if (cache.geodesicStats().buildCount() > 0) cancelled.set(true);
		};
		assertThrows(CancellationException.class, () -> PreparationDomains.discoverCanonical(FluvialNeighborAnchorSampler.none(), terrain(land),
			BlockPos.ZERO, null, SEED, IslandDomainFingerprint.from(preset), preparation, FluvialQuality.DRAFT, 1, cancelled::get, checkpoint));
		assertTrue(checkpoints.get() >= 2);
		assertEquals(1, cache.geodesicStats().buildCount());
		assertEquals(1, cache.ownerships().size(), "cancellation after the safe boundary may retain only the already complete field");
	}

	@Test
	void currentPreparationAdmissionRefusesAfterOneLandProbeAndBeforeTheFlood() throws Exception {
		Preset preset = preset();
		var heap = new AtomicLong(1);
		var samples = new AtomicInteger();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::get, land, new AtomicInteger());
		TerrainSurfaceSampler source = terrain(land);
		TerrainSurfaceSampler counted = (x, z, output) -> { samples.incrementAndGet(); source.sample(x, z, output); };
		var failure = assertThrows(FluvialPreparationRefusedException.class,
			() -> discover(preparation, preset, counted, FluvialNeighborAnchorSampler.none(), 1));
		assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, failure.kind());
		assertEquals(FluvialPreparationRefusedException.Scope.MACHINE_OR_SESSION, failure.scope());
		assertEquals(LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY, failure.canonicalRefusal().kind());
		assertEquals(1, failure.canonicalRefusal().memory().availableBytes());
		assertEquals(1, samples.get(), "the exact LAND/SEA probe precedes geometry admission");
		assertEquals(0L, preparation.topology().geodesicStats().buildCount());
		assertTrue(preparation.topology().ownerships().isEmpty());
		heap.set(HEAP);
		assertEquals(1, discover(preparation, preset, counted, FluvialNeighborAnchorSampler.none(), 1).plans().size());
		assertTrue(samples.get() > 0);
	}

	private static PreparationDomains.CanonicalDiscovery discover(LandmassPreparation preparation, Preset preset, TerrainSurfaceSampler sampler,
		FluvialNeighborAnchorSampler centers, int maximum) throws FluvialPreparationRefusedException {
		return PreparationDomains.discoverCanonical(centers, sampler, BlockPos.ZERO, BlockPos.ZERO, SEED, IslandDomainFingerprint.from(preset),
			preparation, FluvialQuality.DRAFT, maximum, () -> false);
	}
	private static TerrainSurfaceSampler terrain(CanonicalWorldFixture.Land land) {
		return (x, z, sample) -> {
			boolean dry = land.land(x, z);
			sample.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
		};
	}
	private static Preset preset() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return preset;
	}
	private static GeodesicCost sum(Map<String, GeodesicCost> costs) {
		long regions = 0, samples = 0, discovery = 0, multisource = 0;
		for (var cost : costs.values()) { regions += cost.regionsBuilt(); samples += cost.landTests(); discovery += cost.discoveryNanos(); multisource += cost.multisourceNanos(); }
		return new GeodesicCost(regions, samples, discovery, multisource);
	}
	private static void assertCost(GeodesicLandRegions.Stats expected, GeodesicCost actual) {
		assertEquals(expected.buildCount(), actual.regionsBuilt());
		assertEquals(expected.samples(), actual.landTests());
		assertEquals(expected.discoveryNanos(), actual.discoveryNanos());
		assertEquals(expected.multisourceNanos(), actual.multisourceNanos());
	}
	private static Object field(Object target, String name) throws ReflectiveOperationException {
		Field field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field.get(target);
	}
}
