package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationDomains.CanonicalDiscovery;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;

class DomainPoolPreparationDomainsTest {
	private static final long SEED = 42;
	private static final long HEAP = 2L << 30;
	private static final int LEGACY = 0;

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void singleIslandPreservesTheCompleteDomainEnvelopeAndLogicalCharges(@TempDir Path directory) throws Exception {
		// The offset bridge joins two coarse owners in one fine region. Only the spawn owner is selected.
		CanonicalWorldFixture.Land land = (x, z) -> z == 16 && x >= 0 && x <= 512 || z == 0 && (x == 0 || x == 512);
		var serial = discover(land, 1, LEGACY);
		assertEquals(1, serial.discovery().plans().size());
		assertEquals(1, serial.fields().size());
		var field = serial.fields().getFirst();
		assertEquals(2, field.ownerCount());
		assertEquals(field.ownerAtFine(0, 0).id(), serial.discovery().plans().getFirst().descriptor().id());
		assertEquals(1, serial.discovery().geodesicCosts().get(field.ownerAtFine(0, 0).id().value()).regionsBuilt());
		byte[] expected = envelope(directory.resolve("serial"), field);
		for (int workers : List.of(1, 4)) {
			var scoped = discover(land, 1, workers);
			assertDiscovery(serial, scoped);
			assertNull(scoped.discovery().neighborSearch());
			assertArrayEquals(expected, envelope(directory.resolve("workers-" + workers), scoped.fields().getFirst()));
		}
	}

	@Test
	void coastalSearchPreservesMeteredSamplesRankingAndOrderedSkips() throws Exception {
		// Four equal coast distances force a tie break and three ordered request-limit skips.
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(z) <= 48 && (Math.abs(x) <= 48 || Math.abs(Math.abs(x) - 512) <= 48)
			|| Math.abs(x) <= 48 && Math.abs(Math.abs(z) - 512) <= 48;
		var serial = discover(land, 2, LEGACY);
		var scoped = discover(land, 2, 4);
		assertDiscovery(serial, scoped);
		assertEquals(2, serial.discovery().plans().size());
		assertEquals(3, serial.discovery().skipped().size());
		assertTrue(serial.discovery().skipped().stream().allMatch(skip -> skip.reason() == FluvialPreparationResult.SkipReason.REQUEST_LIMIT));
		assertEquals(3, serial.discovery().unselectedGeodesicCost().regionsBuilt());
		var expected = serial.discovery().neighborSearch();
		var actual = scoped.discovery().neighborSearch();
		assertEquals(CoastalNeighborSearch.Stop.RANK_CERTIFIED, expected.stop());
		assertTrue(expected.tiles() > 0 && expected.samples() > 0);
		assertEquals(4, expected.closures());
		assertEquals(4, expected.candidates().size());
		assertEquals(expected.stop(), actual.stop());
		assertEquals(expected.tiles(), actual.tiles());
		assertEquals(expected.samples(), actual.samples());
		assertEquals(expected.closures(), actual.closures());
		assertEquals(expected.candidates().size(), actual.candidates().size());
		for (int i = 0; i < expected.candidates().size(); i++) {
			var candidate = expected.candidates().get(i);
			assertTrue(candidate.coastDistanceSquared() > 0);
			assertEquals(candidate.domain().id(), actual.candidates().get(i).domain().id());
			assertEquals(candidate.coastDistanceSquared(), actual.candidates().get(i).coastDistanceSquared());
		}
		assertEquals(serial.samples(), scoped.samples());
		assertEquals(serial.gridSamples(), scoped.gridSamples());
	}

	private record Run(CanonicalDiscovery discovery, List<GeodesicOwnership> fields, int samples, long gridSamples) {}

