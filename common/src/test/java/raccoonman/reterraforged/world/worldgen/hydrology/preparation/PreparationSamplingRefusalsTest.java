package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver.OceanGuardBandException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

@Isolated("Temporarily replaces one entry in the frozen driver name table")
class PreparationSamplingRefusalsTest {

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		// The standard heightmap registers the complete, global terrain composite table.
		var preset = TestContexts.preset();
		GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null).close();
	}

	@Test
	void incompatibleTerrainTableRefusesDuringSampling(@TempDir Path directory) throws IOException {
		var request = FluvialPreparationServiceTest.request(42);
		String original = Drivers.TERRAIN_TYPES[0];
		try {
			Drivers.TERRAIN_TYPES[0] = "incompatible_test_terrain";
			assertSamplingRefusal(directory, request, Kind.UNSUPPORTED_TERRAIN_TYPES,
				"REALISTIC cannot sample drivers: RTF terrain types do not match the frozen erosion table");
		} finally {
			Drivers.TERRAIN_TYPES[0] = original;
		}
	}

	@Test
	void tooManyRealRiverMapsRefuseDuringSampling(@TempDir Path directory) throws IOException {
		var preset = rectangularPreset();
		// Terrain height bounds the island; the real continent generator still assigns every map key.
		var request = new FluvialPreparationRequest(preset, withGround(preset, new RectangularGround(Shape.LARGE)), 42, BlockPos.ZERO);
		assertSamplingRefusal(directory, request, Kind.TOO_MANY_RIVER_MAPS,
			"REALISTIC island spans too many legacy river maps");
	}

	@Test
	void narrowOceanGuardBandIsTypedWithoutJoiningTheIslands(@TempDir Path directory) throws IOException {
		var preset = rectangularPreset();
		var request = new FluvialPreparationRequest(preset, withGround(preset, new RectangularGround(Shape.SPLIT)), 42, BlockPos.ZERO);
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 1, () -> 6L << 30, input -> {
			throw new AssertionError("Unproven ocean guard must refuse before sampling the lattice");
		});
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusalsTest.assertRefusal(failure, Kind.OCEAN_GUARD_BAND_UNPROVED, "domain",
			"Island domain cannot prove a two-cell ocean guard band at (256, 0), refinement spacing 16");
		assertInstanceOf(OceanGuardBandException.class, refusal.getCause());
	}

	@Test
	void coarseMissedLandStripGrowsAndPublishesWithMonotonicSampling(@TempDir Path directory) throws IOException {
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory.resolve("parallel")), 4, () -> 6L << 30, HydrologySolver::solve);
		var sampling = new ArrayList<Double>();
		var request = borderRequest();
		var ready = service.prepare(request, () -> false, event -> {
			if (event.stage() == Stage.SAMPLING) sampling.add(event.stageProgress());
		});
		var report = ready.islands().getFirst();
		assertEquals(1, report.growthSteps());
		assertEquals(-1280, report.lattice().originX());
		assertEquals(8, report.lattice().spacing());
		assertTrue(report.lattice().enclosed());
		assertEquals(0, report.excludedNodes());
		assertEquals(0.0, sampling.getFirst());
		assertEquals(1.0, sampling.getLast());
		for (int n = 1; n < sampling.size(); n++) assertTrue(sampling.get(n - 1) <= sampling.get(n));

		var serial = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory.resolve("serial")), 1, () -> 6L << 30, HydrologySolver::solve)
			.prepare(request, () -> false, ignored -> {});
		assertEquals(report.growthSteps(), serial.islands().getFirst().growthSteps());
		assertEquals(report.storedFormHash(), serial.islands().getFirst().storedFormHash());
		assertEquals(ready.manifestKey(), serial.manifestKey());
		assertEquals(ready.manifest().island(0), serial.manifest().island(0));
	}

	@Test
	void expandedLatticeRechecksHeapBeforeResizingAndDoesNotPublish(@TempDir Path directory) throws IOException {
		var calls = new AtomicInteger();
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 4,
			() -> calls.getAndIncrement() == 0 ? 6L << 30 : 1L, input -> { throw new AssertionError("Cannot solve when resize preflight refuses"); });
		var failure = assertThrows(IOException.class, () -> service.prepare(borderRequest(), () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertEquals(2, calls.get());
		assertEquals(Kind.NOT_ENOUGH_MEMORY, refusal.kind());
		assertEquals("Fluvial sampling: " + refusal.getMessage(), failure.getMessage());
		assertEquals(FluvialQuality.DRAFT, refusal.memory().requestedQuality());
		assertNull(refusal.memory().recommendedQuality());
		assertEmptyStore(directory);
	}

	@Test
	void cancellationAtTheGrowthBoundaryDoesNotPublish(@TempDir Path directory) throws IOException {
		var calls = new AtomicInteger();
		var stop = new AtomicBoolean();
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 4, () -> {
			if (calls.incrementAndGet() == 2) stop.set(true);
			return 6L << 30;
		}, input -> { throw new AssertionError("Cancelled growth cannot solve"); });
		assertThrows(CancellationException.class, () -> service.prepare(borderRequest(), stop::get, ignored -> {}));
		assertEquals(2, calls.get());
		assertEmptyStore(directory);
	}

	@Test
	void earlierIslandKeepsOverlappingOwnershipAfterItGrows(@TempDir Path directory) throws Exception {
		long seed = 42L;
		var preset = rectangularPreset();
		preset.fluvialErosion().maximumComputedIslands = 2;
		var paired = new FluvialPreparationRequest(preset, withGround(preset, new RectangularGround(Shape.NEIGHBOURS)), seed, BlockPos.ZERO);
		var both = prepare(directory.resolve("paired"), paired);
		assertEquals(2, both.islands().size());
		var first = both.islands().getFirst();
		assertEquals(1, first.growthSteps());
		assertEquals(0, both.islands().getLast().growthSteps());
		assertEquals(-1280, first.lattice().originX());

		preset.fluvialErosion().maximumComputedIslands = 1;
		var one = new FluvialPreparationRequest(preset, withGround(preset, new RectangularGround(Shape.NEIGHBOURS)), seed, new BlockPos(-1024, 0, 0));
		var alone = prepare(directory.resolve("second-alone"), one);
		assertEquals(both.islands().getLast().domainId(), alone.islands().getFirst().domainId());
		// D9: the overlap/growth oracle still uses legacy reference computation, not canonical ownership.
		var pairedInputs = FluvialRepository.Identity.of(paired.preset(), seed);
		var pairedIdentity = new FluvialRepository.Identity(seed, pairedInputs.inputFingerprint(), FluvialInputFingerprint.settings(paired.preset().fluvialErosion()),
			pairedInputs.unitsPerNormalized(), pairedInputs.seaLevel());
		var singleInputs = FluvialRepository.Identity.of(one.preset(), seed);
		var singleIdentity = new FluvialRepository.Identity(seed, singleInputs.inputFingerprint(), FluvialInputFingerprint.settings(one.preset().fluvialErosion()),
			singleInputs.unitsPerNormalized(), singleInputs.seaLevel());
		try (var combined = FluvialRepository.open(both.storeRoot(), both.manifestKey(), pairedIdentity, 8);
			var independent = FluvialRepository.open(alone.storeRoot(), alone.manifestKey(), singleIdentity, 8)) {
			var earlier = combined.overlay().islands().getFirst().reader();
			var later = combined.overlay().islands().getLast().reader();
			var originalLater = independent.overlay().islands().getFirst().reader();
			int overlap = 0;
			var lattice = both.islands().getLast().lattice();
			for (int j = 0; j < lattice.height(); j++) {
				int z = lattice.blockZ(j);
				for (int i = 0; i < lattice.width(); i++) {
					int x = lattice.blockX(i);
					if (x >= -768 || !earlier.owned(x, z) || !originalLater.owned(x, z)) continue;
					assertFalse(later.owned(x, z), "a new west-strip block already owned by island 0 also belongs to island 1");
					overlap++;
				}
			}
			assertTrue(overlap > 0, "the grown strip and independent second island must actually share owned nodes");
		}
	}

	private static FluvialPreparationResult prepare(Path directory, FluvialPreparationRequest request) throws IOException {
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 4, () -> 6L << 30, HydrologySolver::solve);
		return service.prepare(request, () -> false, ignored -> {});
	}

	static FluvialPreparationRequest borderRequest() {
		var preset = rectangularPreset();
		return new FluvialPreparationRequest(preset, withGround(preset, new RectangularGround(Shape.BORDER)), 42, BlockPos.ZERO);
	}

	private static void assertEmptyStore(Path directory) throws IOException {
		try (var paths = Files.walk(directory)) {
			assertEquals(List.of(directory, directory.resolve("v" + HydrologyArtifactStore.STORE_VERSION)), paths.toList(), "refusal leaves no staging or published files");
		}
	}

	@Test
	void selectedSpawnInWaterDoesNotSnapToNearbyLand(@TempDir Path directory) throws IOException {
		var refusal = assertSelectedSpawnRefusal(directory, Shape.COARSE_ISLAND, new BlockPos(256, 0, 256), Stage.ANCHOR,
			Kind.SPAWN_NOT_ON_LAND, "The selected spawn point is in the water: pick a point on an island.");
		assertNull(refusal.spawnIsland());
	}

	@Test
	void selectedSpawnOnAnUnsampledSmallIslandDoesNotUseTheOtherIslandsResult(@TempDir Path directory) throws IOException {
		var refusal = assertSelectedSpawnRefusal(directory, Shape.TWO_SPAWN_ISLANDS, null, Stage.SAMPLING,
			Kind.SPAWN_NOT_ON_ISLAND, "The selected spawn point is not on the island REALISTIC found (near 256, 256): "
				+ "the land under it is too small or separate. Pick a point on that island.");
		assertEquals(new FluvialPreparationRefusedException.SpawnIsland(256, 256), refusal.spawnIsland());
	}

	private static FluvialPreparationRefusedException assertSelectedSpawnRefusal(Path directory, Shape shape, BlockPos searchCenter,
		Stage refusalStage, Kind kind, String message) throws IOException {
		var preset = rectangularPreset();
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = 128;
		preset.world().properties.spawnZ = 128;
		var request = new FluvialPreparationRequest(preset, withGround(preset, new RectangularGround(shape)), 42, searchCenter);
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 4, () -> 6L << 30, input -> {
			throw new AssertionError("Selected-spawn refusal must stop before solving");
		});
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusalsTest.assertRefusal(failure, kind, refusalStage.name().toLowerCase(java.util.Locale.ROOT), message);
		assertEmptyStore(directory);
		return refusal;
	}

	static Preset rectangularPreset() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var continent = preset.world().continent;
		continent.continentScale = 8; // MULTI_IMPROVED uses 32-block tectonic cells.
		continent.continentJitter = 0.0F;
		continent.continentSkipping = 0.0F;
		continent.continentSizeVariance = 0.0F;
		var coast = preset.world().controlPoints;
		coast.deepOcean = -0.5F;
		coast.shallowOcean = -0.375F;
		coast.beach = -0.25F;
		coast.coast = -0.125F;
		coast.inland = -0.0625F;
		preset.island().enableArchipelago = false;
		var terrain = preset.terrain();
		terrain.general.globalHorizontalScale = 1.0F;
		terrain.general.globalVerticalScale = 0.0F;
		terrain.general.fancyMountains = false;
		for (var type : List.of(
			terrain.steppe, terrain.plains, terrain.hills, terrain.dales, terrain.badlands, terrain.torridonian,
			terrain.mountains, terrain.volcano
		)) {
			type.weight = 0.0F;
			type.baseScale = 1.0F;
			type.verticalScale = 0.0F;
		}
		terrain.plateau.weight = 1.0F;
		terrain.plateau.baseScale = 1.0F;
		terrain.plateau.verticalScale = 0.0F;

		return preset;
	}

	private static void assertSamplingRefusal(Path directory, FluvialPreparationRequest request, Kind kind, String message) throws IOException {
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 4, () -> 6L << 30, input -> {
			throw new AssertionError("The sampling guard must refuse before the solver runs");
		});
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		assertEquals("Fluvial sampling: " + message, failure.getMessage());
		var refusal = assertInstanceOf(FluvialPreparationRefusedException.class, failure.getCause());
		assertSame(refusal, FluvialPreparationRefusedException.find(failure));
		assertEquals(kind, refusal.kind());
		assertEquals(message, refusal.getMessage());
		FluvialPreparationRefusalsTest.assertTranslation(refusal, failure);
	}

	static HolderGetter<Noise> withGround(Preset preset, Noise noise) {
		var original = TestContexts.noise(preset);
		ResourceKey<Noise> ground = PresetTerrainTypeNoise.GROUND;
		var registry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
		var rectangle = registry.register(ground, noise, RegistrationInfo.BUILT_IN);
		registry.freeze();
		return new HolderGetter<>() {
			@Override
			public Optional<Holder.Reference<Noise>> get(ResourceKey<Noise> key) {
				return ground.equals(key) ? Optional.of(rectangle) : original.get(key);
			}

			@Override
			public Optional<HolderSet.Named<Noise>> get(TagKey<Noise> tag) {
				return original.get(tag);
			}
		};
	}

	private enum Shape { LARGE, SPLIT, BORDER, NEIGHBOURS, COARSE_ISLAND, TWO_SPAWN_ISLANDS }

	private record RectangularGround(Shape shape) implements Noise {
		@Override
		public float compute(float x, float z, int seed) {
			boolean land = switch (this.shape) {
				case LARGE -> Math.abs(x) <= 512 && Math.abs(z) <= 512;
				case SPLIT -> x >= -128 && x <= 320 && Math.abs(z) <= 128 && (x <= 128 || x >= 160);
				case BORDER, NEIGHBOURS -> Math.abs(x) <= 96 && Math.abs(z) <= 96 || x >= -896 && x <= -96 && z == 48
					|| this.shape == Shape.NEIGHBOURS && Math.abs(x + 1024) <= 80 && Math.abs(z) <= 80;
				case COARSE_ISLAND -> disk(x, z, 256, 64);
				case TWO_SPAWN_ISLANDS -> disk(x, z, 256, 64) || disk(x, z, 128, 60);
			};
			return land ? 0.5F : 0.0F;
		}
		@Override public float minValue() { return 0.0F; }
		@Override public float maxValue() { return 0.5F; }
		@Override public Noise mapAll(Visitor visitor) { return visitor.apply(this); }
		@Override public MapCodec<? extends Noise> codec() { throw new UnsupportedOperationException("Test-only ground noise"); }

		private static boolean disk(float x, float z, int center, int radius) {
			float dx = x - center, dz = z - center;
			return dx * dx + dz * dz <= radius * radius;
		}
	}
}
