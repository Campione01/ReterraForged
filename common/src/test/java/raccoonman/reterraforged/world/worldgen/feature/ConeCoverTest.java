package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCaldera;

class ConeCoverTest {
	private static final ConeTerrain.Palette VENT = new ConeTerrain.Palette(42, 800);
	private static Holder<Biome> forest, snow;

	@BeforeAll
	static void biomes() {
		TestContexts.bootstrapMinecraft();
		var registry = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		forest = registry.getOrThrow(Biomes.FOREST);
		snow = registry.getOrThrow(Biomes.SNOWY_SLOPES);
	}

	private static BlockState cap(Cell cell, Holder<Biome> biome, int x, int z, Block below) {
		return ConeCover.surface((ConeTerrain) cell.terrain, cell, 256, 773, true, new BlockPos(x, 129, z),
			Blocks.GRASS_BLOCK.defaultBlockState(), biome, Blocks.AIR.defaultBlockState(), depth -> below.defaultBlockState(), null);
	}

	@Test
	void aLiveWallKeepsItsPipeAndUsesTheFlankForGroundAndTrees() throws Exception {
		var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		var region = (WorldGenRegion) ((sun.misc.Unsafe) field.get(null)).allocateInstance(WorldGenRegion.class);
		var warm = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.SAVANNA);
		for (int rules : new int[]{WorldRules.STRATOVOLCANOES, WorldRules.CRATER_FLOOR}) {
			var preset = TestContexts.withRules(TestContexts.preset().forNewWorld(), rules);
			preset.world().properties.worldHeight = 1216;
			var settings = preset.terrain().stratovolcano;
			settings.enabled = true;
			settings.chance = settings.oceanicChance = settings.activeCraterChance = 1;
			var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 3, 2, false, null);
			try {
				context.generator.setExecutor(Runnable::run);
				var surface = SurfaceErosion.of(context);
				var map = context.generator.getHeightmap();
				var vents = map.volcanoes();
				var vent = vents.liveNear(0, 0, 20000);
				int edge = (int) (1.15F * vent.rim());
				var cell = new Cell();
				int walls = 0;
				for (int dx = edge - 4; dx <= edge + 4; dx++) {
					int x = vent.x() + dx, z = vent.z();
					context.lookup.applyCell(cell.reset(), x, z, true, true);
					var flank = vents.wallCover(x, z, cell.height);
					if (dx > edge) {
						assertEquals(cell.terrain, flank);
						continue;
					}
					assertSame(TerrainType.VOLCANO_PIPE, cell.terrain);
					assertTrue(map.liveCrater(cell, x, z));
					var above = new BlockPos(x, context.levels.scale(cell.height) + 1, z);
					if (VolcanoCaldera.bare(context, x, above.getY(), z)) continue;
					var grass = Blocks.GRASS_BLOCK.defaultBlockState();
					var stone = Blocks.STONE.defaultBlockState();
					var actual = surface.surfaceAt(cell, above, grass, warm, Blocks.AIR.defaultBlockState(), stone, depth -> stone);
					boolean current = rules == WorldRules.CRATER_FLOOR;
					cell.terrain = flank;
					assertSame(current ? surface.surfaceAt(cell, above, grass, warm, Blocks.AIR.defaultBlockState(), stone, depth -> stone) : grass, actual);
					assertEquals(current && ConeCover.bare(cell), ConeCover.refusesTree(region, context, above, null));
					if (actual != grass) walls++;
				}
				assertEquals(rules == WorldRules.CRATER_FLOOR, walls > 0);
			} finally {
				context.close();
			}
		}
	}

	@Test
	void theLastGrovesKeepTheSnowAndTheCrownOfTheRib() {
		var cone = new ConeTerrain.Palette(42, 827);
		var cell = new Cell();
		int overlap = 0;
		for (int y = 460; y < 640; y++) {
			float rise = (y - 62) / 827F;
			var rib = cone.at(rise, .53F, 0, ConeTerrain.Surface.ASH);
			cell.terrain = rib;
			if (!SurfaceErosion.snowy(Blocks.GRASS_BLOCK.defaultBlockState(), forest, new BlockPos(0, y + 1, 0))
					|| ConeCover.bare(cell)) continue;
			overlap++;
			if (!rib.aboveTrees(0)) continue;
			assertTrue(rib.excludesTrees(-.3F));
			cell.terrain = cone.at(rise, .53F, -12, ConeTerrain.Surface.ROCK);
			assertTrue(ConeCover.bare(cell));
			cell.terrain = cone.at(rise, .53F, 0, ConeTerrain.Surface.FRESH_FLOW);
			assertTrue(ConeCover.bare(cell));
		}
		assertTrue(overlap >= 20 && overlap <= 40, "snow and roots overlap by " + overlap);
	}

	@Test
	void oldRibsRiseThroughTheSnowWhileAshDescendsBetweenThem() {
		var cone = new ConeTerrain.Palette(42, 1000);
		int old = limit(cone, .60F, 0);
		int young = limit(cone, .05F, 0);
		int gully = limit(cone, .60F, -10);
		assertTrue(old - young >= 40 && old - young <= 80);
		assertTrue(old - gully >= 10 && old - gully <= 30);
		assertTrue(SurfaceErosion.snowy(Blocks.GRASS_BLOCK.defaultBlockState(), forest, new BlockPos(0, old + 62, 0)));
	}

	private static int limit(ConeTerrain.Palette cone, float age, float change) {
		for (int rise = 0; rise <= 1000; rise++) {
			var surface = change < -8 ? ConeTerrain.Surface.ROCK : ConeTerrain.Surface.ASH;
			if (cone.at(rise / 1000F, age, change, surface).aboveTrees(0)) return rise;
		}
		throw new AssertionError("No upper limit");
	}

	@Test
	void theGullyKeepsTreesAboveTheNeighbouringRibUnlessFreshLavaCoversIt() {
		Cell cell = new Cell();
		cell.height = .5F;
		cell.terrain = VENT.cooled(.42F, 1, -30, 3);
		assertFalse(ConeCover.bare(cell));
		assertSame(cell.terrain, VENT.cooled(.41F, 1, -30, 3));
		cell.terrain = VENT.cooled(.42F, 0, 12, 0);
		assertTrue(ConeCover.bare(cell));
		cell.temperature = .4F;
		assertFalse(ConeCover.bare(cell));
		cell.terrain = VENT.at(.2F, 1, -30, ConeTerrain.Surface.FRESH_FLOW);
		assertTrue(ConeCover.bare(cell));
		assertEquals(TerrainType.VOLCANO.getId(), cell.terrain.getId());
		assertTrue(cell.terrain.isVolcano());
		assertSame(Blocks.GRASS_BLOCK, cap(cell, snow, 0, 0, Blocks.DIRT).getBlock());
		var preset = TestContexts.preset();
		var erosion = ErodeFeature.Config.of(preset.surface().active(preset.filters()).erosion());
		cell.gradient = 1;
		assertFalse(SnowErosion.slides(erosion, Noises.constant(0), cell, 0, 0));
		cell.gradient = 0;
		assertTrue(Set.of(Blocks.BASALT, Blocks.SMOOTH_BASALT, Blocks.BLACKSTONE).contains(cap(cell, forest, 0, 0, Blocks.DIRT).getBlock()));
		cell.fluvialLandform = FluvialLandform.SHORE;
		assertFalse(ConeCover.dry(cell));
	}

	@Test
	void aWetFlankKeepsTheVolcanoSlopeForSnow() {
		var config = new ErodeFeature.Config(0, 0, 0, 0, .48F, 1, 1, 0, 0, 0, 0, 0);
		var noise = Noises.constant(0);
		var cell = new Cell();
		cell.gradient = .4F;
		cell.terrain = VENT.at(.2F, .5F, 0, ConeTerrain.Surface.ASH);
		assertFalse(SnowErosion.slides(config, noise, cell, 0, 0));
		cell.fluvialLandform = FluvialLandform.SHORE;
		assertTrue(SnowErosion.slides(config, noise, cell, 0, 0));
		cell.terrain = TerrainType.VOLCANO;
		assertTrue(SnowErosion.slides(config, noise, cell, 0, 0));
		cell.terrain = TerrainType.FLATS;
		assertFalse(SnowErosion.slides(config, noise, cell, 0, 0));
	}

	@Test
	void theSlabsFollowTheTongueAndItsMarginsCarryBrokenGround() {
		var cell = new Cell();
		cell.height = .5F;
		cell.gradient = .4F;
		var margin = new HashSet<Block>();
		var crust = new HashSet<Block>();
		int across = 0, along = 0, inner = 0, lip = 0;
		var east = VENT.tongue(.2F, .5F, 0, 8, 21, 0, 0, 90, 0, 0, 1);
		var levee = VENT.tongue(.2F, .5F, 0, 8, 6, 0, 0, 90, 0, 0, 1);
		for (int x = -64; x < 64; x++) {
			int width = 0;
			for (int z = -64; z < 64; z++) {
				cell.terrain = east;
				BlockState top = cap(cell, forest, x, z, Blocks.STONE);
				crust.add(top.getBlock());
				boolean dark = top.is(Blocks.BLACKSTONE);
				if (dark) {
					inner++;
					// Count uninterrupted runs of the shortest slab length. Ignore isolated chips.
					boolean eastRun = true, southRun = true;
					for (int offset = 1; offset < 5; offset++) {
						eastRun &= cap(cell, forest, x + offset, z, Blocks.STONE).is(Blocks.BLACKSTONE);
						southRun &= cap(cell, forest, x, z + offset, Blocks.STONE).is(Blocks.BLACKSTONE);
					}
					if (eastRun) along++;
					if (southRun) across++;
				}
				cell.terrain = levee;
				if (cap(cell, forest, x, z, Blocks.STONE).is(Blocks.BLACKSTONE)) lip++;
				if (Math.abs(z) > 3) continue;
				var edge = VENT.tongue(.2F, .5F, 0, .55F + .1F * z, z, x, z, 90, 0, 0, 1);
				if (edge.surface() != ConeTerrain.Surface.MARGIN) continue;
				cell.terrain = edge;
				assertTrue(ConeCover.bare(cell));
				margin.add(cap(cell, forest, x, z, Blocks.DIRT).getBlock());
				width++;
			}
			assertTrue(width >= 2 && width <= 4);
		}
		assertTrue(along > 2 * across, "five-block runs with the flow " + along + ", across " + across);
		assertTrue(lip > inner, "levee " + lip + ", core " + inner);
		assertEquals(Set.of(Blocks.BASALT, Blocks.BLACKSTONE, Blocks.SMOOTH_BASALT, Blocks.GRAVEL, Blocks.COBBLED_DEEPSLATE), crust);
		assertEquals(Set.of(Blocks.COARSE_DIRT, Blocks.GRAVEL, Blocks.TUFF), margin);
	}

	@Test
	void ashHasThreeMaterialsAndGravelNeedsSupport() {
		Cell cell = new Cell();
		cell.height = .5F;
		cell.terrain = VENT.cooled(.8F, .5F, 0, 0);
		var materials = new HashSet<Block>();
		for (int x = -32; x < 32; x++) {
			for (int z = -32; z < 32; z++) {
				materials.add(cap(cell, forest, x, z, Blocks.STONE).getBlock());
				assertFalse(cap(cell, forest, x, z, Blocks.AIR).is(Blocks.GRAVEL));
			}
		}
		assertEquals(Set.of(Blocks.TUFF, Blocks.GRAVEL, Blocks.COARSE_DIRT), materials);
	}
}
