package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;

/**
 * The freezer's biome by cache state, on the real island (cold: most tops freeze). The freezer reads the biome above each water top
 * of the settle's halo. The world's own climate sampler asks the lookup without loading a tile: with the tile cached it gets the
 * tile's cell, without it the uncached path, which runs the overlay but not the tile filters. The climate fields themselves are the
 * same on both paths, but the heights are not, and the fake-water and beach rules that set continentalness, erosion and weirdness
 * read the heights, so the biome above the water and with it the plan can depend on what the cache holds; printed here. Placement
 * therefore reads every cell from its tile ({@link FluvialWaterPlacement#tileCells}), as the biome stage does for a chunk's own
 * biomes: with that sampler the biomes and the plans are the same with the tiles cached or not. Biomes come from the game's
 * overworld parameter table behind the game's zoom, as the world's biome source gives them.
 */
class RealIslandFreezerCacheTest {

	static Climate.ParameterList<ResourceKey<Biome>> overworld() throws Exception {
		List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> points = new ArrayList<>();
		Method addBiomes = OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", Consumer.class);
		addBiomes.setAccessible(true);
		addBiomes.invoke(new OverworldBiomeBuilder(), (Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>>) points::add);
		return new Climate.ParameterList<>(points);
	}

	static float field(CellSampler.Field field, Cell cell, Heightmap heightmap) {
		return field.read(cell, heightmap);
	}

	/** The world's biome source on this context: the cell's climate at each quart in the overworld table, behind the zoom. */
	static BiomeManager biomes(GeneratorContext context, Climate.ParameterList<ResourceKey<Biome>> table, HolderGetter<Biome> registry, CellSampler.Cache2d sampler) {
		Heightmap heightmap = context.generator.getHeightmap();
		Map<Long, Holder<Biome>> quarts = new HashMap<>();
		return new BiomeManager((qx, qy, qz) -> quarts.computeIfAbsent(ChunkPos.asLong(qx, qz), key -> {
			Cell cell = sampler.getAndUpdate(context.lookup, qx << 2, qz << 2, true);
			Climate.TargetPoint target = Climate.target(field(CellSampler.Field.TEMPERATURE, cell, heightmap), field(CellSampler.Field.MOISTURE, cell, heightmap),
				field(CellSampler.Field.CONTINENT, cell, heightmap), field(CellSampler.Field.EROSION, cell, heightmap), 0.0F, field(CellSampler.Field.WEIRDNESS, cell, heightmap));
			return registry.getOrThrow(table.findValue(target));
		}), BiomeManager.obfuscateSeed(RealIslandFixture.SEED));
	}

