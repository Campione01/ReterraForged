package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

class GlacierSurfaceRuleTest {
	private static final int X = 17824, Z = -2697;
	private static final ChunkPos CHUNK = new ChunkPos(X >> 4, Z >> 4);
	private static final long FOOT = 193L | 194L << 16 | 195L << 32 | (long) GlacierIce.GRAVEL << 48 | (long) GlacierIce.DEBRIS << 56;
	private static final long ARCH = 193L | 198L << 16 | 210L << 32 | (long) GlacierIce.PACKED << 48 | (long) GlacierIce.TUNNEL << 56;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static final class Front implements FluvialOverlay, AutoCloseable {
		final GeneratorContext world;
		int reads;

		Front(int rules, boolean enabled, boolean strata) {
			var preset = TestContexts.withRules(TestContexts.preset(), rules);
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.glaciers().enabled = enabled;
			preset.miscellaneous().strataDecorator = strata;
			this.world = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, this);
		}

		@Override public void close() { this.world.close(); }
		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) {}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			cell.fluvialLandform = x < X || x == X + 1 ? FluvialLandform.NONE
				: x == X + 2 ? FluvialLandform.SHORE : FluvialLandform.GLACIER;
			return false;
		}

		@Override
		public long glacier(int x, int z) {
			this.reads++;
			return x == X + 3 ? ARCH : x == X + 4 ? 0 : FOOT;
		}
	}

	// Stored face of the thin debris margin at the first column of a chunk, seed 42.
	private static BlockState face(int y) {
		if (y > 193) return GlacierBlocks.layer(FOOT, y, 0, 0);
		if (y >= 192) return Blocks.DIRT.defaultBlockState();
		if (y >= 189) return Blocks.GRAVEL.defaultBlockState();
		if (y >= 186) return Blocks.SAND.defaultBlockState();
		if (y >= 183) return Blocks.CLAY.defaultBlockState();
		return Blocks.STONE.defaultBlockState();
	}

	@Test
	void surveyedRockReachesTheRubbleAtTheFoot() {
		try (var front = new Front(WorldRules.GLACIERS, true, true)) {
			var stone = Blocks.STONE.defaultBlockState();
			var rule = FluvialSurfaceRule.wrap((x, y, z) -> face(y), front.world, CHUNK, stone);
			assertSame(Blocks.GRAVEL.defaultBlockState(), rule.tryApply(X, 195, Z));
			assertSame(Blocks.ANDESITE.defaultBlockState(), rule.tryApply(X, 194, Z));
			for (int y = 193; y >= 174; --y) {
				var expected = y >= 183 ? RockBeds.stoneAt(front.world, new BlockPos(X, y, Z)) : stone;
				assertSame(expected, rule.tryApply(X, y, Z), "Y " + y);
			}
			assertEquals(1, front.reads);
		}
	}

	@Test
	void onlySolidIceAtTheFinalMarkOwnsTheBed() {
		try (var front = new Front(WorldRules.GLACIERS, true, false)) {
			var rock = Blocks.GRANITE.defaultBlockState();
			var dirt = Blocks.DIRT.defaultBlockState();
			var rule = FluvialSurfaceRule.wrap((x, y, z) -> dirt, front.world, CHUNK, rock);
			var west = FluvialSurfaceRule.wrap((x, y, z) -> dirt, front.world, new ChunkPos(CHUNK.x - 1, CHUNK.z), rock);
			assertSame(rock, rule.tryApply(X, 193, Z));
			assertSame(dirt, west.tryApply(X - 1, 193, Z));
			assertSame(rock, rule.tryApply(X, 192, Z));
			assertSame(dirt, rule.tryApply(X + 1, 191, Z), "open ground");
			assertSame(dirt, rule.tryApply(X + 2, 193, Z), "lake shore");
			assertEquals(1, front.reads);
			assertSame(dirt, rule.tryApply(X + 3, 193, Z), "tunnel floor");
			assertSame(dirt, rule.tryApply(X + 4, 193, Z), "past the end of the ice run");
			assertEquals(3, front.reads);
		}
	}

	@Test
	void aGapOrASolidBedEndsThePile() {
		try (var front = new Front(WorldRules.GLACIERS, true, false)) {
			var rock = Blocks.STONE.defaultBlockState();
			var clay = Blocks.CLAY.defaultBlockState();
			var stops = new BlockState[] { rock, Blocks.TUFF.defaultBlockState(), Blocks.IRON_ORE.defaultBlockState(),
				Blocks.BEDROCK.defaultBlockState(), Blocks.WATER.defaultBlockState(), Blocks.AIR.defaultBlockState(), null };
			var rule = FluvialSurfaceRule.wrap((x, y, z) -> switch (y) {
				case 193 -> Blocks.PACKED_ICE.defaultBlockState();
				case 192 -> Blocks.COARSE_DIRT.defaultBlockState();
				case 191 -> stops[x - X - 5];
				default -> clay;
			}, front.world, CHUNK, rock);
			for (int i = 0; i < stops.length; ++i) {
				int x = X + 5 + i;
				assertSame(rock, rule.tryApply(x, 193, Z));
				assertSame(rock, rule.tryApply(x, 192, Z));
				assertSame(stops[i], rule.tryApply(x, 191, Z));
				assertSame(clay, rule.tryApply(x, 190, Z));
			}
			// Default stone is visited on either side of a carver opening, never in the gap.
			assertSame(rock, rule.tryApply(X, 193, Z));
			assertSame(clay, rule.tryApply(X, 188, Z));
			assertSame(clay, rule.tryApply(X, 187, Z));
			var plug = FluvialSurfaceRule.wrap((x, y, z) -> y == 193 ? rock : clay, front.world, CHUNK, rock);
			assertSame(rock, plug.tryApply(X, 193, Z));
			assertSame(clay, plug.tryApply(X, 192, Z));
		}
	}

	@Test
	void disabledAndOlderWorldsKeepTheWholeFaceWithoutLookingUpIce() {
		for (int rules : new int[] { WorldRules.BEACH_TURF, WorldRules.GLACIERS }) {
			try (var front = new Front(rules, rules != WorldRules.GLACIERS, true)) {
				var rule = FluvialSurfaceRule.wrap((x, y, z) -> face(y), front.world, CHUNK, Blocks.STONE.defaultBlockState());
				for (int y = 195; y >= 174; --y) assertSame(face(y), rule.tryApply(X, y, Z));
				assertEquals(0, front.reads);
			}
		}
	}
}
