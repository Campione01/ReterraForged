package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;

/** The production path of placement gives each new river chunk of a new world its current once, and nothing to any other chunk or world. */
class RiverCurrentPlacementTest {
	private final Map<Long, ChunkCurrent> stored = new HashMap<>();

	@BeforeAll
	static void setUp() {
		FluvialWaterPlacementTest.setUp();
	}

	@BeforeEach
	void keepWhatIsStored() {
		CurrentHooks.bind((chunk, current) -> assertSame(null, this.stored.put(chunk.getPos().toLong(), current), "stored twice"),
			(boat, status, velocity, forward, backward) -> velocity);
		CurrentHooks.record(true);
	}

	@AfterEach
	void close() {
		CurrentHooks.record(false);
		FluvialWaterPlacementTest.CONTEXTS.forEach(GeneratorContext::close);
		FluvialWaterPlacementTest.CONTEXTS.clear();
	}

	@Test
	void onlyTheOpenWaterOfRiversGetsACurrent() {
		GeneratorContext context = context(WorldRules.RIVER_CURRENTS);
		byte flow = FluvialWaterPlacementTest.fixture.riverFlow(0, 0, null);
		int flowing = 0, still = 0, without = 0;
		for (ProtoChunk chunk : place(context)) {
			WaterPlan plan = FluvialWaterPlacement.plan(context, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ());
			ChunkCurrent current = this.stored.get(chunk.getPos().toLong());
			without += current == null ? 1 : 0;
			for (int column = 0; column < WaterPlan.COLUMNS; column++) {
				boolean river = plan.hasWater(column) && plan.landform(column) == FluvialLandform.CHANNEL;
				assertEquals(river ? flow : 0, current == null ? 0 : current.flow(column));
				still += plan.hasWater(column) && !river ? 1 : 0;
				if (river) {
					flowing++;
					BlockPos top = new BlockPos(plan.minBlockX() + column % 16, current.surface(column), plan.minBlockZ() + column / 16);
					assertTrue(chunk.getBlockState(top).is(Blocks.WATER) && chunk.getBlockState(top.above()).isAir(), "the surface at " + top);
				}
			}
		}
		assertTrue(flowing > 0 && still > 0 && without > 0, flowing + " flowing, " + still + " standing columns, " + without + " chunks without a current");
	}

	@Test
	void anOlderWorldAndOneThatRecordsNothingStoreNothing() {
		place(context(WorldRules.RIVER_CURRENTS - 1));
		assertTrue(this.stored.isEmpty(), "an older world");
		CurrentHooks.record(false);
		place(context(WorldRules.RIVER_CURRENTS));
		assertTrue(this.stored.isEmpty(), "switched off");
	}

	@Test
	void iceAndWaterOutsideTheWorldHaveNoOpenSurface() {
		WaterPlan plan = new WaterPlan(0, 0);
		byte[] tops = { WaterPlan.SOURCE, WaterPlan.ICE, WaterPlan.FALLING };
		for (int column = 0; column < tops.length; column++) {
			plan.setWater(column, 62, 63, FluvialLandform.CHANNEL, WaterColumnType.STILL);
			plan.setProfile(column, new byte[] { tops[column] });
		}
		assertEquals(63, plan.openSurface(0, -64, 63));
		assertEquals(ChunkCurrent.NO_SURFACE, plan.openSurface(1, -64, 63));
		assertEquals(63, plan.openSurface(2, -64, 63), "a fall keeps its direction, so that a boat can be lifted over it");
		assertEquals(ChunkCurrent.NO_SURFACE, plan.openSurface(0, -64, 62));
		assertEquals(ChunkCurrent.NO_SURFACE, plan.openSurface(3, -64, 63));
	}

	@Test
	void theGameStillMovesItsBoatsWhereTheHookIs() {
		assertTrue(OptionalHooks.boatCurrents());
	}

	private static GeneratorContext context(int rules) {
		Preset preset = TestContexts.withRules(FluvialWaterPlacementTest.preset, rules).copy();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), FluvialWaterPlacementTest.SEED, TestContexts.TILE_SIZE,
			TestContexts.BATCH_COUNT, false, FluvialWaterPlacementTest.fixture);
		FluvialWaterPlacementTest.CONTEXTS.add(context);
		return context;
	}

	/** The chunks around the lake and the trunk, each with its water placed as in the game. */
	private static Iterable<ProtoChunk> place(GeneratorContext context) {
		var state = FluvialTileClimateTest.state(context);
		var fixture = FluvialWaterPlacementTest.fixture;
		var chunks = new HashMap<Long, ProtoChunk>();
		for (int chunkZ = fixture.originZ() - 40 >> 4; chunkZ <= fixture.originZ() + 60 >> 4; chunkZ++) {
			for (int chunkX = fixture.originX() - 80 >> 4; chunkX <= fixture.originX() + 80 >> 4; chunkX++) {
				ProtoChunk chunk = FluvialWaterPlacementTest.terrainChunk(context, chunkX, chunkZ);
				FluvialWaterPlacement.place(chunk, FluvialWaterPlacementTest.plains, context, FluvialWaterPlacementTest.STONE, null, state.router(), state.sampler(),
					new FluvialTileClimateTest.StandInRegion());
				chunks.put(ChunkPos.asLong(chunkX, chunkZ), chunk);
			}
		}
		return chunks.values();
	}
}
