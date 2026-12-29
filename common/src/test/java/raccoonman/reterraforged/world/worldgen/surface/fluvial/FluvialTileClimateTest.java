package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;

/**
 * The production path of placement, FluvialWaterPlacement.place with the random state's parts, on the water fixture:
 * - the tile climate carries the state sampler's region function, mapped to read its cells from their tiles, onto the new sampler
 *   (TerraBlender keeps it there; the unit tests have no TerraBlender and no mixins, so a stand-in keeps it in a map; what this cannot
 *   show is that TerraBlender's ParameterList then reads it, which the game's own mixins do);
 * - the plan's freezer reads the biome source through that sampler, not the chunk's own biome manager;
 * - a plan with seals is left in the chunk's plan slot for the end of the surface step;
 * - for a chunk out of the overlay's reach nothing is built: no region read, no biome asked.
 */
class FluvialTileClimateTest {
	@BeforeAll
	static void setUp() {
		FluvialWaterPlacementTest.setUp();
	}

	@AfterEach
	void closeContexts() {
		FluvialWaterPlacementTest.CONTEXTS.forEach(GeneratorContext::close);
		FluvialWaterPlacementTest.CONTEXTS.clear();
	}

	/** TerraBlender's region slot, kept beside the samplers; counts its reads. */
	static final class StandInRegion implements FluvialWaterPlacement.SamplerRegion {
		final Map<Climate.Sampler, DensityFunction> functions = new IdentityHashMap<>();
		int reads;

		@Override
		public DensityFunction get(Climate.Sampler sampler) {
			this.reads++;
			return this.functions.get(sampler);
		}

		@Override
		public void set(Climate.Sampler sampler, DensityFunction function) {
			this.functions.put(sampler, function);
		}
	}

	/** A biome source that gives snowy plains everywhere and keeps the samplers it is asked with. */
	static final class ColdSource extends BiomeSource {
		final Holder<Biome> snowy = FluvialWaterPlacementTest.biomes.getHolderOrThrow(Biomes.SNOWY_PLAINS);
		final List<Climate.Sampler> samplers = new ArrayList<>();
		final List<BlockPos> questions = new ArrayList<>();

		@Override
		protected MapCodec<? extends BiomeSource> codec() {
			throw new UnsupportedOperationException();
		}

		@Override
		protected Stream<Holder<Biome>> collectPossibleBiomes() {
			return Stream.of(this.snowy);
		}

