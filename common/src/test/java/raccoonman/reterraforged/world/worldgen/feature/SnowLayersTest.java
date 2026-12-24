package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FreezeTestChunk;

/** The snow option on a chunk of the default world that has flat and steep ground, covered with one layer as the game's freeze step leaves it. */
class SnowLayersTest {
	private static final ChunkPos POS = new ChunkPos(-144, -196);
	private static final int COLUMNS = 16 * 16;
	private static final BlockState GRASS = Blocks.GRASS_BLOCK.defaultBlockState().setValue(GrassBlock.SNOWY, true);
	private static final SnowLayerSettings STILL = new SnowLayerSettings(true, 8, 0, 24, 90);
	private static final float[] HEIGHT = new float[COLUMNS];
	private static GeneratorContext context;
	private static Holder<Biome> snowy;
	private static Holder<Biome> warm;

	@BeforeAll
	static void loadTerrain() {
		TestContexts.bootstrapMinecraft();
		var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		snowy = biomes.getOrThrow(Biomes.SNOWY_PLAINS);
		warm = biomes.getOrThrow(Biomes.PLAINS);
		context = TestContexts.cached(42);
		var terrain = context.cache.provideAtChunk(POS.x, POS.z).getChunkReader(POS.x, POS.z);
		for (int i = 0; i < COLUMNS; i++) {
			HEIGHT[i] = terrain.getHeight(i % 16, i / 16) * context.levels.worldHeight;
		}
	}

	@Test
	void offAndADimensionWithoutRtfTerrainChangeNothing() {
		ChunkAccess chunk = snowyChunk();
		List<BlockState> before = blocks(chunk);
		context.preset.miscellaneous().snowLayers = new SnowLayerSettings();
		SnowLayers.raise(context, null, chunk);
		assertEquals(before, blocks(chunk));
		context.preset.miscellaneous().snowLayers = STILL;
		SnowLayers.raise(null, null, chunk);
		assertEquals(before, blocks(chunk));
	}

	@Test
	void flatSnowShowsTheHeightTheBlocksLoseAndSteepGroundKeepsOneLayer() {
		int[] everywhere = layers(raised(STILL, snowyChunk(), openCountry()));
		ChunkAccess limited = raised(new SnowLayerSettings(true, 8, 0, 24, 30), snowyChunk(), openCountry());
		int[] gentleOnly = layers(limited);
		int flat = 0, steep = 0, deepOnSteep = 0;
		for (int z = 1; z < 15; z++) {
			for (int x = 1; x < 15; x++) {
				int i = z * 16 + x;
				float east = HEIGHT[i + 1] - HEIGHT[i], west = HEIGHT[i] - HEIGHT[i - 1], south = HEIGHT[i + 16] - HEIGHT[i], north = HEIGHT[i] - HEIGHT[i - 16];
				if (Math.max(Math.max(Math.abs(east), Math.abs(west)), Math.max(Math.abs(south), Math.abs(north))) < 0.2F) {
					flat++;
					assertEquals(Math.max(1, Math.round((HEIGHT[i] - (int) HEIGHT[i]) * 8)), everywhere[i], "column " + i);
					assertEquals(everywhere[i], gentleOnly[i], "column " + i);
				} else if (Math.max(Math.abs(east + west), Math.abs(south + north)) / 2 > 1.2F) {
					steep++;
					deepOnSteep += everywhere[i] > 1 ? 1 : 0;
					assertEquals(1, gentleOnly[i], "column " + i);
				}
			}
		}
		assertTrue(flat >= 20 && steep >= 20 && deepOnSteep > 0, flat + " flat, " + steep + " steep, " + deepOnSteep + " of them deep without the limit");
		for (int i = 0; i < COLUMNS; i++) {
			assertEquals(gentleOnly[i] > 1 ? Blocks.DIRT.defaultBlockState() : GRASS, limited.getBlockState(ground(i)), "grass dies under more than one layer, column " + i);
		}
	}

	@Test
	void wavesAndTheMostLayersStayInTheirRange() {
		int[] still = layers(raised(STILL, snowyChunk(), openCountry()));
		int[] waves = layers(raised(new SnowLayerSettings(true, 8, 4, 8, 90), snowyChunk(), openCountry()));
		assertTrue(columns(i -> waves[i] > still[i]).length > 0 && columns(i -> waves[i] < still[i]).length > 0, "crests and troughs");
		assertEquals(0, columns(i -> Math.abs(waves[i] - still[i]) > 4 / 2 + 1).length, "half the wave height and one layer of rounding");
		int[] shallow = layers(raised(new SnowLayerSettings(true, 2, 0, 24, 90), snowyChunk(), openCountry()));
		assertEquals(0, columns(i -> shallow[i] < 1 || shallow[i] > 2).length);
		assertTrue(columns(i -> shallow[i] == 2).length > 0);
	}

