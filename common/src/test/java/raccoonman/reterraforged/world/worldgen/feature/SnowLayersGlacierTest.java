package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FreezeTestChunk;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.GlacierBlocks;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** The snow of a finished chunk on a glacier: the debris and the cracks that were drawn for it stay in sight, its snow stays snow. */
class SnowLayersGlacierTest {
	private static final ChunkPos POS = new ChunkPos(3, -5);
	private static final int COLUMNS = 16 * 16;
	private static final int ROOF = 150;
	/** Every cover in stripes, on the northern half of each chunk. The southern half is ordinary ground at the same height. */
	private static final IntBinaryOperator STRIPES = (x, z) -> (z & 15) < 8 ? 1 + Math.floorMod(x, 6) : 0;
	private static Holder<Biome> snowy;
	private final AtomicInteger cells = new AtomicInteger(), asked = new AtomicInteger();
	private GeneratorContext context;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		snowy = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.FROZEN_PEAKS);
	}

	@AfterEach
	void close() {
		if (this.context != null) this.context.close();
	}

	@Test
	void debrisAndCracksShowWithoutAnySnowSetting() {
		this.assertBandsShow(settings -> {}, true);
		assertEquals(0, this.cells.get(), "no terrain is read for it");
	}

	@Test
	void debrisAndCracksShowWithNaturalSnow() {
		this.assertBandsShow(settings -> settings.naturalSnowDecorator = true, true);
	}

	@Test
	void debrisAndCracksShowWithSmoothLayers() {
		this.assertBandsShow(settings -> settings.smoothLayerDecorator = true, false);
	}

	@Test
	void debrisAndCracksShowWithTheSnowLayersOption() {
		this.assertBandsShow(settings -> settings.snowLayers = new SnowLayerSettings(true, 8, 0, 24, 90), false);
	}

	@Test
	void theSnowBesideABandRunsOutAlsoAcrossTheChunksEdge() {
		IntBinaryOperator band = (x, z) -> x > POS.getMaxBlockX() ? GlacierIce.GRAVEL : GlacierIce.SNOW;
		this.make(settings -> settings.snowLayers = new SnowLayerSettings(true, 8, 0, 24, 90), true, band);
		ChunkAccess chunk = this.snowed(band);
		SnowLayers.raise(this.context, around(band), chunk);
		for (int z = 0; z < 16; z++) {
			assertEquals(1, chunk.getBlockState(above(15 + 16 * z)).getValue(SnowLayerBlock.LAYERS), "row " + z);
			assertTrue(chunk.getBlockState(above(8 + 16 * z)).getValue(SnowLayerBlock.LAYERS) > 1, "row " + z);
		}
	}

	@Test
	void aWorldWithoutGlaciersIsNotAsked() {
		this.make(settings -> {}, false, STRIPES);
		assertNull(SnowErosion.of(this.context));
		ChunkAccess chunk = this.snowed(STRIPES);
		List<BlockState> before = blocks(chunk);
		SnowLayers.raise(this.context, null, chunk);
		assertEquals(before, blocks(chunk));
		assertEquals(0, this.asked.get());
	}

	@Test
	void groundWithoutIceAsksForNoneAndReadsNoTerrain() {
		this.make(settings -> {}, true, (x, z) -> 0);
		ChunkAccess chunk = this.snowed((x, z) -> 0);
		for (int i = 0; i < COLUMNS; i++) chunk.setBlockState(above(i).below(), Blocks.GRASS_BLOCK.defaultBlockState(), false);
		List<BlockState> before = blocks(chunk);
		SnowLayers.raise(this.context, null, chunk);
		assertEquals(before, blocks(chunk));
		assertEquals(0, this.asked.get() + this.cells.get());
	}

	private void assertBandsShow(Consumer<MiscellaneousSettings> settings, boolean oneLayer) {
		this.make(settings, true, STRIPES);
		ChunkAccess chunk = this.snowed(STRIPES);
		// Something stands in the place of the gravel, and something on it.
		int house = 3, tree = 9;
		assertEquals(GlacierIce.GRAVEL, STRIPES.applyAsInt(above(house).getX(), 0));
		assertEquals(GlacierIce.GRAVEL, STRIPES.applyAsInt(above(tree).getX(), 0));
		chunk.setBlockState(above(house).below(), Blocks.SPRUCE_PLANKS.defaultBlockState(), false);
		chunk.setBlockState(above(tree), Blocks.SPRUCE_LOG.defaultBlockState(), false);
		SnowLayers.raise(this.context, around(STRIPES), chunk);

		int shown = 0, white = 0;
		for (int i = 0; i < COLUMNS; i++) {
			BlockPos pos = above(i);
			int cover = STRIPES.applyAsInt(pos.getX(), pos.getZ());
			BlockState top = chunk.getBlockState(pos);
			boolean bare = isBare(cover);
			if (i == tree) {
				assertTrue(top.is(Blocks.SPRUCE_LOG));
			} else if (bare && i != house) {
				assertTrue(top.isAir(), "column " + i + " under " + top);
				assertEquals(GlacierBlocks.top(ice(cover)), chunk.getBlockState(pos.below()), "column " + i);
				shown++;
			} else if (cover == GlacierIce.PACKED) {
				assertTrue(top.isAir(), "the game lays none there, column " + i);
			} else {
				assertTrue(top.is(Blocks.SNOW), "column " + i);
				if (oneLayer) assertEquals(Blocks.SNOW.defaultBlockState(), top, "column " + i);
				white++;
			}
		}
		assertTrue(shown > 60 && white > 140, shown + " in sight, " + white + " white");
		List<BlockState> once = blocks(chunk);
		SnowLayers.raise(this.context, around(STRIPES), chunk);
		assertEquals(once, blocks(chunk), "a second run changes nothing");
	}

	private static boolean isBare(int cover) {
		return cover == GlacierIce.BLUE || cover == GlacierIce.GRAVEL || cover == GlacierIce.ANDESITE || cover == GlacierIce.GRIT;
	}

	@Test
	void aFarViewIsToldTheSameBareColumns() {
		for (boolean natural : new boolean[] { false, true }) {
			this.close();
			this.make(settings -> settings.naturalSnowDecorator = natural, true, STRIPES);
			var terrain = this.context.cache.provideAtChunk(POS.x, POS.z).getChunkReader(POS.x, POS.z);
			var erosion = SnowErosion.of(this.context);
			assertNotNull(erosion);
			var cell = new Cell();
			for (int i = 0; i < COLUMNS; i++) {
				BlockPos pos = above(i);
				int cover = STRIPES.applyAsInt(pos.getX(), pos.getZ());
				terrain.read(i % 16, i / 16, cell);
				assertEquals(cover != 0, cell.fluvialLandform == FluvialLandform.GLACIER, "column " + i);
				assertEquals(isBare(cover), erosion.bares(pos.getX(), pos.getZ(), cell), "column " + i);
			}
		}
	}

	/**
	 * From west to east: snow, the blue floor of a crack, the snow bridge over one, gravel a block lower, a step down to tuff, a brook that
	 * flows and one that stands, ordinary gravel. The game's own step freezes and lays the snow, then ours runs.
	 */
	@Test
	void afterTheGamesOwnStepNoSnowHangsInTheAirAndTheBrookIsAsItWas() {
		int[] roofs = { 150, 150, 150, 150, 138, 138, 150, 150, 149, 149, 145, 140, 140, 141, 141, 141 };
		int[] covers = { 1, 1, 1, 1, GlacierIce.BLUE, GlacierIce.BLUE, 1, 1, GlacierIce.GRAVEL, GlacierIce.GRAVEL, GlacierIce.GRIT, 0, 0, 0, 0, 0 };
		assertEquals(1, GlacierIce.SNOW);
		int bridge = 6, flowing = 11, standing = 12;
		IntBinaryOperator cover = (x, z) -> covers[x & 15], roof = (x, z) -> roofs[x & 15];
		for (boolean option : new boolean[] { false, true }) {
			this.close();
			this.make(settings -> settings.snowLayers = option ? new SnowLayerSettings(true, 8, 0, 24, 90) : new SnowLayerSettings(), true, cover, roof);
			var chunk = new FreezeTestChunk(POS, VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS));
			chunk.setPersistedStatus(ChunkStatus.CARVERS);
			for (int i = 0; i < COLUMNS; i++) {
				int x = i % 16;
				for (int y = 130; y <= roofs[x]; y++) {
					boolean gap = (x == bridge || x == bridge + 1) && y > roofs[x] - GlacierIce.BRIDGE_FLOOR_DEPTH && y <= roofs[x] - GlacierIce.CAP_BLOCKS;
					BlockState block = y == roofs[x] ? surface(cover, POS.getBlockAt(x, y, i / 16)) : gap ? Blocks.AIR.defaultBlockState() : Blocks.PACKED_ICE.defaultBlockState();
					if (y == roofs[x] && x == flowing) block = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 2);
					if (y == roofs[x] && x == standing) block = Blocks.WATER.defaultBlockState();
					chunk.setBlockState(POS.getBlockAt(x, y, i / 16), block, false);
				}
			}
			var game = chunk.reader();
			var level = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class }, (proxy, method, args) -> {
				boolean inside = !(args != null && args[0] instanceof BlockPos pos) || POS.equals(new ChunkPos(pos));
				return switch (method.getName()) {
					case "ensureCanWrite" -> true;
					case "getHeight" -> roofs[(int) args[1] & 15] + 1;
					case "getBiome" -> snowy;
					case "getBrightness" -> (((BlockPos) args[1]).getX() & 15) == standing ? 15 : 0;
					case "setBlock" -> chunk.setBlockState((BlockPos) args[0], (BlockState) args[1], false) != null;
					case "getBlockState" -> inside ? chunk.getBlockState((BlockPos) args[0]) : surface(cover, (BlockPos) args[0]);
					default -> method.invoke(game, args);
				};
			});
			assertTrue(Feature.FREEZE_TOP_LAYER.place(NoneFeatureConfiguration.INSTANCE, level, null, RandomSource.create(1), POS.getWorldPosition()));
			assertTrue(chunk.getBlockState(POS.getBlockAt(4, 139, 3)).is(Blocks.SNOW), "the game snows into the crack");
			assertTrue(chunk.getBlockState(POS.getBlockAt(8, 150, 3)).is(Blocks.SNOW), "and on the gravel");
			SnowLayers.raise(this.context, level, chunk);

			for (int i = 0; i < COLUMNS; i++) {
				int x = i % 16;
				boolean water = x == flowing || x == standing;
				for (int y = 131; y < 160; y++) {
					BlockPos pos = POS.getBlockAt(x, y, i / 16);
					BlockState block = chunk.getBlockState(pos);
					boolean snow = y == roofs[x] + 1 && !isBare(covers[x]) && !water;
					assertEquals(snow, block.is(Blocks.SNOW), pos + " " + block);
					if (snow) assertTrue(chunk.getBlockState(pos.below()).blocksMotion(), "in the air at " + pos);
					if (y > roofs[x] && !snow) assertTrue(block.isAir(), pos + " " + block);
				}
				if (water) {
					assertEquals(x == flowing ? Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 2) : Blocks.WATER.defaultBlockState(),
						chunk.getBlockState(POS.getBlockAt(x, roofs[x], i / 16)));
				}
			}
		}
	}

	private void make(Consumer<MiscellaneousSettings> settings, boolean glaciers, IntBinaryOperator covers) {
		this.make(settings, glaciers, covers, (x, z) -> ROOF);
	}

	private void make(Consumer<MiscellaneousSettings> settings, boolean glaciers, IntBinaryOperator covers, IntBinaryOperator roofs) {
		Preset preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.glaciers().enabled = glaciers;
		var miscellaneous = preset.miscellaneous();
		miscellaneous.naturalSnowDecorator = miscellaneous.smoothLayerDecorator = false;
		miscellaneous.snowLayers = new SnowLayerSettings();
		settings.accept(miscellaneous);
		// The height loses half a block, so the settings that show it have something to raise.
		int units = new Levels(preset).worldHeight;
		this.context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, new FluvialOverlay() {
			@Override
			public boolean owns(float x, float z) {
				return true;
			}

			@Override
			public void mark(Cell cell, float x, float z) {
				cell.erosionMask = true;
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				SnowLayersGlacierTest.this.cells.incrementAndGet();
				int blockX = (int) Math.floor(x), blockZ = (int) Math.floor(z);
				cell.height = WaterSurfaceResolver.encodedFloor(Float.NaN, roofs.applyAsInt(blockX, blockZ), units);
				if (glaciers && covers.applyAsInt(blockX, blockZ) != 0) cell.fluvialLandform = FluvialLandform.GLACIER;
				return true;
			}

			@Override
			public long glacier(int x, int z) {
				SnowLayersGlacierTest.this.asked.incrementAndGet();
				return ice(covers.applyAsInt(x, z), roofs.applyAsInt(x, z));
			}
		});
		assertEquals(units, this.context.levels.worldHeight);
	}

	private static long ice(int cover) {
		return ice(cover, ROOF);
	}

	private static long ice(int cover, int roof) {
		return cover == 0 ? 0 : 100L | 101L << 16 | (long) roof << 32 | (long) cover << 48;
	}

	private ChunkAccess snowed(IntBinaryOperator covers) {
		var chunk = new FreezeTestChunk(POS, VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS));
		chunk.setPersistedStatus(ChunkStatus.CARVERS);
		for (int i = 0; i < COLUMNS; i++) {
			BlockPos pos = above(i);
			BlockState top = surface(covers, pos);
			chunk.setBlockState(pos.below(), top, false);
			if (!top.is(Blocks.PACKED_ICE)) chunk.setBlockState(pos, Blocks.SNOW.defaultBlockState(), false);
		}
		return chunk;
	}

	/** Gravel off the ice too, which keeps its snow like any other ground. */
	private static BlockState surface(IntBinaryOperator covers, BlockPos pos) {
		int cover = covers.applyAsInt(pos.getX(), pos.getZ());
		return cover == 0 ? Blocks.GRAVEL.defaultBlockState() : GlacierBlocks.top(ice(cover));
	}

	private static WorldGenLevel around(IntBinaryOperator covers) {
		return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class }, (proxy, method, args) -> switch (method.getName()) {
			case "getHeight" -> ROOF + 1;
			case "getBlockState" -> surface(covers, (BlockPos) args[0]);
			case "getBiome" -> snowy;
			default -> throw new AssertionError(method);
		});
	}

	private static BlockPos above(int column) {
		return POS.getBlockAt(column % 16, ROOF + 1, column / 16);
	}

	private static List<BlockState> blocks(ChunkAccess chunk) {
		List<BlockState> blocks = new ArrayList<>();
		for (int i = 0; i < COLUMNS; i++) {
			for (int dy = -1; dy <= 1; dy++) blocks.add(chunk.getBlockState(above(i).above(dy)));
		}
		return blocks;
	}
}
