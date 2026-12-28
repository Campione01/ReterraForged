package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import net.minecraft.core.BlockPos;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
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
		// This raw path reaches its first aligned LAND at (2144, 16), beyond the 64-block ownership search.
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(z) <= 32
			&& (Math.abs(x) <= 32 || Math.abs(x - 512) <= 32 || Math.abs(x - 1024) <= 32)
			|| z == 17 && x >= 2065 && x <= 2144 || x == 2144 && z == 16;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> HEAP, land, new AtomicInteger());
		var discovery = discover(preparation, preset, terrain(land), (spawn, cancelled) -> List.of(new int[] {512, 0},
			new int[] {1024, 0}, new int[] {2065, 17}), 2);
		assertEquals(2, discovery.plans().size());
		assertEquals(4, preparation.topology().geodesicStats().buildCount());
		String primary = discovery.plans().getFirst().descriptor().id().value();
		assertEquals(2, discovery.geodesicCosts().get(primary).regionsBuilt(), "the beyond-limit ownership probe is primary discovery overhead");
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
		FluvialPreparationRefusedException failure;
		try (var warnings = new HeapWarnings()) {
			failure = assertThrows(FluvialPreparationRefusedException.class,
				() -> discover(preparation, preset, counted, FluvialNeighborAnchorSampler.none(), 1));
			warnings.assertSingleStage("DOMAIN");
		}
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

	@Test
	void reopenedDiscoveryCreditsOnlyTheTopologyPresentAtEachReading() throws Exception {
		var preset = preset();
		var reads = new AtomicInteger();
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED,
			() -> { reads.incrementAndGet(); return HEAP; }, () -> fail("no solve"), collector, FluvialPreparationRequest.Origin.EDITOR);
		var account = (HeapReservations) field(preparation, "reservations");
		var sampler = terrain((x, z) -> Math.abs(z) <= 32 && (Math.abs(x) <= 32 || Math.abs(x - 2048) <= 32));
		var scope = preparation.geometryScope(new IslandDomainResolver.Request(SEED, IslandDomainFingerprint.from(preset),
			0, 0, sampler, () -> false, ignored -> {}));
		long empty = preparation.topology().retainedBytes();
		assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.admitted(() -> scope.scope().resolveDetailed(0, 0)));
		assertEquals(0, account.live());
		long first = preparation.topology().retainedBytes();
		assertTrue(first > empty);
		long exact = HEAP - (96L << 20) - CanonicalLandmassResolver.SCOPE_MEMO_BYTES;
		var attempts = new AtomicInteger();
		scope.admitted(() -> {
			if (attempts.incrementAndGet() == 1) {
				scope.searchWorkspace(exact);
				assertEquals(0, collector.collections(), "the newly opened reservation already sees the first island");
				scope.searchWorkspace(0);
				scope.scope().resolveDetailed(2048, 0);
				assertTrue(preparation.topology().retainedBytes() > first);
				scope.searchWorkspace(0);
				assertEquals(CanonicalLandmassResolver.SCOPE_MEMO_BYTES, account.reserved(), "live heap includes both islands");
			}
			// The second island is new to the fixed reading until the one retry.
			scope.searchWorkspace(exact);
			return null;
		});
		assertEquals(2, attempts.get());
		assertEquals(3, reads.get());
		assertEquals(1, collector.collections());
		assertEquals(0, account.live());
	}

	@Test
	void editorDiscoveryForecastIncludesTheReserveAndReportsOnlyALowerBound() {
		var preset = preset();
		var admission = new AdmissionCollector(() -> 0L, () -> {});
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> 1L,
			() -> { throw new AssertionError("no solve"); }, admission, FluvialPreparationRequest.Origin.EDITOR);
		try (var warnings = new HeapWarnings()) {
			var failure = assertThrows(FluvialPreparationRefusedException.class,
				() -> discover(preparation, preset, terrain((x, z) -> true), FluvialNeighborAnchorSampler.none(), 1));
			assertTrue(failure.forecast().lowerBound());
			assertTrue(failure.forecast().requiredMiB() > failure.forecast().maximumMiB());
			warnings.assertForecast("DOMAIN");
		}
		long max = 8L << 30;
		var account = new HeapReservations(admission, System::nanoTime, max, () -> 1L);
		var reading = account.discoveryForecast(null, 1001L, 1000L, account.snapshot(), false);
		var advice = FluvialPreparationRefusedException.memoryForecast(
			reading.minimumHeap(FluvialPreparationRequest.Origin.EDITOR), max, true);
		assertEquals(9216, advice.forecast().requiredMiB());
		assertEquals(8192, advice.forecast().maximumMiB());
	}

	@Test
	void discoveryWarningAndAdviceKeepTheFixedDecisionAfterThePeerCloses() {
		long mib = 1L << 20, max = 8L << 30;
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var account = new HeapReservations(collector, System::nanoTime, max, () -> max);
		var origin = FluvialPreparationRequest.Origin.EDITOR;
		var preset = preset();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> max,
			() -> fail("no solver"), collector, origin);
		var scope = preparation.geometryScope(new IslandDomainResolver.Request(SEED, IslandDomainFingerprint.from(preset),
			0, 0, terrain((x, z) -> false), () -> false, ignored -> {}));
		HeapReservations.Shortage rejected;
		try (var peer = account.open(); var owner = account.open(origin)) {
			peer.admit(1024 * mib, 1024 * mib, max, account.snapshot());
			rejected = assertThrows(HeapReservations.Shortage.class, () -> account.checkDiscovery(owner,
				256 * mib, 160 * mib, 96 * mib, 1200 * mib, account.snapshot(), origin, true));
		}
		assertEquals(0L, account.reserved());
		var saved = rejected.discovery;
		assertEquals(HeapReservations.DiscoveryCause.FIXED, saved.cause());
		assertEquals(1024 * mib, saved.peerBytes());
		assertEquals(176 * mib, saved.free() - saved.peerBytes());
		assertEquals(858_993_460L, saved.safety());
		assertEquals(max - 1200 * mib, saved.forecast().used());
		try (var warnings = new HeapWarnings()) {
			var message = scope.refusal(rejected).domainFailure(FluvialQuality.DRAFT, BlockPos.ZERO);
			assertEquals(new FluvialPreparationRefusedException.Forecast(9216, 8192, true), message.forecast());
			warnings.assertReading("DOMAIN", 256 * mib, 0L);
			warnings.assertCollection(true);
			warnings.assertSuffix("unresolved", 0, 0, 0, 1024 * mib, 0, "0.000");
		}
	}

	@Test
	void revokedDiscoveryNamesTheRevokerAndTheNewRequestAfterClose() {
		long mib = 1L << 20, max = 8L << 30;
		var account = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), System::nanoTime, max, () -> max);
		var origin = FluvialPreparationRequest.Origin.EDITOR;
		HeapReservations.Shortage rejected;
		long senior;
		try (var peer = account.open(); var owner = account.open(origin)) {
			senior = peer.rank();
			owner.admit(348 * mib, 300 * mib, 1000 * mib, account.snapshot());
			peer.admit(448 * mib, 400 * mib, 1000 * mib, account.snapshot());
			rejected = assertThrows(HeapReservations.Shortage.class, () -> account.checkDiscovery(owner,
				496 * mib, 400 * mib, 96 * mib, 1000 * mib, account.snapshot(), origin, false));
		}
		var saved = rejected.discovery;
		assertEquals(HeapReservations.DiscoveryCause.REVOKED, saved.cause());
		assertEquals(senior, saved.revokedBy());
		assertEquals(300 * mib, rejected.required());
		assertEquals(496 * mib, saved.requested());
		assertEquals(400 * mib, saved.peerBytes());
		assertFalse(saved.forecast().collected());
	}

	@Test
	void domainReadmissionKeepsTheRejectedProjectionAfterThePeerLeaves() throws Exception {
		long mib = 1L << 20, max = 8L << 30;
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var free = new AtomicLong(max);
		var account = new HeapReservations(collector, System::nanoTime, max, free::get);
		var origin = FluvialPreparationRequest.Origin.EDITOR;
		try (var owner = account.open(origin); var warnings = new HeapWarnings()) {
			HeapReservations.Forecast reading;
			try (var peer = account.open()) {
				peer.admit(80 * mib, 80 * mib, max, account.snapshot());
				// First discovery has populated 32 MiB of topology before the border check.
				owner.admit(128 * mib, 32 * mib, max, account.snapshot());
				free.set(858_993_460L + 224 * mib);
				var shortage = assertThrows(HeapReservations.Shortage.class,
					() -> account.checkDiscovery(owner, 192 * mib, 96 * mib, 96 * mib, max, account.snapshot(), origin, false));
				assertEquals(HeapReservations.DiscoveryCause.PROJECTION, shortage.discovery.cause());
				assertEquals(80 * mib, shortage.discovery.peerBytes());
				assertEquals(192 * mib, shortage.discovery.requested());
				reading = shortage.discovery.forecast();
				assertNotNull(reading);
			}
			assertEquals(32 * mib, account.reserved());
			reading.warn("DOMAIN");
			warnings.assertReading("DOMAIN", 160 * mib, 144 * mib);
		}
	}

	static final class HeapWarnings extends AbstractAppender implements AutoCloseable {
		private final Logger logger = (Logger) LogManager.getLogger("ReTerraForged");
		private final List<String> messages = new ArrayList<>();

		HeapWarnings() {
			super("HeapRefusals", null, null, true, Property.EMPTY_ARRAY);
			start();
			this.logger.addAppender(this);
		}

		@Override public void append(LogEvent event) {
			String message = event.getMessage().getFormattedMessage();
			if (event.getLevel() == Level.WARN && message.startsWith("REALISTIC heap refusal:")) this.messages.add(message);
		}

		void assertForecast() {
			assertForecast("LATTICE");
		}

		void assertReading(String stage, long required, long available) {
			assertForecast(stage);
			String values = " requiredBytes=" + required + " availableBytes=" + available + " ";
			assertTrue(this.messages.getFirst().contains(values), this.messages::toString);
		}

		void assertForecast(String stage) {
			assertSingleStage(stage);
			assertTrue(this.messages.getFirst().contains("forecast=true"), this.messages::toString);
		}

		void assertSingleStage(String stage) {
			assertEquals(1, this.messages.size(), this.messages::toString);
			assertTrue(this.messages.getFirst().contains(" stage=" + stage + " "), this.messages::toString);
		}

		void assertCollection(boolean requested) {
			assertTrue(this.messages.getFirst().contains("collectionRequested=" + requested), this.messages::toString);
		}

		void assertSuffix(String id, int x, int z, int attempt, long reserved, long waited, String discarded) {
			String fields = " landmassId=" + id + " x=" + x + " z=" + z + " attempt=" + attempt
				+ " reservedByOthersBytes=" + reserved + " waitedMillis=" + waited + " discardedSeconds=" + discarded;
			assertTrue(this.messages.getFirst().endsWith(fields), this.messages::toString);
		}

		@Override public void close() {
			this.logger.removeAppender(this);
			stop();
		}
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