	private static Run discover(CanonicalWorldFixture.Land land, int maximum, int workers) throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var fingerprint = IslandDomainFingerprint.from(preset);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> HEAP, land, new AtomicInteger());
		var topology = preparation.topology();
		var samples = new AtomicInteger();
		TerrainSurfaceSampler sampler = (x, z, output) -> {
			samples.incrementAndGet();
			boolean dry = land.land(x, z);
			output.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
		};
		CanonicalDiscovery discovery;
		if (workers == LEGACY) {
			discovery = PreparationDomains.discoverCanonical((Heightmap) null, sampler, BlockPos.ZERO, BlockPos.ZERO,
				SEED, fingerprint, preparation, FluvialQuality.DRAFT, maximum, () -> false);
		} else {
			var terrain = new ChangeSet.Terrain(SEED, "overworld", fingerprint.value(), "fixture", "coast", "flat", Double.doubleToLongBits(1));
			var identity = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "land", "draft", 1,
				CanonicalLandmassResolver.ALGORITHM_VERSION, GeodesicOwnership.RULE_VERSION, 1);
			var key = new WorkspacePlan.WorkKey("domain-test", 1, identity, "spawn", maximum, false);
			var work = PreparationWork.fixed(workers, Thread.NORM_PRIORITY - 1, () -> false);
			var metrics = new ArrayList<DomainCost>();
			var request = new CanonicalSamplerScope.Request(key, workers, work, "discovery", metrics::add);
			discovery = PreparationDomains.discoverCanonical(sampler, BlockPos.ZERO, BlockPos.ZERO, SEED, fingerprint,
				preparation, FluvialQuality.DRAFT, ComputationProfile.STANDARD, work::cancelled, request);
			assertEquals(List.of(DomainEvent.START, DomainEvent.DRAINED), metrics.stream().map(DomainCost::event).toList());
			var drained = metrics.getLast();
			assertEquals(key, drained.sample().key());
			int extra = maximum == 1 ? Math.min(workers - 1, HydrologyWorkers.capacity()) : 0;
			assertEquals(extra, drained.actualSlots());
			assertEquals(extra > 0, drained.drains() > 0);
			assertEquals(topology.geodesicStats().samples(), drained.geodesicSamples());
			assertEquals(topology.gridTerrainSamples(), drained.gridTerrainSamples());
		}
		assertTrue(topology.geodesicStats().samples() > 0);
		assertEquals(topology.geodesicStats().samples(), discovery.geodesicCosts().values().stream()
			.mapToLong(LandmassPreparation.GeodesicCost::landTests).sum());
		return new Run(discovery, topology.ownerships(), samples.get(), topology.gridTerrainSamples());
	}

	private static void assertDiscovery(Run serial, Run scoped) {
		assertEquals(serial.fields().stream().map(GeodesicOwnership::key).toList(), scoped.fields().stream().map(GeodesicOwnership::key).toList());
		var expected = serial.discovery();
		var actual = scoped.discovery();
		assertEquals(expected.plans().size(), actual.plans().size());
		for (int i = 0; i < expected.plans().size(); i++) {
			var plan = expected.plans().get(i);
			var other = actual.plans().get(i);
			assertEquals(plan.descriptor().id(), other.descriptor().id());
			assertEquals(plan.descriptor().contentHash(), other.descriptor().contentHash());
			assertEquals(plan.coverageLattice(), other.coverageLattice());
		}
		assertEquals(expected.skipped(), actual.skipped());
		assertEquals(expected.geodesicCosts().keySet(), actual.geodesicCosts().keySet());
		expected.geodesicCosts().forEach((id, charge) -> {
			assertEquals(charge.regionsBuilt(), actual.geodesicCosts().get(id).regionsBuilt(), id);
			assertEquals(charge.landTests(), actual.geodesicCosts().get(id).landTests(), id);
		});
	}

	private static byte[] envelope(Path root, GeodesicOwnership field) throws IOException {
		assertEquals(ArtifactKind.DOMAIN, field.key().kind());
		var codec = new GeodesicOwnershipCodec(field.key(), SEED, field.presetFingerprint());
		var store = new HydrologyArtifactStore(root, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		assertEquals(CompressionCodec.DEFLATE, store.write(field.key(), field, codec, CompressionCodec.DEFLATE));
		return Files.readAllBytes(store.directory().resolve(field.key().fileName()));
	}
}
