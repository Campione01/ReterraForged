package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

class SwampSurfaceFeatureTest {
	private static final int BED = 59, WATER = 62, BANK = 9080, BAR = 9083;
	private static MappedRegistry<Biome> biomes;
	private static FixedBiomeSource swamp;
	private static NoiseBasedChunkGenerator generator;
	private static GeneratorContext before, after;

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		var lookup = VanillaRegistries.createLookup();
		var vanilla = lookup.lookupOrThrow(Registries.BIOME);
		biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		swamp = new FixedBiomeSource(biomes.register(Biomes.SWAMP, vanilla.getOrThrow(Biomes.SWAMP).value(), RegistrationInfo.BUILT_IN));
		biomes.freeze();
		generator = new NoiseBasedChunkGenerator(swamp, lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD));
		before = river(8);
		after = river(9);
	}

	@AfterAll
	static void close() {
		before.close();
		after.close();
	}

	@Test
	void swampLeavesTheWaterAndItsBedOpenButStillDecoratesBesideItAndOnTheBar() {
		var cp = new ChunkPos(567, -65);
		var ordinary = place(cp, null);
		var old = place(cp, before);
		var current = place(cp, after);
		int lids = 0, patches = 0;
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				var top = cp.getBlockAt(x, WATER, z);
				var floor = cp.getBlockAt(x, BED, z);
				for (int y = BED; y <= WATER; y++) {
					var pos = cp.getBlockAt(x, y, z);
					assertEquals(ordinary.getBlockState(pos), old.getBlockState(pos), pos::toString);
				}
				if (top.getX() == BAR) {
					assertFalse(current.getBlockState(top).is(Blocks.SAND), "the dry channel bar still gets a swamp floor");
				} else if (top.getX() < BANK) {
					assertEquals(old.getBlockState(top), current.getBlockState(top), top::toString);
					assertFalse(current.getBlockState(floor).is(Blocks.STONE), floor::toString);
					if (!current.getBlockState(top).is(Blocks.WATER)) patches++;
				} else {
					if (!old.getBlockState(top).is(Blocks.WATER)) lids++;
					for (int y = BED + 1; y <= WATER; y++) {
						var pos = cp.getBlockAt(x, y, z);
						assertTrue(current.getBlockState(pos).is(Blocks.WATER), pos::toString);
					}
					assertTrue(current.getBlockState(floor).is(Blocks.STONE), floor::toString);
				}
			}
		}
		assertTrue(lids > 0, "the old swamp covered river water");
		assertTrue(patches > 0, "ordinary swamp patches survive beside the river");
	}

	@Test
	void neighbouringSwampsOutsideTheRiverNoLongerRepeatTheSameFloor() {
		checkFloor(before, after, new ChunkPos(1, 0));
	}

	@Test
	void withoutAnOverlayOnlyTheFloorPatternChanges() {
		var preset = TestContexts.withRules(TestContexts.preset(), 9);
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		try {
			checkFloor(null, context, new ChunkPos(0, 1));
		} finally {
			context.close();
		}
	}

	private static void checkFloor(GeneratorContext oldRules, GeneratorContext newRules, ChunkPos neighbour) {
		var origin = new ChunkPos(0, 0);
		var oldOrigin = place(origin, oldRules);
		var oldNext = place(neighbour, oldRules);
		var newOrigin = place(origin, newRules);
		var newNext = place(neighbour, newRules);
		int different = 0, patches = 0;
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				var a = origin.getBlockAt(x, BED, z);
				var b = neighbour.getBlockAt(x, BED, z);
				var top = neighbour.getBlockAt(x, WATER, z);
				assertEquals(oldNext.getBlockState(top), newNext.getBlockState(top), top::toString);
				if (!oldNext.getBlockState(top).is(Blocks.WATER)) patches++;
				assertFalse(newNext.getBlockState(b).is(Blocks.STONE), b::toString);
				assertEquals(oldOrigin.getBlockState(a), oldNext.getBlockState(b), b::toString);
				assertEquals(oldOrigin.getBlockState(a), newOrigin.getBlockState(a), a::toString);
				if (newOrigin.getBlockState(a) != newNext.getBlockState(b)) different++;
			}
		}
		assertTrue(patches > 0, "the swamp still has patches on the water");
		assertTrue(different > 0, "the floor pattern should cross the chunk edge");
	}

	private static ProtoChunk place(ChunkPos cp, GeneratorContext context) {
		var chunk = new ProtoChunk(cp, UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
		chunk.fillBiomesFromNoise(swamp, null);
		chunk.setPersistedStatus(ChunkStatus.NOISE);
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				chunk.setBlockState(cp.getBlockAt(x, BED, z), Blocks.STONE.defaultBlockState(), false);
				for (int y = BED + 1; y <= WATER; y++) {
					var block = cp.getBlockX(x) == BAR ? Blocks.SAND : Blocks.WATER;
					chunk.setBlockState(cp.getBlockAt(x, y, z), block.defaultBlockState(), false);
				}
			}
		}
		chunk.setPersistedStatus(ChunkStatus.CARVERS);
		Heightmap.primeHeightmaps(chunk, ChunkStatus.FINAL_HEIGHTMAPS);
		var origin = cp.getBlockAt(0, chunk.getMinBuildHeight(), 0);
		var level = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class },
			(proxy, method, args) -> {
				if (method.getName().equals("getChunk") && origin.equals(args[0])) return chunk;
				throw new AssertionError(method);
			});
		var config = new SwampSurfaceFeature.Config(Blocks.CLAY.defaultBlockState(), Blocks.GRAVEL.defaultBlockState(), Blocks.DIRT.defaultBlockState());
		var ctx = new FeaturePlaceContext<>(Optional.empty(), level, generator, RandomSource.create(42L), origin, config);
		var feature = new SwampSurfaceFeature(SwampSurfaceFeature.Config.CODEC);
		if (context == null) feature.place(ctx);
		else feature.place(ctx, context);
		return chunk;
	}

	private static GeneratorContext river(int rules) {
		var preset = TestContexts.withRules(TestContexts.preset(), rules);
		var levels = new Levels(preset);
		var overlay = new FluvialOverlay() {
			@Override public boolean intersects(float minX, float minZ, float maxX, float maxZ) { return maxX >= BANK && minX < BANK + 8; }
			@Override public boolean owns(float x, float z) { return x >= BANK && x < BANK + 8; }

			@Override
			public void mark(Cell cell, float x, float z) {
				switch ((int) x - BANK) {
					case 4 -> FluvialMarks.deltaArm(cell, 8);
					case 5 -> FluvialMarks.lake(cell, false, levels.scale(WATER));
					case 6 -> FluvialMarks.rill(cell, new RillPlan.Column((int) x, (int) z, BED, WATER), levels.scale(WATER));
					case 7 -> {
						FluvialMarks.dry(cell, FluvialLandform.SEA);
						cell.fluvialFlags = Cell.RIVER_SURFACE | Cell.MOUTH_WATER;
						FluvialMarks.mouthWater(cell);
					}
					default -> FluvialMarks.channel(cell, 8);
				}
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				cell.height = ((x == BAR ? WATER : BED) + 0.5F) / levels.worldHeight;
				if (cell.fluvialLandform != FluvialLandform.SEA) cell.fluvialWaterLevel = levels.scale(WATER);
				return true;
			}
		};
		return GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
	}
}
