package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CoarseLandObservations;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore.Stage;

/** Standalone synthetic writer and cold verifier for the externally guarded D375 process kills. */
public final class GeodesicCheckpointProcess {
	private static final long SEED = 42L;
	private static final ArtifactFingerprint WORLD = ArtifactFingerprint.hashUtf8("D375 synthetic world");
	private static final IslandDomainFingerprint PRESET = new IslandDomainFingerprint(
		ArtifactFingerprint.hashUtf8("D375 synthetic terrain").value());
	private static final int FINE = GeodesicLandRegion.FINE_SPACING;
	private static final int COARSE = CoarseLandObservations.SPACING;
	private static final int PAGE = GeodesicOwnershipStore.PAGE_BLOCKS;
	private static final int A_Z = 8 * COARSE;
	private static final int A_END = 2 * COARSE;
	private static final int B_END = 600 * FINE;
	static final Sample A_START = new Sample(0, A_Z);
	static final Sample B_START = new Sample(0, 0);
	static final Sample B_MIDDLE = new Sample(PAGE, 0);
	static final Sample B_EAST = new Sample(2 * PAGE, 0);

	private GeodesicCheckpointProcess() { }

	record Sample(int x, int z) { }
	record Regions(GeodesicOwnership a, GeodesicOwnership b) { }

	public static void main(String[] args) throws Exception {
		if (args.length != 3) throw new IllegalArgumentException("Use write|verify <synthetic store> <checkpoint stage>");
		Path directory = Path.of(args[1]).toAbsolutePath().normalize();
		Stage stage = Stage.valueOf(args[2]);
		if (stage == Stage.INTENT_WRITTEN) throw new IllegalArgumentException("Live checkpointing has no new intent frame");
		switch (args[0]) {
			case "write" -> write(directory, stage);
			case "verify" -> {
				verify(directory, stage);
				System.out.println("D375 VERIFIED " + stage + " " + ProcessHandle.current().pid());
			}
			default -> throw new IllegalArgumentException("Unknown fixture command " + args[0]);
		}
	}