		@Override
		public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
			this.questions.add(new BlockPos(x, y, z));
			if (this.samplers.isEmpty() || this.samplers.get(this.samplers.size() - 1) != sampler) {
				this.samplers.add(sampler);
			}
			return this.snowy;
		}
	}

	static final class SlotChunk extends ProtoChunk implements FluvialPlanSlot {
		Object plan;

		SlotChunk(int chunkX, int chunkZ) {
			super(new ChunkPos(chunkX, chunkZ), UpgradeData.EMPTY, LevelHeightAccessor.create(FluvialWaterPlacementTest.MIN_Y, FluvialWaterPlacementTest.HEIGHT),
				FluvialWaterPlacementTest.biomes, null);
		}

		@Override
		public Object reterraforged$waterPlan() {
			return this.plan;
		}

		@Override
		public void reterraforged$setWaterPlan(Object plan) {
			this.plan = plan;
		}
	}

	record State(NoiseRouter router, Climate.Sampler sampler, DensityFunction region) {
	}

	/** A router whose climate functions read the context's cells; the state's sampler with a region function (biome region cell). */
	static State state(GeneratorContext context) {
		DensityFunction zero = DensityFunctions.zero();
		DensityFunction temperature = new CellSampler(() -> context.lookup, CellSampler.Field.TEMPERATURE);
		DensityFunction erosion = new CellSampler(() -> context.lookup, CellSampler.Field.EROSION);
		NoiseRouter router = new NoiseRouter(zero, zero, zero, zero, temperature, zero, zero, erosion, zero, zero, zero, zero, zero, zero, zero);
		Climate.Sampler sampler = new Climate.Sampler(router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(), List.of());
		return new State(router, sampler, new CellSampler(() -> context.lookup, CellSampler.Field.BIOME_REGION));
	}

	@Test
	void theTileClimateCarriesTheRegionFunctionReadFromTheTiles() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		State state = state(context);
		StandInRegion region = new StandInRegion();
		region.set(state.sampler(), state.region());
		Climate.Sampler sampler = FluvialWaterPlacement.tileClimate(state.router(), state.sampler(), region);
		DensityFunction carried = region.functions.get(sampler);
		assertNotNull(carried, "the new sampler has no region function: TerraBlender would read its own region noise");
		assertInstanceOf(CellSampler.CacheChunk.class, carried, "the region function reads its cells from their tiles");
		WaterFixtureOverlay fixture = FluvialWaterPlacementTest.fixture;
		int compared = 0;
		Cell cell = new Cell();
		for (int dz = -64; dz <= 64; dz += 32) {
			for (int dx = -96; dx <= 96; dx += 32) {
				int x = fixture.originX() + dx, z = fixture.originZ() + dz;
				context.lookup.applyCell(cell.reset(), x, z, true, false);
				float expected = CellSampler.Field.BIOME_REGION.read(cell, context.generator.getHeightmap());
				assertEquals(expected, (float) carried.compute(new DensityFunction.SinglePointContext(x, 64, z)), "region at " + x + "," + z);
				compared++;
			}
		}
		assertEquals(35, compared);
		// Without a region function on the state (no TerraBlender) the new sampler gets none.
		StandInRegion none = new StandInRegion();
		Climate.Sampler plain = FluvialWaterPlacement.tileClimate(state.router(), state.sampler(), none);
		assertNull(none.functions.get(plain));
	}

	@Test
	void dryLandInsideTheOverlayNeedsNoTileClimate() {
		var fixture = FluvialWaterPlacementTest.fixture;
		var context = FluvialWaterPlacementTest.context(fixture);
		var lookup = new FluvialWaterPlacementTest.CountingLookup(context);
		context.lookup = lookup;
		var state = state(context);
		var region = new StandInRegion();
		region.set(state.sampler(), state.region());
		var cold = new ColdSource();
		var dry = new SlotChunk((fixture.originX() - 64) >> 4, (fixture.originZ() + 64) >> 4);
		assertFalse(FluvialWaterPlacement.place(dry, FluvialWaterPlacementTest.plains, context, FluvialWaterPlacementTest.STONE,
			cold, state.router(), state.sampler(), region));
		assertTrue(lookup.calls > 0, "the overlay reached this chunk and the planner read its halo");
		assertEquals(0, region.reads);
		assertTrue(cold.questions.isEmpty());
		assertNull(dry.plan);
	}

	@Test
	void eachFrozenRiverPlanBuildsOneSamplerAndMatchesTheEagerPlan() {
		var fixture = FluvialWaterPlacementTest.fixture;
		var context = FluvialWaterPlacementTest.context(fixture);
		var state = state(context);
		var region = new StandInRegion();
		region.set(state.sampler(), state.region());
		var plains = FluvialWaterPlacementTest.plains;
		int cx = fixture.originX() >> 4, cz = (fixture.originZ() + 6) >> 4;
		var reference = new ColdSource();
		var eager = FluvialWaterPlacement.tileClimate(state.router(), state.sampler(), region);
		var manager = plains.withDifferentSource((x, y, z) -> reference.getNoiseBiome(x, y, z, eager));
		var expected = FluvialWaterPlacement.plan(context, cx << 4, cz << 4, FluvialWaterPlacement.freezer(manager));
		assertTrue(reference.questions.size() > 1);
		boolean frozenChannel = false;
		for (int i = 0; i < WaterPlan.COLUMNS; i++) {
			if (expected.landform(i) != FluvialLandform.CHANNEL || !expected.hasWater(i)) continue;
			byte[] profile = expected.profile(i);
			frozenChannel |= profile[profile.length - 1] == WaterPlan.ICE;
		}
		assertTrue(frozenChannel, "the fixture must freeze a channel");

		var cold = new ColdSource();
		for (int n = 1; n <= 2; n++) {
			cold.questions.clear();
			var chunk = new SlotChunk(cx, cz);
			assertTrue(FluvialWaterPlacement.place(chunk, plains, context, FluvialWaterPlacementTest.STONE,
				cold, state.router(), state.sampler(), region));
			assertEquals(expected, chunk.plan);
			assertTrue(count(chunk, Blocks.ICE) > 0);
			assertEquals(reference.questions, cold.questions);
			assertEquals(1 + n, region.reads, "one eager build and one per placement");
			assertEquals(n, cold.samplers.size());
			assertNotSame(eager, cold.samplers.getLast());
		}
		assertNotSame(cold.samplers.getFirst(), cold.samplers.getLast());
	}

	@Test
	void placementFreezesWithTheBiomeSourceAndLeavesItsSealedPlanInTheSlot() {
		GeneratorContext context = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture);
		State state = state(context);
		WaterFixtureOverlay fixture = FluvialWaterPlacementTest.fixture;
		// The first chunk around the lake whose plan has water and seals.
		ChunkPos found = null;
		int lakeX = fixture.originX() + Math.round(WaterFixtureOverlay.LAKE_X), lakeZ = fixture.originZ() + Math.round(WaterFixtureOverlay.LAKE_Z);
		search: for (int cz = (lakeZ >> 4) - 2; cz <= (lakeZ >> 4) + 2; cz++) {
			for (int cx = (lakeX >> 4) - 2; cx <= (lakeX >> 4) + 2; cx++) {
				WaterPlan plan = FluvialWaterPlacement.plan(context, cx << 4, cz << 4);
				boolean sealed = false, water = false;
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					sealed |= plan.hasSeal(column);
					water |= plan.hasWater(column);
				}
				if (sealed && water) {
					found = new ChunkPos(cx, cz);
					break search;
				}
			}
		}
		assertNotNull(found, "no chunk with water and seals around the lake");

		StandInRegion region = new StandInRegion();
		region.set(state.sampler(), state.region());
		ColdSource cold = new ColdSource();
		SlotChunk chunk = new SlotChunk(found.x, found.z);
		assertTrue(FluvialWaterPlacement.place(chunk, FluvialWaterPlacementTest.plains, context, FluvialWaterPlacementTest.STONE, cold, state.router(), state.sampler(), region));
		assertFalse(cold.samplers.isEmpty(), "the freezer never asked the biome source");
		for (Climate.Sampler sampler : cold.samplers) {
			assertTrue(sampler != state.sampler() && region.functions.get(sampler) != null, "the biome source was asked with a sampler without the region function");
		}
		int ice = count(chunk, Blocks.ICE);
		assertTrue(ice > 0, "the lake did not freeze under the biome source's snowy plains");
		assertNotNull(chunk.plan, "the plan with seals was not left in the slot");
		assertInstanceOf(WaterPlan.class, chunk.plan);

		// The same chunk with the chunk's own (warm) biome manager throughout: no ice, so the ice above came from the source.
		SlotChunk warm = new SlotChunk(found.x, found.z);
		assertTrue(FluvialWaterPlacement.place(warm, FluvialWaterPlacementTest.plains, context, FluvialWaterPlacementTest.STONE, null, state.router(), state.sampler(), region));
		assertEquals(0, count(warm, Blocks.ICE));
		System.out.println("[tile climate] chunk " + found + ": " + ice + " ice blocks with the biome source, 0 with the chunk's biomes; " + cold.samplers.size()
			+ " sampler(s) asked, all with the region function");

		// Far out of the overlay's reach: nothing is read or built.
		StandInRegion farRegion = new StandInRegion();
		farRegion.set(state.sampler(), state.region());
		ColdSource farSource = new ColdSource();
		SlotChunk far = new SlotChunk(found.x + 4096, found.z + 4096);
		assertFalse(FluvialWaterPlacement.place(far, FluvialWaterPlacementTest.plains, context, FluvialWaterPlacementTest.STONE, farSource, state.router(), state.sampler(), farRegion));
		assertEquals(0, farRegion.reads, "the tile climate was built for a chunk out of reach");
		assertTrue(farSource.samplers.isEmpty());
		assertSame(null, far.plan);
	}

	static int count(ProtoChunk chunk, net.minecraft.world.level.block.Block block) {
		int count = 0;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		ChunkPos at = chunk.getPos();
		for (int y = chunk.getMinBuildHeight(); y < chunk.getMaxBuildHeight(); y++) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					count += chunk.getBlockState(pos.set(at.getMinBlockX() + x, y, at.getMinBlockZ() + z)).is(block) ? 1 : 0;
				}
			}
		}
		return count;
	}
}
