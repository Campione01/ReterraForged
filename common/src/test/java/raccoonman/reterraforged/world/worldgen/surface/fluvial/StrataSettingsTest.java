package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;

/** The two rows of the strata, from the preset's value to the blocks of a generated chunk. */
class StrataSettingsTest {
	private static final ChunkPos POS = new ChunkPos(-144, -196);
	/** The surface rules' soil ends above this depth, and their deepslate begins below this height. */
	private static final int SOIL = 8, BOTTOM_Y = 20;
	private static Set<Block> ORE_COMPATIBLE, LOOSE;
	private static Preset olderWorld;
	private static GeneratorContext context;
	private static StrataTerrainFixture terrain;

	@BeforeAll
	static void prepare() throws Exception {
		TestContexts.bootstrapMinecraft();
		ORE_COMPATIBLE = Set.of(Blocks.STONE, Blocks.GRANITE, Blocks.ANDESITE, Blocks.DIORITE);
		LOOSE = Set.of(Blocks.COARSE_DIRT, Blocks.SAND, Blocks.GRAVEL, Blocks.CLAY);
		olderWorld = TestContexts.preset();
		olderWorld.miscellaneous().erosionDecorator = false;
		context = GeneratorContext.makeCached(olderWorld, TestContexts.noise(olderWorld), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true);
		terrain = new StrataTerrainFixture(context);
	}

	@BeforeEach
	void newWorldWithLayersOfOreRocks() {
		// With rock beds there is less of each rock in one chunk: RockBedsTest.
		context.preset = TestContexts.withRules(olderWorld, WorldRules.SURFACE_SETTINGS);
		olderWorld.miscellaneous().strataDecorator = olderWorld.miscellaneous().oreCompatibleStoneOnly = true;
	}

	@Test
	void theSwitchDecidesBetweenLayersAndPlainStone() {
		assertTrue(ground().containsAll(ORE_COMPATIBLE), "layers");
		olderWorld.miscellaneous().strataDecorator = false;
		assertEquals(Set.of(Blocks.STONE), ground());
		context.preset = olderWorld;
		assertTrue(ground().containsAll(ORE_COMPATIBLE), "an older world keeps its layers");
	}

	@Test
	void otherRocksJoinTheLayersOnlyWithTheRowOff() {
		var rocks = ground();
		rocks.removeAll(LOOSE);
		assertEquals(ORE_COMPATIBLE, rocks);
		olderWorld.miscellaneous().oreCompatibleStoneOnly = false;
		rocks = ground();
		rocks.removeAll(LOOSE);
		assertTrue(rocks.removeAll(ORE_COMPATIBLE));
		assertTrue(!rocks.isEmpty() && Set.of(Blocks.TUFF, Blocks.CALCITE, Blocks.DEEPSLATE).containsAll(rocks), rocks.toString());
		context.preset = olderWorld;
		rocks = ground();
		rocks.removeAll(LOOSE);
		assertEquals(ORE_COMPATIBLE, rocks, "an older world");
	}

	/** A landmass computed in the editor would be thrown away if its world, whose data pack fills the tags, had another identity. */
	@Test
	void theEditorKnowsTheRocksOfAWorldThatIsNotThereYet() {
		context.preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		try {
			var oreRocks = FluvialInputFingerprint.from(context.preset);
			olderWorld.miscellaneous().oreCompatibleStoneOnly = false;
			var allRocks = FluvialInputFingerprint.from(context.preset);
			assertNotEquals(oreRocks, allRocks);
			try (var world = new StrataInputs(context, terrain.randomState)) {
				assertEquals(allRocks, FluvialInputFingerprint.from(context.preset), "in the world");
				olderWorld.miscellaneous().oreCompatibleStoneOnly = true;
				assertEquals(oreRocks, FluvialInputFingerprint.from(context.preset), "in the editor after that world");
			}
			try (var world = new StrataInputs(context, terrain.randomState)) {
				assertEquals(oreRocks, FluvialInputFingerprint.from(context.preset), "in the world");
			}
		} finally {
			context.preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		}
	}

	/** Every block below the soil of the chunk after its surface stage, with the tags as the preset's data pack fills them. */
	private static Set<Block> ground() {
		try (var inputs = new StrataInputs(context, terrain.randomState)) {
			var chunk = terrain.prepare(POS);
			terrain.noise(chunk);
			new CacheBlockStages(context, terrain, inputs).surface(chunk);
			Set<Block> blocks = new HashSet<>();
			var pos = new BlockPos.MutableBlockPos();
			for (int i = 0; i < 256; i++) {
				int x = POS.getBlockX(i & 15), z = POS.getBlockZ(i >> 4);
				for (int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - SOIL; y > BOTTOM_Y; y--) {
					var state = chunk.getBlockState(pos.set(x, y, z));
					if (!state.isAir() && state.getFluidState().isEmpty()) blocks.add(state.getBlock());
				}
			}
			// The surface rules lay soil on the floor of open caves too.
			blocks.removeAll(Set.of(Blocks.GRASS_BLOCK, Blocks.DIRT));
			return blocks;
		}
	}
}
