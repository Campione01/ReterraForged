package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialSurfaceRule;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * RTF's desert crust and REALISTIC water, on a ProtoChunk: a sand bed at 100 under water 101..118 in a lake column of the water
 * fixture, with a cell steep enough (gradient 0.35) and high enough for the crust. The water is left as it is; a dry column of the
 * same overlay and the same column without an overlay get the crust, the latter without any cell lookup.
 */
public class ErodeFeatureDesertTest {
	static final int SEED = 0, MIN_Y = 0, HEIGHT = 256, BED = 100, TOP = 118;
	static Preset preset;
	static Levels levels;
	static WaterFixtureOverlay fixture;
	static MappedRegistry<Biome> biomes;
	static int[] lake, dry;
	static final List<GeneratorContext> CONTEXTS = new ArrayList<>();

	/** A8 probes the same predicate reached after the desert crust eligibility checks. */
	public static boolean desertWetted(GeneratorContext context, Cell cell) {
		return ErodeFeature.desertWetted(context, cell);
	}

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		preset = TestContexts.preset();
		GeneratorContext probe = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
		levels = probe.levels;
		Heightmap heightmap = probe.generator.getHeightmap();
		long centre = heightmap.continent().getNearestCenter(0, 0);
		int[] site = WaterFixtureOverlay.findSite(heightmap, levels, 16 << TestContexts.TILE_SIZE, PosUtil.unpackLeft(centre), PosUtil.unpackRight(centre));
		fixture = new WaterFixtureOverlay(heightmap, levels, site[0], site[1]);
		probe.close();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.register(Biomes.DESERT, vanilla.getOrThrow(Biomes.DESERT).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		lake = new int[] { fixture.originX() + (int) WaterFixtureOverlay.LAKE_X, fixture.originZ() + (int) WaterFixtureOverlay.LAKE_Z };
		GeneratorContext context = context(fixture);
		Cell cell = new Cell();
		context.lookup.applyCell(cell.reset(), lake[0], lake[1], false, false);
		assertEquals(FluvialLandform.LAKE, cell.fluvialLandform, "the fixture's lake column");
		assertTrue(WaterSurfaceResolver.surfaceY(cell, levels) != WaterSurfaceResolver.NO_WATER, "the lake column is wetted");
		for (int d = 1; d < 200 && dry == null; d++) {
			int x = lake[0], z = lake[1] + d;
			context.lookup.applyCell(cell.reset(), x, z, false, false);
			if (fixture.owns(x, z) && WaterSurfaceResolver.surfaceY(cell, levels) == WaterSurfaceResolver.NO_WATER && cell.fluvialLandform != FluvialLandform.BANK) {
				dry = new int[] { x, z };
			}
		}
		assertNotNull(dry, "a dry owned column south of the lake");
		CONTEXTS.forEach(GeneratorContext::close);
		CONTEXTS.clear();
	}

	@AfterEach
	void closeContexts() {
		CONTEXTS.forEach(GeneratorContext::close);
		CONTEXTS.clear();
	}

	static GeneratorContext context(FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		CONTEXTS.add(context);
		return context;
	}

	static final class CountingLookup extends WorldLookup {
		long calls;

		CountingLookup(GeneratorContext context) {
			super(context);
		}