	@Test
	void theFreezerReadsTheSameBiomesWithTheTilesCachedOrNot() throws Exception {
		RealIslandFixture f = RealIslandFixture.get();
		Climate.ParameterList<ResourceKey<Biome>> table = overworld();
		HolderGetter<Biome> registry = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		BlockSample sample = new BlockSample();
		Set<Long> wanted = new LinkedHashSet<>();
		for (int z = f.box[1]; z <= f.box[3]; z += 8) {
			for (int x = f.box[0]; x <= f.box[2]; x += 8) {
				f.reader.sample(x, z, 200.0, sample);
				if (sample.owned && (sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE)) {
					wanted.add(ChunkPos.asLong(x >> 4, z >> 4));
				}
			}
		}
		// One context at a time, reduced to the numbers compared and closed before the next is built. k = 0: the world's own sampler
		// (no tile loaded); k = 1: placement's, every cell from its tile. The present context has every tile around the chunks.
		List<BlockPos> above = new ArrayList<>();
		Side present = side(f, wanted, table, registry, true, -1, above);
		Side[] absent = { side(f, wanted, table, registry, false, 0, above), side(f, wanted, table, registry, false, 1, above) };
		int sampled = present.heights().length, heights = 0, climate = 0;
		for (int i = 0; i < sampled; i++) {
			heights += absent[0].heights()[i] != present.heights()[i] ? 1 : 0;
			climate += Arrays.equals(absent[0].climate()[i], present.climate()[i]) ? 0 : 1;
		}
		int chunks = wanted.size(), columns = above.size();
		int[] frozen = new int[2], differing = new int[2], biomesDiffer = new int[2];
		String first = null;
		for (int k = 0; k < 2; k++) {
			for (int i = 0; i < columns; i++) {
				biomesDiffer[k] += absent[k].biomes().get(i).equals(present.biomesBySampler()[k].get(i)) ? 0 : 1;
			}
			for (long key : wanted) {
				WaterPlan planA = absent[k].plans().get(key), planB = present.plansBySampler()[k].get(key);
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					byte[] profile = planB.profile(column);
					if (profile.length > 0 && profile[profile.length - 1] == WaterPlan.ICE) {
						frozen[k]++;
					}
				}
				if (!planA.equals(planB)) {
					differing[k]++;
					if (first == null && k == 1) {
						first = "chunk " + new ChunkPos(key) + ": " + FluvialWaterPlacementTest.difference(planA, planB);
					}
				}
			}
		}
		System.out.println("[freezer] real island: " + sampled + " cells sampled, heights differ tile absent/present " + heights + ", climate fields differ " + climate
			+ "; " + columns + " water columns in " + chunks + " chunks. World sampler: biome above the top differs " + biomesDiffer[0] + ", plans differ in "
			+ differing[0] + " chunks; tile sampler: biomes differ " + biomesDiffer[1] + ", plans differ in " + differing[1] + " chunks, frozen tops " + frozen[1]);
		assertTrue(heights > 0, "the uncached path was not taken");
		assertTrue(frozen[1] > 0, "nothing froze: the test says nothing about the freezer");
		assertEquals(0, climate, "climate fields differ by cache state");
		assertEquals(0, biomesDiffer[1], "biomes above the water differ by cache state");
		assertEquals(0, differing[1], first);
	}

	/**
	 * What one context gives: heights and climate fields of every fifth column of the chunks, and per sampler the biome above each
	 * water top and the plans with that sampler's freezer. The present side (tiles loaded, sampler -1: both) also lists the water tops.
	 */
	record Side(float[] heights, float[][] climate, List<ResourceKey<Biome>> biomes, Map<Long, WaterPlan> plans, List<ResourceKey<Biome>>[] biomesBySampler,
		Map<Long, WaterPlan>[] plansBySampler) {
	}

	@SuppressWarnings("unchecked")
	static Side side(RealIslandFixture f, Set<Long> wanted, Climate.ParameterList<ResourceKey<Biome>> table, HolderGetter<Biome> registry, boolean tiles, int sampler,
		List<BlockPos> above) {
		GeneratorContext context = f.context();
		try {
			if (tiles) {
				for (long key : wanted) {
					ChunkPos pos = new ChunkPos(key);
					for (int dz = -2; dz <= 2; dz++) {
						for (int dx = -2; dx <= 2; dx++) {
							context.cache.provideAtChunk(pos.x + dx, pos.z + dz);
						}
					}
				}
				for (long key : wanted) {
					ChunkPos pos = new ChunkPos(key);
					WaterPlan still = FluvialWaterPlacement.plan(context, pos.getMinBlockX(), pos.getMinBlockZ());
					for (int column = 0; column < WaterPlan.COLUMNS; column++) {
						if (still.hasWater(column)) {
							above.add(new BlockPos(pos.getMinBlockX() + column % 16, still.waterTop(column) + 1, pos.getMinBlockZ() + column / 16));
						}
					}
				}
			}
			List<Float> heights = new ArrayList<>();
			List<float[]> climate = new ArrayList<>();
			Cell cell = new Cell();
			for (long key : wanted) {
				ChunkPos pos = new ChunkPos(key);
				for (int column = 0; column < WaterPlan.COLUMNS; column += 5) {
					context.lookup.applyCell(cell.reset(), pos.getMinBlockX() + column % 16, pos.getMinBlockZ() + column / 16, false, true);
					heights.add(cell.height);
					climate.add(new float[] { cell.temperature, cell.moisture, cell.erosion, cell.weirdness, cell.continentEdge });
				}
			}
			float[] heightArray = new float[heights.size()];
			for (int i = 0; i < heightArray.length; i++) {
				heightArray[i] = heights.get(i);
			}
			List<ResourceKey<Biome>>[] biomes = new List[2];
			Map<Long, WaterPlan>[] plans = new Map[2];
			for (int k = 0; k < 2; k++) {
				if (sampler >= 0 && sampler != k) {
					continue;
				}
				BiomeManager manager = biomes(context, table, registry, k == 0 ? new CellSampler.Cache2d() : FluvialWaterPlacement.tileCells());
				FluvialWaterPlanner.Freezer freezer = FluvialWaterPlacement.freezer(manager);
				biomes[k] = new ArrayList<>();
				for (BlockPos pos : above) {
					biomes[k].add(manager.getBiome(pos).unwrapKey().orElseThrow());
				}
				plans[k] = new HashMap<>();
				for (long key : wanted) {
					ChunkPos pos = new ChunkPos(key);
					plans[k].put(key, FluvialWaterPlacement.plan(context, pos.getMinBlockX(), pos.getMinBlockZ(), freezer));
				}
			}
			int only = Math.max(sampler, 0);
			return new Side(heightArray, climate.toArray(new float[0][]), biomes[only], plans[only], biomes, plans);
		} finally {
			context.close();
		}
	}
}
