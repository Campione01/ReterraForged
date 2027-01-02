package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.feature.configurations.BlockStateConfiguration;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SpringConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.UnderwaterMagmaConfiguration;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.CountingOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.feature.template.TemplateFeature;
import raccoonman.reterraforged.world.worldgen.feature.template.template.BlockInfo;
import raccoonman.reterraforged.world.worldgen.feature.template.template.FeatureTemplate;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;

/**
 * Trunks and boulders kept out of REALISTIC water on the water fixture: a trunk in a wetted column is refused, a canopy over water
 * is not; a boulder in or within two blocks of a wetted column is refused, at three it is not; disks and seagrass in the water and
 * every feature outside the overlay's land are left alone; water plants keep a block from flowing or falling water; an iceberg keeps
 * its reach from wetted columns; without an overlay nothing is asked.
 */
class FluvialFeatureGuardTest {
	static int[] wet, one, dry, two, three, unowned, eleven, twelve;

	@BeforeAll
	static void setUp() {
		FluvialWaterPlacementTest.setUp();
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		int ox = FluvialWaterPlacementTest.fixture.originX(), oz = FluvialWaterPlacementTest.fixture.originZ();
		Cell cell = new Cell();
		int size = 241;
		boolean[] water = new boolean[size * size];
		boolean[] owned = new boolean[size * size];
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				context.lookup.applyCell(cell.reset(), ox - 120 + x, oz - 120 + z, true, false);
				water[x + z * size] = WaterSurfaceResolver.surfaceY(cell, context.levels) != WaterSurfaceResolver.NO_WATER;
				owned[x + z * size] = FluvialWaterPlacementTest.fixture.owns(ox - 120 + x, oz - 120 + z);
			}
		}
		for (int z = 4; z < size - 4; z++) {
			for (int x = 4; x < size - 4; x++) {
				int distance = Integer.MAX_VALUE;
				for (int dz = -4; dz <= 4; dz++) {
					for (int dx = -4; dx <= 4; dx++) {
						if (water[(x + dx) + (z + dz) * size]) {
							distance = Math.min(distance, Math.max(Math.abs(dx), Math.abs(dz)));
						}
					}
				}
				int[] at = { ox - 120 + x, oz - 120 + z };
				boolean own = owned[x + z * size];
				if (distance == 0 && wet == null) {
					wet = at;
				} else if (distance == 1 && own && one == null) {
					one = at;
				} else if (distance == 2 && own && two == null) {
					two = at;
				} else if (distance == 3 && own && three == null) {
					three = at;
				} else if (distance == Integer.MAX_VALUE && own && dry == null) {
					dry = at;
				} else if (distance == Integer.MAX_VALUE && !own && unowned == null) {
					unowned = at;
				}
			}
		}
		// Owned columns whose nearest wetted column is 11 and 12 blocks away (Chebyshev), for the iceberg's reach.
		for (int z = 12; z < size - 12 && (eleven == null || twelve == null); z++) {
			for (int x = 12; x < size - 12 && (eleven == null || twelve == null); x++) {
				if (!owned[x + z * size]) {
					continue;
				}
				int distance = Integer.MAX_VALUE;
				for (int dz = -12; dz <= 12; dz++) {
					for (int dx = -12; dx <= 12; dx++) {
						if (water[(x + dx) + (z + dz) * size]) {
							distance = Math.min(distance, Math.max(Math.abs(dx), Math.abs(dz)));
						}
					}
				}
				if (distance == 11 && eleven == null) {
					eleven = new int[] { ox - 120 + x, oz - 120 + z };
				} else if (distance == 12 && twelve == null) {
					twelve = new int[] { ox - 120 + x, oz - 120 + z };
				}
			}
		}
		FluvialWaterPlacementTest.CONTEXTS.forEach(GeneratorContext::close);
		FluvialWaterPlacementTest.CONTEXTS.clear();
		assertNotNull(eleven, "no owned column 11 blocks from the water");
		assertNotNull(twelve, "no owned column 12 blocks from the water");
		assertNotNull(wet);
		assertNotNull(one);
		assertNotNull(two);
		assertNotNull(three);
		assertNotNull(dry);
		assertNotNull(unowned, "no column outside the overlay's land in the scanned square");
	}

	@AfterEach
	void closeContexts() {
		FluvialWaterPlacementTest.CONTEXTS.forEach(GeneratorContext::close);
		FluvialWaterPlacementTest.CONTEXTS.clear();
	}

	static final long[] TRUNK = { ChunkPos.asLong(0, 0) };

	static BlockPos at(int[] column) {
		return new BlockPos(column[0], 100, column[1]);
	}

	@Test
	void trunksStayOutOfTheWaterAndCanopiesMayReachOverIt() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		assertTrue(TemplateFeature.standsInRiver(context, at(wet), TRUNK), "an RTF tree whose trunk stands in a wetted column");
		assertFalse(TemplateFeature.standsInRiver(context, at(dry), TRUNK), "an RTF tree on dry land");
		// A template tree on dry land two blocks from the water whose crown reaches over it: only its trunk base counts.
		FeatureTemplate tree = new FeatureTemplate(List.of(new BlockInfo(BlockPos.ZERO, Blocks.SPRUCE_LOG.defaultBlockState()),
			new BlockInfo(new BlockPos(0, 1, 0), Blocks.SPRUCE_LOG.defaultBlockState()),
			new BlockInfo(new BlockPos(2, 3, 0), Blocks.SPRUCE_LEAVES.defaultBlockState()),
			new BlockInfo(new BlockPos(-2, 3, 1), Blocks.SPRUCE_LEAVES.defaultBlockState())));
		long[] base = tree.baseColumns(Mirror.NONE, Rotation.NONE);
		assertArrayEquals(TRUNK, base, "the canopy is not part of the trunk base");
		int[] beside = { two[0], two[1] };
		assertFalse(TemplateFeature.standsInRiver(context, at(beside), base), "a canopy may reach over the water");
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.TREE, null, at(wet)), "the game's tree in a wetted column");
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.HUGE_RED_MUSHROOM, null, at(wet)), "a huge mushroom in a wetted column");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.TREE, null, at(dry)));
	}

	@Test
	void aLagoonKeepsTrunksAndIceOutEvenWithNoRiverWaterToPlace() {
		var levels = FluvialWaterPlacementTest.levels;
		var context = FluvialWaterPlacementTest.context(new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return z == 15 && x >= -16 && x <= 0; }

			@Override
			public void mark(Cell cell, float x, float z) {
				FluvialMarks.dry(cell, FluvialLandform.SEA);
				cell.fluvialFlags = x != -2 ? Cell.RIVER_SURFACE : 0;
				if (x >= -1) cell.fluvialFlags |= Cell.MOUTH_WATER;
				if (cell.fluvialMouthWater()) FluvialMarks.mouthWater(cell);
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				cell.height = levels.scale(levels.waterY - 2);
				return true;
			}
		});
		BlockPos lagoon = new BlockPos(-1, levels.waterY, 15);
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.TREE, null, lagoon));
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.TREE, null, lagoon.west()), "old sea");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.TREE, null, lagoon.west(2)), "ordinary new sea");
		assertTrue(TemplateFeature.standsInRiver(context, lagoon.west(), new long[] { TRUNK[0], ChunkPos.asLong(1, 0) }));
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.ICEBERG, null, lagoon.west(11)));
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.ICEBERG, null, lagoon.west(12)));
		assertFalse(FluvialFeatureGuard.refusesRock(context, lagoon.getX(), lagoon.getZ()), "rock clearance is unchanged");
		assertTrue(FluvialFeatureGuard.keepsPillarOut(context, -1, 15));
		assertFalse(FluvialFeatureGuard.keepsPillarOut(context, -2, 15));
		var chunk = new FreezeTestChunk(new ChunkPos(-1, 0), FluvialWaterPlacementTest.plains.getBiome(lagoon));
		for (BlockPos pos : List.of(lagoon, lagoon.below(), lagoon.west(), lagoon.west(2), lagoon.west(15))) {
			chunk.setBlockState(pos, Blocks.WATER.defaultBlockState(), false);
		}
		assertFalse(FluvialWaterPlacement.place(chunk, FluvialWaterPlacementTest.snowy, context, FluvialWaterPlacementTest.STONE));
		var reader = chunk.reader();
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(reader, lagoon));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(reader, lagoon.below()));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(reader, lagoon.west()));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(reader, lagoon.west(2)));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(reader, lagoon.west(15)), "the halo at x = 0 cannot mark x = -16");
	}

	@Test
	void iceSpikesSkipOnlyOriginsInWideMouthsAndLagoons() {
		var levels = FluvialWaterPlacementTest.levels;
		var context = FluvialWaterPlacementTest.context(new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return z == 8 && x >= 6 && x <= 9; }

			@Override
			public void mark(Cell cell, float x, float z) {
				if (x < 8) FluvialMarks.dry(cell, FluvialLandform.SEA);
				else FluvialMarks.channel(cell, 24);
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				if (x == 7 || x == 8) cell.fluvialFlags |= Cell.MOUTH_WATER;
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				cell.height = levels.scale(levels.waterY - 2);
				if (x >= 8) cell.fluvialWaterLevel = levels.water;
				return true;
			}
		});
		BlockPos lagoon = new BlockPos(7, levels.waterY, 8);
		BlockPos mouth = lagoon.east();
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.ICE_SPIKE, NoneFeatureConfiguration.INSTANCE, lagoon));
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.ICE_SPIKE, NoneFeatureConfiguration.INSTANCE, mouth));
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.ICE_SPIKE, NoneFeatureConfiguration.INSTANCE, lagoon.west()), "open sea");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.ICE_SPIKE, NoneFeatureConfiguration.INSTANCE, mouth.east()), "ordinary channel");
		assertFalse(FluvialFeatureGuard.refuses(FluvialWaterPlacementTest.context(null), Feature.ICE_SPIKE, NoneFeatureConfiguration.INSTANCE, mouth));
	}

	/** One column of ice from Y 101 to 119 on rock. The game's pool takes 16 x 16 from its origin on, from four blocks below it to three above. */
	@Test
	void lavaStaysOutOfTheIceAndMayLieBelowIt() {
		int iceX = -3, iceZ = 21, rock = 100, roof = 119;
		var asked = new AtomicInteger();
		var overlay = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) {}
			@Override public boolean compose(Cell cell, float x, float z) { return false; }

			@Override
			public long glacier(int x, int z) {
				asked.incrementAndGet();
				return x == iceX && z == iceZ ? rock | rock + 1L << 16 | (long) roof << 32 | (long) GlacierIce.SNOW << 48 : 0;
			}
		};
		var ice = glaciers(true, overlay);
		var lava = spring(Fluids.LAVA);
		for (int[] corner : new int[][] { { 0, 0 }, { 15, 0 }, { 0, 15 }, { 15, 15 } }) {
			int x = iceX - corner[0], z = iceZ - corner[1];
			assertTrue(FluvialFeatureGuard.refuses(ice, Feature.LAKE, null, new BlockPos(x, roof + 1, z)), "on the ice");
			assertTrue(FluvialFeatureGuard.refuses(ice, Feature.LAKE, null, new BlockPos(x, roof + 4, z)), "its lowest layer in the ice");
			assertFalse(FluvialFeatureGuard.refuses(ice, Feature.LAKE, null, new BlockPos(x, roof + 5, z)), "above the ice");
			assertTrue(FluvialFeatureGuard.refuses(ice, Feature.LAKE, null, new BlockPos(x, rock - 2, z)), "its uppermost layer in the ice");
			assertFalse(FluvialFeatureGuard.refuses(ice, Feature.LAKE, null, new BlockPos(x, rock - 3, z)), "in the rock below");
		}
		for (int[] beside : new int[][] { { 1, 0 }, { -16, 0 }, { 0, 1 }, { 0, -16 } }) {
			assertFalse(FluvialFeatureGuard.refuses(ice, Feature.LAKE, null, new BlockPos(iceX + beside[0], roof + 1, iceZ + beside[1])), "beside the ice");
		}
		assertTrue(FluvialFeatureGuard.refuses(ice, Feature.SPRING, lava, new BlockPos(iceX, roof, iceZ)));
		assertTrue(FluvialFeatureGuard.refuses(ice, Feature.SPRING, lava, new BlockPos(iceX, rock + 1, iceZ)));
		assertFalse(FluvialFeatureGuard.refuses(ice, Feature.SPRING, lava, new BlockPos(iceX, rock, iceZ)), "in the rock below");
		assertFalse(FluvialFeatureGuard.refuses(ice, Feature.SPRING, lava, new BlockPos(iceX + 1, roof, iceZ)), "beside the ice");
		assertFalse(FluvialFeatureGuard.refuses(ice, Feature.SPRING, spring(Fluids.WATER), new BlockPos(iceX, roof, iceZ)), "water is left alone");

		asked.set(0);
		var without = glaciers(false, overlay);
		assertFalse(FluvialFeatureGuard.refuses(without, Feature.LAKE, null, new BlockPos(iceX, roof + 1, iceZ)));
		assertFalse(FluvialFeatureGuard.refuses(without, Feature.SPRING, lava, new BlockPos(iceX, roof, iceZ)));
		assertEquals(0, asked.get(), "a world without glaciers asks for none");
	}

	private static GeneratorContext glaciers(boolean enabled, FluvialOverlay overlay) {
		var preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.glaciers().enabled = enabled;
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 1, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		FluvialWaterPlacementTest.CONTEXTS.add(context);
		return context;
	}

	private static SpringConfiguration spring(FlowingFluid fluid) {
		return new SpringConfiguration(fluid.defaultFluidState(), true, 4, 1, HolderSet.direct(Blocks.PACKED_ICE.builtInRegistryHolder()));
	}

	@Test
	void aWideMouthStaysOpenBesideASnowyRiver() {
		var levels = FluvialWaterPlacementTest.levels;
		Cell cell = new Cell();
		var snowy = FluvialWaterPlacementTest.snowy;
		WaterPlan plan = FluvialWaterPlanner.plan(levels, (x, z) -> {
			// Both test columns face dry land. Only the non-mouth rim may keep its ice.
			if (z < 8) {
				cell.reset();
				cell.height = levels.scale(levels.waterY + 1);
				return cell;
			}
			FluvialMarks.channel(cell.reset(), 24);
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			if (x < 8) cell.fluvialFlags |= Cell.MOUTH_WATER;
			cell.height = levels.scale(levels.waterY - 2);
			cell.fluvialWaterLevel = levels.water;
			return cell;
		}, 0, 0, FluvialWaterPlacement.freezer(snowy));
		BlockPos mouth = new BlockPos(7, levels.waterY, 8);
		var chunk = new FreezeTestChunk(new ChunkPos(0, 0), FluvialWaterPlacementTest.plains.getBiome(mouth));
		FluvialWaterPlacement.apply(chunk, snowy, plan, FluvialWaterPlacementTest.STONE);
		assertSame(Blocks.WATER, chunk.getBlockState(mouth).getBlock());
		assertSame(Blocks.ICE, chunk.getBlockState(mouth.east()).getBlock());
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(chunk.reader(), mouth));
		assertEquals(plan.bed(WaterPlan.column(8, 8)), plan.bed(WaterPlan.column(7, 8)));
		assertEquals(plan.waterTop(WaterPlan.column(8, 8)), plan.waterTop(WaterPlan.column(7, 8)));
	}

	@Test
	void bouldersKeepTwoBlocksFromTheWater() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.FOREST_ROCK, null, at(wet)), "a boulder in the water");
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.FOREST_ROCK, null, at(two)), "a boulder two blocks from the water");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.FOREST_ROCK, null, at(three)), "a boulder three blocks from the water");
	}

	// Tsuki's hot spring takes a round piece of the 16 x 16 from its origin on: one wetted column in it and it is refused, however dry its origin is.
	@Test
	void aHotSpringNeedsDryGroundUnderAllOfIt() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		int size = 241, ox = FluvialWaterPlacementTest.fixture.originX() - 120, oz = FluvialWaterPlacementTest.fixture.originZ() - 120;
		boolean[] water = new boolean[size * size];
		Cell cell = new Cell();
		for (int i = 0; i < water.length; i++) water[i] = FluvialFeatureGuard.wetted(context, cell, ox + i % size, oz + i / size) || cell.fluvialMouthWater();
		int inTheLake = 0, onTheBank = 0, onABar = 0;
		for (int z = 0; z + 16 <= size; z++) {
			for (int x = 0; x + 16 <= size; x++) {
				int taken = 0, wet = 0, corners = 0;
				for (int dz = 0; dz < 16; dz++) {
					for (int dx = 0; dx < 16; dx++) {
						boolean takes = Math.hypot(dx - 7.5, dz - 7.5) <= 8.5, water1 = water[x + dx + (z + dz) * size];
						if (takes) taken++;
						if (takes && water1) wet++;
						if (!takes && water1) corners++;
					}
				}
				boolean refused = FluvialFeatureGuard.refusesHotSpring(context, ox + x, oz + z);
				assertEquals(wet > 0, refused, "origin " + (ox + x) + " " + (oz + z));
				assertEquals(216, taken);
				if (wet == taken) inTheLake++;
				if (wet == 0 && corners > 0) onTheBank++;
				if (wet > 0 && !water[x + z * size]) onABar++;
			}
		}
		assertTrue(inTheLake > 0 && onTheBank > 0 && onABar > 0, inTheLake + " in the water, " + onTheBank + " beside it, " + onABar + " with a dry origin");
		assertFalse(FluvialFeatureGuard.refusesHotSpring(context, unowned[0] - 1000, unowned[1] - 1000), "off the overlay's land");
	}

	@Test
	void whatBelongsInTheWaterAndEverythingOffTheOverlaysLandIsLeftAlone() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		for (Feature<?> feature : List.<Feature<?>>of(Feature.DISK, Feature.SEAGRASS, Feature.ORE, Feature.RANDOM_PATCH, Feature.KELP)) {
			assertFalse(FluvialFeatureGuard.refuses(context, feature, NoneFeatureConfiguration.INSTANCE, at(wet)), feature + " in the water");
		}
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.TREE, null, at(unowned)), "a tree off the overlay's land");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.FOREST_ROCK, null, at(unowned)), "a boulder off the overlay's land");
	}

	// The game's underwater magma: placed around its origin within its placement radius (1), so it is refused when the origin or a
	// neighbour is wetted; two blocks away and off the overlay's land it stays.
	@Test
	void underwaterMagmaKeepsOutOfWettedColumns() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		UnderwaterMagmaConfiguration magma = new UnderwaterMagmaConfiguration(5, 1, 0.5F);
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.UNDERWATER_MAGMA, magma, at(wet)), "magma under a wetted column");
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.UNDERWATER_MAGMA, magma, at(one)), "magma one block from a wetted column");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.UNDERWATER_MAGMA, magma, at(two)), "magma two blocks from a wetted column");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.UNDERWATER_MAGMA, magma, at(unowned)), "magma off the overlay's land");
	}

	/** Blocks for the water plants' reads: source water everywhere but the given positions. */
	static BlockGetter water(Map<BlockPos, BlockState> blocks) {
		return new BlockGetter() {
			@Override
			public BlockEntity getBlockEntity(BlockPos pos) {
				return null;
			}

			@Override
			public BlockState getBlockState(BlockPos pos) {
				return blocks.getOrDefault(pos, Blocks.WATER.defaultBlockState());
			}

			@Override
			public FluidState getFluidState(BlockPos pos) {
				return this.getBlockState(pos).getFluidState();
			}

			@Override
			public int getHeight() {
				return 384;
			}

			@Override
			public int getMinBuildHeight() {
				return -64;
			}
		};
	}

	// The game's seagrass, tall seagrass and kelp see flowing water in a wetted column as air, so they grow in still water only; source
	// water anywhere, and flowing water outside wetted columns, they see as it is, the source without any lookup.
	@Test
	void waterPlantsSeeOnlyStillRiverWater() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		FluvialWaterPlacementTest.CountingLookup lookups = new FluvialWaterPlacementTest.CountingLookup(context);
		context.lookup = lookups;
		BlockGetter still = water(Map.of());
		BlockState source = Blocks.WATER.defaultBlockState();
		BlockState flowing = source.setValue(LiquidBlock.LEVEL, 3);
		BlockState falling = source.setValue(LiquidBlock.LEVEL, 8);
		assertSame(source, FluvialFeatureGuard.hidesFlowingWater(context, still, at(wet), source), "still water in a wetted column");
		assertEquals(0, lookups.calls, "a source with still water around is passed without a lookup");
		assertTrue(FluvialFeatureGuard.hidesFlowingWater(context, still, at(wet), flowing).isAir(), "flowing water in a wetted column");
		assertTrue(FluvialFeatureGuard.hidesFlowingWater(context, still, at(wet), falling).isAir(), "falling water in a wetted column");
		assertSame(flowing, FluvialFeatureGuard.hidesFlowingWater(context, still, at(dry), flowing), "flowing water in a dry column");
		assertSame(flowing, FluvialFeatureGuard.hidesFlowingWater(context, still, at(unowned), flowing), "flowing water off the overlay's land");
		BlockState sand = Blocks.SAND.defaultBlockState();
		assertSame(sand, FluvialFeatureGuard.hidesFlowingWater(context, still, at(wet), sand), "a block that is not water");
	}

	@Test
	void seagrassCannotRootInStillIceLakeWater() {
		BlockPos lake = new BlockPos(-1, 327, 15);
		BlockGetter still = water(Map.of());
		BlockState source = Blocks.WATER.defaultBlockState();
		var asked = new AtomicInteger();
		FluvialOverlay overlay = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) { FluvialMarks.lake(cell); }
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
			@Override public boolean iceLake(int x, int z, Heightmap map) {
				assertNotNull(map);
				asked.incrementAndGet();
				return x == lake.getX() && z == lake.getZ();
			}
		};
		var ice = glaciers(true, overlay);
		assertTrue(FluvialFeatureGuard.hidesFlowingWater(ice, still, lake, source).isAir(), "seagrass at a glacier lake");
		assertSame(source, FluvialFeatureGuard.hidesFlowingWater(ice, still, lake.east(), source), "another lake");
		assertSame(source, FluvialFeatureGuard.hidesFlowingWater(glaciers(false, overlay), still, lake, source), "glaciers off");
		assertSame(Blocks.SAND.defaultBlockState(), FluvialFeatureGuard.hidesFlowingWater(ice, still, lake, Blocks.SAND.defaultBlockState()));
		assertEquals(2, asked.get(), "only water in a world with glaciers needs a lake check");
	}

	@Test
	void simpleBlockGuardRecognisesAquaticPlantsOnly() {
		for (var plant : List.of(Blocks.LILY_PAD, Blocks.SEAGRASS, Blocks.TALL_SEAGRASS, Blocks.KELP, Blocks.KELP_PLANT, Blocks.SEA_PICKLE)) {
			assertTrue(FluvialFeatureGuard.aquaticPlant(plant.defaultBlockState()), plant.toString());
		}
		for (var other : List.of(Blocks.SHORT_GRASS, Blocks.TALL_GRASS, Blocks.SUGAR_CANE, Blocks.FERN, Blocks.WATER)) {
			assertFalse(FluvialFeatureGuard.aquaticPlant(other.defaultBlockState()), other.toString());
		}
		var waterlogged = BlockStateProperties.WATERLOGGED;
		for (var plant : List.of(Blocks.SMALL_DRIPLEAF, Blocks.BIG_DRIPLEAF, Blocks.BIG_DRIPLEAF_STEM, Blocks.MANGROVE_ROOTS)) {
			assertTrue(FluvialFeatureGuard.aquaticPlant(plant.defaultBlockState().setValue(waterlogged, true)));
			assertFalse(FluvialFeatureGuard.aquaticPlant(plant.defaultBlockState().setValue(waterlogged, false)));
		}
		assertFalse(FluvialFeatureGuard.aquaticPlant(Blocks.OAK_SLAB.defaultBlockState().setValue(waterlogged, true)));
	}

	@Test
	void waterPlantsCannotRootInAStillRillSource() {
		BlockPos pos = new BlockPos(-1, 97, -17);
		var column = new RillPlan.Column(pos.getX(), pos.getZ(), 96, 97);
		GeneratorContext context = FluvialWaterPlacementTest.context(new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return x == column.x() && z == column.z(); }
			@Override public void mark(Cell cell, float x, float z) { FluvialMarks.rill(cell, column, 97.0F / 256); }
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
		});
		try {
			BlockState source = Blocks.WATER.defaultBlockState();
			BlockGetter still = water(Map.of());
			assertTrue(FluvialFeatureGuard.hidesFlowingWater(context, still, pos, source).isAir(), "a rill's still source must stay clear");
			assertSame(source, FluvialFeatureGuard.hidesFlowingWater(context, still, pos.east(), source));
		} finally {
			context.close();
		}
	}

	// U3: seagrass stood in a still pocket on a cascade step, beside falling water. Still water in a wetted column with flowing or
	// falling water in one of the 26 blocks around it is air to the plants; two blocks away, or outside the overlay's water, it is not.
	@Test
	void waterPlantsKeepOneBlockFromFlowingOrFallingWater() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		BlockState source = Blocks.WATER.defaultBlockState();
		BlockState flowing = source.setValue(LiquidBlock.LEVEL, 3);
		BlockState falling = source.setValue(LiquidBlock.LEVEL, 8);
		BlockPos pos = at(wet);
		assertTrue(FluvialFeatureGuard.hidesFlowingWater(context, water(Map.of(pos.east(), falling)), pos, source).isAir(), "falling water beside");
		assertTrue(FluvialFeatureGuard.hidesFlowingWater(context, water(Map.of(pos.above(), flowing)), pos, source).isAir(), "flowing water above");
		assertTrue(FluvialFeatureGuard.hidesFlowingWater(context, water(Map.of(pos.offset(1, -1, -1), flowing)), pos, source).isAir(), "flowing water at a corner");
		FluvialWaterPlacementTest.CountingLookup lookups = new FluvialWaterPlacementTest.CountingLookup(context);
		context.lookup = lookups;
		assertSame(source, FluvialFeatureGuard.hidesFlowingWater(context, water(Map.of(pos.east(2), falling)), pos, source), "falling water two blocks away");
		assertEquals(0, lookups.calls, "no lookup without flowing water around");
		BlockPos dryPos = at(dry);
		assertSame(source, FluvialFeatureGuard.hidesFlowingWater(context, water(Map.of(dryPos.east(), falling)), dryPos, source), "a pond outside the overlay's water");
	}

	// The surface stage's frozen-ocean pillar turns water below the sea's level into packed ice after the water is placed: it skips
	// the overlay's channel and lake columns (a mouth's band included) and nothing else; without an overlay nothing is asked.
	@Test
	void theFrozenOceanPillarSkipsRiverAndLakeColumnsOnly() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		assertTrue(FluvialFeatureGuard.keepsPillarOut(context, wet[0], wet[1]), "a wetted column");
		assertFalse(FluvialFeatureGuard.keepsPillarOut(context, one[0], one[1]), "a dry column beside the water");
		assertFalse(FluvialFeatureGuard.keepsPillarOut(context, dry[0], dry[1]), "dry land");
		assertFalse(FluvialFeatureGuard.keepsPillarOut(context, unowned[0], unowned[1]), "off the overlay's land");
		GeneratorContext off = FluvialWaterPlacementTest.context(null);
		FluvialWaterPlacementTest.CountingLookup lookups = new FluvialWaterPlacementTest.CountingLookup(off);
		off.lookup = lookups;
		assertFalse(FluvialFeatureGuard.keepsPillarOut(off, wet[0], wet[1]));
		assertEquals(0, lookups.calls, "no lookup without an overlay");
	}

	// The game's iceberg builds ice from the sea's level down within 11 blocks of its origin along x and z: it is refused where a wetted
	// column lies that close, and left alone 12 blocks away and off the overlay's land.
	@Test
	void icebergsKeepOutOfReachOfWettedColumns() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		BlockStateConfiguration ice = new BlockStateConfiguration(Blocks.PACKED_ICE.defaultBlockState());
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.ICEBERG, ice, at(wet)), "an iceberg on a wetted column");
		assertTrue(FluvialFeatureGuard.refuses(context, Feature.ICEBERG, ice, at(eleven)), "an iceberg 11 blocks from a wetted column");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.ICEBERG, ice, at(twelve)), "an iceberg 12 blocks from a wetted column");
		assertFalse(FluvialFeatureGuard.refuses(context, Feature.ICEBERG, ice, at(unowned)), "an iceberg off the overlay's land");
	}

	// Gate G3(2) for the feature guard: without an overlay nothing is asked; with an overlay out of reach one question and no lookup.
	@Test
	void withoutAnOverlayNothingIsAsked() {
		GeneratorContext off = FluvialWaterPlacementTest.context(null);
		FluvialWaterPlacementTest.CountingLookup offLookups = new FluvialWaterPlacementTest.CountingLookup(off);
		off.lookup = offLookups;
		assertFalse(TemplateFeature.standsInRiver(off, at(wet), TRUNK));
		assertEquals(0, offLookups.calls);
		CountingOverlay far = new CountingOverlay(new SyntheticOverlay(SyntheticOverlay.Mode.FULL, wet[0] + 100_000, wet[1], FluvialWaterPlacementTest.levels));
		GeneratorContext distant = FluvialWaterPlacementTest.context(far);
		FluvialWaterPlacementTest.CountingLookup distantLookups = new FluvialWaterPlacementTest.CountingLookup(distant);
		distant.lookup = distantLookups;
		assertFalse(FluvialFeatureGuard.refuses(distant, Feature.TREE, null, at(wet)));
		assertFalse(FluvialFeatureGuard.refuses(distant, Feature.FOREST_ROCK, null, at(wet)));
		assertEquals(2, far.intersects.get(), "one intersects call per feature");
		assertEquals(0, distantLookups.calls, "cell lookups for a feature the overlay does not reach");
	}
}