	private static void write(Path directory, Stage checkpoint) throws IOException {
		Files.createDirectory(directory);
		Regions regions = regions();
		try (GeodesicOwnershipStore store = open(directory)) {
			store.publish(regions.a());
			CountDownLatch suspended = new CountDownLatch(1);
			store.probe(stage -> {
				if (stage != checkpoint || (stage == Stage.PAGE_PUBLISHED && !Files.isRegularFile(page(directory, 1, 0)))) return;
				System.out.println("D375 CHECKPOINT " + checkpoint + " " + ProcessHandle.current().pid());
				System.out.flush();
				try {
					if (!suspended.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("Checkpoint wait expired");
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException("Checkpoint wait interrupted", interrupted);
				}
			});
			store.publish(regions.b());
			throw new IllegalStateException("Writer continued past the " + checkpoint + " checkpoint");
		}
	}

	private static void verify(Path directory, Stage checkpoint) throws IOException {
		Regions regions = regions();
		require(!Files.exists(index(directory).resolve("publication.pending")), "Live publication left a pending frame");
		require(Files.isRegularFile(page(directory, 1, 0)) == (checkpoint == Stage.PAGE_PUBLISHED), "Unexpected middle-page state");
		require(!Files.exists(page(directory, 2, 0)), "The eastern page was published before the checkpoint");
		try (GeodesicOwnershipStore store = open(directory)) {
			requireCanonical(store, regions.a());
			requireCanonical(store, regions.b());
			requirePoint(store, regions.a(), A_START);
			requirePoint(store, regions.a(), new Sample(A_START.x() + FINE, A_START.z()));
			if (checkpoint == Stage.GEOMETRY_VERIFIED) {
				require(store.findPoint(B_START.x(), B_START.z()).isEmpty(), "B appeared in the old catalog");
				require(store.coarseSample(0, 0) == -1, "B appeared in the old coarse projection");
				require(store.publish(regions.b()).equals(regions.b().key()), "Republishing B changed its key");
			}
			requirePoint(store, regions.b(), B_START);
			requirePoint(store, regions.b(), new Sample(B_MIDDLE.x() + FINE, B_MIDDLE.z()));
			requirePoint(store, regions.b(), new Sample(B_EAST.x() + FINE, B_EAST.z()));
			require(store.coarseSample(0, 0) == 1, "B's coarse LAND sample was lost");
			require(store.coarseSample(0, 1) == 0, "B's coarse SEA sample was lost");
			require(store.coarseSample(1000, 1000) == -1, "Unknown ground acquired a coarse observation");
		}
		try (GeodesicOwnershipStore cold = open(directory)) {
			var screen = cold.screenView();
			requireProjection(screen, regions.a(), A_START);
			requireProjection(screen, regions.b(), B_START);
			requireProjection(screen, regions.b(), B_MIDDLE);
			requireProjection(screen, regions.b(), B_EAST);
			require(cold.stats().geometryLoads() == 0, "Passive screen reads decoded a canonical envelope");
		}
	}

	static GeodesicOwnershipStore open(Path directory) throws IOException {
		var artifacts = HydrologyArtifactStore.at(directory, LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.WORLD);
		return GeodesicOwnershipStore.checkpointed(artifacts, WORLD, SEED, PRESET, () -> Long.MAX_VALUE, () -> {});
	}

	static Path index(Path directory) {
		return directory.resolve(GeodesicOwnershipStore.INDEX_DIRECTORY);
	}

	static Path page(Path directory, int x, int z) {
		return index(directory).resolve("pages").resolve(x + "_" + z + ".page");
	}

	static Regions regions() { return regions(SEED, PRESET); }

	static Regions regions(long seed, IslandDomainFingerprint preset) {
		TerrainSurfaceSampler terrain = (x, z, sample) -> {
			boolean land = x >= 0 && x % FINE == 0 && (z == A_Z && x <= A_END || z == 0 && x <= B_END);
			int elevation = land ? 1 : 0;
			sample.set(elevation, elevation, .25F, .5F, 0, 0);
		};
		return new Regions(row(seed, preset, terrain, A_Z), row(seed, preset, terrain, 0));
	}

	private static GeodesicOwnership row(long seed, IslandDomainFingerprint preset, TerrainSurfaceSampler terrain, int z) {
		GeodesicLandRegion region = new GeodesicLandRegions(terrain, () -> false).regionAt(0, z).orElseThrow();
		long[] sources = new long[region.coarseSourceCount()];
		for (int index = 0; index < sources.length; index++) sources[index] = region.coarseSource(index);
		Arrays.sort(sources);
		int lastX = HydrologyDomainDescriptor.unpackX(sources[sources.length - 1]) * COARSE;
		HydrologyBounds land = new HydrologyBounds(0, z, lastX, z).expand(COARSE);
		HydrologyBounds sample = land.expand(2 * COARSE);
		int version = LandmassKind.COARSE.identityVersion();
		long[] empty = new long[0];
		long hash = HydrologyDomainIntegrity.hash(seed, preset.value(), version, 0, z, land, sample, COARSE, 16, 2, sources, empty, empty);
		var owner = new HydrologyDomainDescriptor(HydrologyDomainId.create(seed, preset, 0, z, version),
			seed, preset, version, 0, z, land, sample, COARSE, 16, 2, sources, empty, empty, hash);
		var observations = CoarseLandObservations.capture(region.bounds(), terrain, () -> false, ignored -> { });
		return GeodesicOwnership.restore(seed, preset, region, List.of(owner), ignored -> 0, null, observations, ignored -> { });
	}

	static void requireCanonical(GeodesicOwnershipStore store, GeodesicOwnership expected) throws IOException {
		var codec = new GeodesicOwnershipCodec(expected.key(), SEED, PRESET);
		require(Arrays.equals(codec.serialize(expected), codec.serialize(store.load(expected.key()))),
			"The canonical envelope changed from " + expected.key().fileName());
	}

	static void requirePoint(GeodesicOwnershipStore store, GeodesicOwnership expected, Sample sample) throws IOException {
		var actual = store.findPoint(sample.x(), sample.z()).orElseThrow(() -> new IOException("Missing point " + sample));
		int index = expected.region().indexOfFine(sample.x() / FINE, sample.z() / FINE);
		int sourceIndex = expected.region().sourceOrdinalAtNode(index);
		var expectedOwner = expected.ownerAtNode(index);
		require(actual.key().equals(expected.key()), "Wrong region at " + sample);
		require(actual.owner() != null && actual.owner().id().equals(expectedOwner.id())
			&& actual.owner().contentHash() == expectedOwner.contentHash(), "Wrong owner at " + sample);
		require(Objects.equals(actual.coarseSite(), expected.region().coarseSource(sourceIndex))
			&& actual.distanceSteps() == expected.region().distanceStepsAtNode(index), "Wrong label at " + sample);
	}

	private static void requireProjection(GeodesicOwnershipStore.ScreenView screen, GeodesicOwnership expected, Sample sample) throws IOException {
		var page = screen.page(Math.floorDiv(sample.x(), PAGE), Math.floorDiv(sample.z(), PAGE));
		int x = Math.floorMod(sample.x(), PAGE) / COARSE;
		int z = Math.floorMod(sample.z(), PAGE) / COARSE;
		int index = expected.region().indexOfFine(sample.x() / FINE, sample.z() / FINE);
		require(page != null && page.terrain(x, z) == 1
			&& expected.ownerAtNode(index).id().value().equals(page.owner(x, z)), "Wrong passive projection at " + sample);
	}

	private static void require(boolean condition, String message) throws IOException {
		if (!condition) throw new IOException(message);
	}
}