	@Test
	void snowRunsOutTowardsBareGroundButNotTowardsPlants() {
		int[] open = layers(raised(STILL, snowyChunk(), openCountry()));
		int spot = columns(i -> i % 16 < 15 && open[i + 1] >= 6)[0];
		for (BlockState cover : List.of(Blocks.STONE.defaultBlockState(), Blocks.AIR.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState())) {
			ChunkAccess chunk = snowyChunk();
			chunk.setBlockState(ground(spot).above(), cover, false);
			raised(STILL, chunk, openCountry());
			assertEquals(cover, chunk.getBlockState(ground(spot).above()));
			assertEquals(cover.is(Blocks.SHORT_GRASS) ? open[spot + 1] : 1, layers(chunk)[spot + 1], "snow beside " + cover);
		}
		// The same past the chunk's edge, where only terrain, water and biomes are final.
		assertTrue(columns(i -> i % 16 == 15 && open[i] > 1).length > 0);
		int edge = POS.getMaxBlockX() + 1;
		for (WorldGenLevel around : List.of(
				around(pos -> pos.getX() == edge ? Blocks.WATER.defaultBlockState() : GRASS, pos -> snowy),
				around(pos -> GRASS, pos -> pos.getX() == edge ? warm : snowy))) {
			int[] beside = layers(raised(STILL, snowyChunk(), around));
			assertEquals(16, columns(i -> i % 16 == 15 && beside[i] == 1).length);
			assertEquals(0, columns(i -> i % 16 < 12 && beside[i] != open[i]).length, "beyond the reach");
		}
	}

	@Test
	void deeperSnowStaysAndASecondRunChangesNothing() {
		int[] open = layers(raised(STILL, snowyChunk(), openCountry()));
		int spot = columns(i -> open[i] < 4)[0];
		ChunkAccess chunk = snowyChunk();
		chunk.setBlockState(ground(spot).above(), Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 7), false);
		raised(STILL, chunk, openCountry());
		assertEquals(7, layers(chunk)[spot]);
		List<BlockState> once = blocks(chunk);
		raised(STILL, chunk, openCountry());
		assertEquals(once, blocks(chunk));
	}

	private static ChunkAccess raised(SnowLayerSettings settings, ChunkAccess chunk, WorldGenLevel around) {
		context.preset.miscellaneous().snowLayers = settings;
		SnowLayers.raise(context, around, chunk);
		return chunk;
	}

	private static ChunkAccess snowyChunk() {
		var chunk = new FreezeTestChunk(POS, warm);
		chunk.setPersistedStatus(ChunkStatus.CARVERS);
		for (int i = 0; i < COLUMNS; i++) {
			chunk.setBlockState(ground(i), GRASS, false);
			chunk.setBlockState(ground(i).above(), Blocks.SNOW.defaultBlockState(), false);
		}
		return chunk;
	}

	private static WorldGenLevel openCountry() {
		return around(pos -> GRASS, pos -> snowy);
	}

	/** The land outside the chunk, all at one height. */
	private static WorldGenLevel around(Function<BlockPos, BlockState> surface, Function<BlockPos, Holder<Biome>> biome) {
		return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class }, (proxy, method, args) -> switch (method.getName()) {
			case "getHeight" -> 101;
			case "getBlockState" -> surface.apply(outside(args[0]));
			case "getBiome" -> biome.apply(outside(args[0]));
			default -> throw new AssertionError(method);
		});
	}

	private static BlockPos outside(Object pos) {
		assertNotEquals(POS, new ChunkPos((BlockPos) pos), "the chunk itself is read directly");
		return (BlockPos) pos;
	}

	private static BlockPos ground(int column) {
		return POS.getBlockAt(column % 16, context.levels.scale(HEIGHT[column] / context.levels.worldHeight), column / 16);
	}

	private static int[] layers(ChunkAccess chunk) {
		return IntStream.range(0, COLUMNS).map(i -> chunk.getBlockState(ground(i).above()).getOptionalValue(SnowLayerBlock.LAYERS).orElse(0)).toArray();
	}

	private static List<BlockState> blocks(ChunkAccess chunk) {
		List<BlockState> blocks = new ArrayList<>();
		for (int i = 0; i < COLUMNS; i++) {
			for (int dy = -1; dy <= 2; dy++) {
				blocks.add(chunk.getBlockState(ground(i).above(dy)));
			}
		}
		return blocks;
	}

	private static int[] columns(IntPredicate test) {
		return IntStream.range(0, COLUMNS).filter(test).toArray();
	}
}