		@Override
		public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
			this.calls++;
			return super.applyCell(cell, x, z, load, applyClimate);
		}
	}

	static BlockState[] erode(GeneratorContext context, int[] column) {
		Cell cell = new Cell();
		context.lookup.applyCell(cell, column[0], column[1], false, false);
		cell.gradient = 0.35F;
		cell.height = levels.scale(BED);
		if (cell.fluvialLandform == FluvialLandform.LAKE) cell.fluvialWaterLevel = levels.scale(TOP);
		return erode(context, column, cell);
	}

	/** Runs the desert crust on a column of sand at BED under water BED+1..TOP and returns the column from BED to TOP. */
	static BlockState[] erode(GeneratorContext context, int[] column, Cell cell) {
		ChunkPos chunkPos = new ChunkPos(column[0] >> 4, column[1] >> 4);
		ProtoChunk chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, LevelHeightAccessor.create(MIN_Y, HEIGHT), biomes, null);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		chunk.setBlockState(pos.set(column[0], BED, column[1]), Blocks.SAND.defaultBlockState(), false);
		for (int y = BED + 1; y <= TOP; y++) {
			chunk.setBlockState(pos.set(column[0], y, column[1]), Blocks.WATER.defaultBlockState(), false);
		}
		ErodeFeature.erodeDesert(ErodeFeature.fluvialContext(context, chunkPos), Noises.zero(), levels, chunk, cell, pos.set(column[0], TOP, column[1]), TOP);
		BlockState[] states = new BlockState[TOP - BED + 1];
		for (int y = BED; y <= TOP; y++) {
			states[y - BED] = chunk.getBlockState(pos.set(column[0], y, column[1]));
		}
		return states;
	}

	@Test
	void desertCrustUsesTheHeldFloorAfterTileEviction() {
		GeneratorContext context = context(fixture);
		int x = lake[0], z = lake[1];
		var tile = context.cache.provideAtChunk(x >> 4, z >> 4);
		Cell held = tile.getChunkReader(x >> 4, z >> 4).getCell(x & 15, z & 15);
		assertEquals(FluvialLandform.LAKE, held.fluvialLandform);
		// Model a filtered floor above the water. The raw sample at these coordinates remains wet.
		held.gradient = 0.35F;
		float floor = Math.max(levels.ground(20), held.fluvialWaterLevel + levels.unit);
		held.height = floor;
		assertFalse(desertWetted(context, held));
		CountingLookup lookups = new CountingLookup(context);
		context.lookup = lookups;
		BlockState[] hot = erode(context, lake, held);
		assertSame(Blocks.SMOOTH_SANDSTONE, hot[TOP - BED].getBlock());

		context.cache.drop(tile.getX(), tile.getZ());
		assertNull(context.cache.provideIfPresent(tile.getX(), tile.getZ()));
		assertArrayEquals(hot, erode(context, lake, held));
		assertEquals(0, lookups.calls, "neither crust pass should sample the column again");
		assertEquals(floor, held.height);
		assertEquals(FluvialLandform.LAKE, held.fluvialLandform);

		Cell raw = new Cell();
		assertFalse(context.lookup.applyCell(raw, x, z, false, false));
		assertTrue(desertWetted(context, raw), "a cache miss would have suppressed the crust");
	}

	@Test
	void mismatchedDryMaterialKeepsTheNativeDesertSurfaceAndCrust() {
		assertDryDesertMaterial(BED, 2, false);
	}

	@Test
	void dryMaterialMustFitDownToTheInclusiveDimensionFloor() {
		assertDryDesertMaterial(108, 110, false);
		assertDryDesertMaterial(108, 109, true);
	}

	private static void assertDryDesertMaterial(int recorded, int depth, boolean dressed) {
		int x = dry[0], z = dry[1], actual = 108;
		var exact = new BlockFacts.Column(x, z, recorded, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
			Round6Contracts.Material.TALUS, depth, 1, false, Round6Contracts.NO_KEY, null, List.of(), List.of(), false, true);
		// The surface rule and erosion both read the finished tile, so supply the column before it is packed.
		var context = context(new FluvialOverlay() {
			@Override public boolean owns(float bx, float bz) { return bx == x && bz == z; }
			@Override public void mark(Cell cell, float bx, float bz) { cell.erosionMask = true; }
			@Override public boolean compose(Cell cell, float bx, float bz) {
				cell.height = levels.scale(actual);
				cell.fluvialBlock = exact;
				return true;
			}
		});
		var cell = new Cell();
		context.lookup.applyCell(cell, x, z, true, false);
		assertSame(exact, cell.fluvialBlock);
		assertEquals(actual, levels.scale(cell.height));
		cell.gradient = 0.35F;
		var chunk = new ProtoChunk(new ChunkPos(x >> 4, z >> 4), UpgradeData.EMPTY,
			LevelHeightAccessor.create(MIN_Y, HEIGHT), biomes, null);
		var sand = Blocks.SAND.defaultBlockState();
		var rule = FluvialSurfaceRule.wrap((bx, y, bz) -> sand, context, chunk, Blocks.STONE.defaultBlockState(),
			pos -> biomes.getHolderOrThrow(Biomes.DESERT));
		var projected = rule.tryApply(x, actual, z);
		assertSame(dressed ? Blocks.SANDSTONE.defaultBlockState() : sand, projected);
		if (recorded != actual) {
			assertSame(sand, rule.tryApply(x, recorded, z), "the stale span must not replace native sand");
			assertTrue(ErodeFeature.hasDressedSurface(cell, recorded, chunk));
		} else {
			assertSame(projected, rule.tryApply(x, MIN_Y, z), "projection at the dimension floor");
		}
		boolean skip = ErodeFeature.hasDressedSurface(cell, levels.scale(cell.height), chunk);
		assertEquals(dressed, skip, "erosion must agree with projection at depth " + depth);
		var pos = new BlockPos.MutableBlockPos(x, actual, z);
		chunk.setBlockState(pos, projected, false);
		if (!skip) ErodeFeature.erodeDesert(context, Noises.zero(), levels, chunk, cell, pos, actual);
		assertTrue(chunk.getBlockState(pos.setY(actual)).is(dressed ? Blocks.SANDSTONE : Blocks.SMOOTH_SANDSTONE));
	}

	@Test
	void theCrustLeavesTheWaterOfAWettedColumnAlone() {
		BlockState[] column = erode(context(fixture), lake);
		assertSame(Blocks.SAND, column[0].getBlock(), "the bed");
		for (int y = BED + 1; y <= TOP; y++) {
			assertSame(Blocks.WATER, column[y - BED].getBlock(), "y " + y);
		}
	}

	@Test
	void aDryColumnAndAWorldWithoutAnOverlayStillGetTheCrust() {
		BlockState[] owned = erode(context(fixture), dry);
		GeneratorContext off = context(null);
		CountingLookup lookups = new CountingLookup(off);
		off.lookup = lookups;
		assertNull(ErodeFeature.fluvialContext(off, new ChunkPos(lake[0] >> 4, lake[1] >> 4)), "no overlay");
		long before = lookups.calls;
		BlockState[] without = erode(off, lake);
		assertEquals(before + 1, lookups.calls, "only the test's own cell lookup without an overlay");
		for (BlockState[] column : List.of(owned, without)) {
			for (int y = TOP - 3; y <= TOP; y++) {
				assertSame(Blocks.SMOOTH_SANDSTONE, column[y - BED].getBlock(), "crust at y " + y);
			}
			assertSame(Blocks.WATER, column[TOP - 4 - BED].getBlock(), "water under the crust");
		}
	}
}
