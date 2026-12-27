package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;

import static org.junit.jupiter.api.Assertions.*;

class RiverDebrisTest {
	private static final int X = -9, Z = -9, Y = 80;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void widthComesFromTheWetStepAndLargeRocksNeedAGorge() {
		for (int reach : new int[]{0, RiverDeposit.MEDIUM, RiverDeposit.LARGE}) {
			var site = new Site();
			site.stream.fluvialReach = (short) reach;
			site.slope = reach == RiverDeposit.MEDIUM;
			if (reach == RiverDeposit.LARGE) {
				site.expectEmpty();
				site.gorge = true;
			}
			RiverDebris.place(site);
			assertEquals(1, site.boulders);
			assertEquals(0, site.logs);
			int top = site.floor(X, Z) + 1;
			long width = site.placed.keySet().stream().filter(p -> p.getY() == top && p.getZ() == Z).count();
			if (reach == 0) {
				assertTrue(width >= 1 && width <= 2);
				assertEquals(width, site.placed.size());
			} else {
				assertTrue(reach == RiverDeposit.MEDIUM ? width >= 2 && width <= 3 : width >= 3 && width <= 5);
				assertTrue(site.placed.values().stream().anyMatch(s -> s.is(Blocks.MOSSY_COBBLESTONE)));
			}
			for (BlockPos pos : site.placed.keySet()) {
				assertTrue(pos.getZ() <= Z);
				assertTrue(site.state(pos.getX(), pos.getY() - 1, pos.getZ()).blocksMotion());
			}
		}
	}

	@Test
	void theStepMustBeOpenAndAStillSourceOnTheLipIsNotSafe() {
		var site = new Site();
		site.lip = true;
		site.expectEmpty();
		site.lip = false;
		site.surface = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 2);
		site.expectEmpty();
		site.surface = Blocks.ICE.defaultBlockState();
		site.expectEmpty();
		site.surface = Blocks.WATER.defaultBlockState();
		site.quiet = false;
		site.expectEmpty();
		site.quiet = true;
		site.cold = true;
		site.expectEmpty();
		site.cold = false;
		site.stream.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_RIFFLE, 0, 7);
		site.expectEmpty();
		site.stream.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_STEP, 0, 7);
		site.rocks = false;
		site.expectEmpty();
		site.rocks = site.wholeReach = true;
		RiverDebris.place(site);
		assertEquals(2, site.boulders);
		var medium = new Site();
		medium.wholeReach = medium.slope = true;
		medium.stream.fluvialReach = RiverDeposit.MEDIUM;
		RiverDebris.place(medium);
		assertEquals(3, medium.boulders);
	}

	@Test
	void theShoulderOfAGorgeBoulderLeavesTheFallingSheetOpen() {
		var shoulder = new BlockPos(X, Y + 1, Z - 1);
		for (boolean fall : new boolean[]{false, true}) {
			var site = new Site();
			site.stream.fluvialReach = RiverDeposit.LARGE;
			site.gorge = true;
			if (fall) site.addFall(Z - 1);
			RiverDebris.place(site);
			assertEquals(1, site.boulders);
			assertEquals(!fall, site.placed.containsKey(shoulder));
			for (var pos : site.placed.keySet()) {
				assertEquals(WaterSurfaceResolver.NO_WATER, site.water(pos.getX(), pos.getZ()));
			}
		}
	}

	@Test
	void aFallAcrossTheMiddleOfATrunkLeavesNeitherEndInPlace() {
		var site = bareBar();
		site.head = true;
		site.addFall(Z - 3);
		site.expectEmpty();
		site.fall = null;
		RiverDebris.place(site);
		assertEquals(1, site.logs);
		assertTrue(site.placed.containsKey(new BlockPos(site.x0 + 7, Y + 1, Z - 3)));
	}

	private static Site bareBar() {
		var site = new Site(-2);
		site.bank.biome = BiomeType.TAIGA;
		site.bank.fluvialGrowth = RiverGrowth.RAPID;
		site.bank.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_BAR, ColumnClass.BAND_WET_EDGE, 7);
		site.bank.fluvialReach = RiverDeposit.LARGE | 4;
		return site;
	}

	@Test
	void onlyTheHeadOfABareBarCatchesDriftwoodAndTheEntireTrunkHasToFit() {
		var site = bareBar();
		int x = site.x0 + 7;
		site.expectEmpty();
		site.head = true;
		site.bank.fluvialReach |= RiverDeposit.WOODED;
		site.expectEmpty();
		site.bank.fluvialReach = RiverDeposit.LARGE | 4;
		site.obstacle = new BlockPos(x, Y + 1, Z - 3);
		site.expectEmpty();
		site.obstacle = new BlockPos(x, Y, Z - 2);
		site.expectEmpty();
		site.obstacle = null;
		RiverDebris.place(site);
		assertEquals(1, site.logs);
		assertEquals(0, site.boulders);
		assertTrue(site.placed.size() >= 5 && site.placed.size() <= 8);
		for (int i = 0; i < site.placed.size(); i++) {
			var log = site.state(x, Y + 1, Z - i);
			assertTrue(log.is(Blocks.SPRUCE_LOG) || log.is(Blocks.STRIPPED_SPRUCE_LOG));
			assertEquals(Direction.Axis.Z, log.getValue(RotatedPillarBlock.AXIS));
		}
	}

	@Test
	void aFallenTrunkNeedsWoodAndLeavesSnowAndFlowAlone() {
		var site = new Site(-3);
		site.singleRow = true;
		site.rocks = false;
		site.bank.fluvialGrowth = RiverGrowth.RAPID;
		site.expectEmpty();
		site.bank.biome = BiomeType.TROPICAL_RAINFOREST;
		site.cold = true;
		site.expectEmpty();
		site.cold = false;
		site.quiet = false;
		site.expectEmpty();
		site.quiet = true;
		RiverDebris.place(site);
		assertEquals(1, site.logs);
		int length = 0;
		for (var entry : site.placed.entrySet()) {
			var state = entry.getValue();
			if (state.is(Blocks.MOSS_CARPET)) continue;
			assertTrue(state.is(Blocks.JUNGLE_LOG) || state.is(Blocks.STRIPPED_JUNGLE_LOG));
			assertEquals(Direction.Axis.X, state.getValue(RotatedPillarBlock.AXIS));
			assertEquals(Z, entry.getKey().getZ());
			length++;
		}
		assertTrue(length >= 4 && length <= 6);
	}

	@Test
	void sparseAndWoodedRapidBanksHaveDifferentLogCounts() {
		int chunks = 900;
		int normal = 0, rapid = 0;
		for (int cx = 0; cx < chunks; cx++) {
			normal += bankLogs(cx, false);
			rapid += bankLogs(cx, true);
		}
		int blocks = chunks * 16;
		assertTrue(normal * 100 <= blocks && normal * 150 >= blocks, "ordinary logs " + normal);
		assertTrue(rapid * 40 <= blocks && rapid * 60 >= blocks, "rapid logs " + rapid);
		System.out.println("Driftwood per " + blocks + " bank blocks, ordinary " + normal + ", wooded rapid " + rapid);
	}

	private static int bankLogs(int cx, boolean rapid) {
		var site = new Site(cx);
		site.rocks = false;
		site.bank.biome = BiomeType.TAIGA;
		site.bank.fluvialReach = RiverDeposit.MEDIUM;
		if (rapid) site.bank.fluvialGrowth = RiverGrowth.RAPID;
		RiverDebris.place(site);
		return site.logs;
	}

	@Test
	void neighbouringChunksCannotLayParallelLogsEvenAtDifferentAnglesOfTheRiver() {
		var slopes = new ArrayList<BlockPos>();
		for (int cz = -1; cz <= 1; cz++) for (int cx = -1; cx <= 1; cx++) {
			int bearing = Driftwood.bearing(42, cx, cz);
			if (bearing < 0) continue;
			var site = new Site(cx, cz);
			site.bank.fluvialReach = (short) (RiverDeposit.SWAMP | bearing);
			RiverDebris.place(site);
			assertEquals(1, site.logs);
			var logs = site.placed.keySet().stream().filter(pos -> pos.getY() == Y + 1).toList();
			for (int i = 1; i < logs.size(); i++) assertEquals(1, logs.get(i).distManhattan(logs.get(i - 1)));
			var delta = logs.getLast().subtract(logs.getFirst());
			for (var other : slopes) assertNotEquals(delta.getX() * other.getZ(), delta.getZ() * other.getX());
			slopes.add(delta);
		}
		assertEquals(8, slopes.size());
	}

	private static final class Site extends RiverPlants.Patch {
		final Cell bank = new Cell(), stream = new Cell();
		final Map<BlockPos, BlockState> placed = new LinkedHashMap<>();
		boolean lip, gorge, head, wholeReach, cold, slope;
		boolean quiet = true, rocks, singleRow;
		final int shore;
		BlockState surface = Blocks.WATER.defaultBlockState();
		BlockPos obstacle;
		WaterPlan fall;

		Site() {
			this(-1);
			rocks = true;
		}

		Site(int cx) {
			this(cx, -1);
		}

		Site(int cx, int cz) {
			super(cx * 16, cz * 16, 42, null, null, null);
			shore = z0 + 7;
			bank.fluvialFlags = stream.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
			bank.fluvialLandform = FluvialLandform.BANK;
			bank.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_NONE, ColumnClass.BAND_WET_EDGE, 7);
			stream.fluvialLandform = FluvialLandform.CHANNEL;
			stream.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_STEP, 0, 7);
		}

		void expectEmpty() {
			RiverDebris.place(this);
			assertTrue(placed.isEmpty());
			assertEquals(0, logs);
			assertEquals(0, boulders);
		}

		void addFall(int row) {
			var levels = new Levels(256, 63);
			var dry = new Cell();
			dry.height = (float) Y / levels.worldHeight;
			var wet = new Cell();
			wet.fluvialLandform = FluvialLandform.CHANNEL;
			fall = FluvialWaterPlanner.plan(levels, (x, z) -> {
				if (z != row) return dry;
				int top = x < x0 + 7 ? Y : Y - 5;
				wet.height = (float) (top - 2) / levels.worldHeight;
				wet.fluvialWaterLevel = (float) top / levels.worldHeight;
				return wet;
			}, x0, z0);
			int plunge = WaterPlan.column(7, row - z0);
			assertEquals(WaterColumnType.WATERFALL, fall.type(plunge - 1));
			assertEquals(Y, fall.waterTop(plunge));
			assertEquals(Y - 5, fall.surface(plunge));
			var sheet = state(x0 + 7, Y - 1, row);
			assertEquals(WaterPlan.level(WaterPlan.FALLING), sheet.getValue(LiquidBlock.LEVEL).intValue());
		}

		private int fallColumn(int x, int z) {
			if (fall == null) return -1;
			int column = WaterPlan.column(x - x0, z - z0);
			return fall.hasWater(column) ? column : -1;
		}

		@Override Cell cell(int x, int z) { assertTrue(in(x, z)); return z > shore || fallColumn(x, z) >= 0 ? stream : bank; }
		@Override int floor(int x, int z) {
			int column = fallColumn(x, z);
			if (column >= 0) return fall.bed(column);
			return z > shore ? Y - 2 : slope && x == X ? Y + 1 : Y;
		}
		@Override int water(int x, int z) {
			int column = fallColumn(x, z);
			if (column >= 0) return fall.surface(column);
			return z <= shore ? WaterSurfaceResolver.NO_WATER : lip && x > X ? Y - 1 : Y;
		}
		@Override boolean head(int x, int z) { return head && x == x0 + 7 && z == shore; }
		@Override boolean rockGroup(int x, int z) { return rocks && (wholeReach || x == X && z == Z + 1); }
		@Override boolean gorge(int x, int z) { return gorge; }
		@Override boolean cold(int x, int z) { return cold; }
		@Override boolean quiet(int x, int y, int z) { return quiet; }

		@Override BlockState state(int x, int y, int z) {
			BlockPos pos = new BlockPos(x, y, z);
			if (pos.equals(obstacle)) return (y == Y ? Blocks.AIR : Blocks.SNOW).defaultBlockState();
			int column = fallColumn(x, z);
			if (column >= 0 && y > fall.bed(column) && y <= fall.waterTop(column)) {
				int level = WaterPlan.level(fall.profile(column)[y - fall.bed(column) - 1]);
				return Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, level);
			}
			if (y == water(x, z)) return surface;
			if (y <= floor(x, z)) return Blocks.GRAVEL.defaultBlockState();
			return placed.getOrDefault(pos, Blocks.AIR.defaultBlockState());
		}

		@Override boolean clear(int x, int y, int z) {
			return in(x, z) && (!singleRow || z == shore) && !cold(x, z) && state(x, y, z).isAir() && quiet(x, y, z);
		}

		@Override boolean put(int x, int y, int z, BlockState block) {
			if (!clear(x, y, z)) return false;
			placed.put(new BlockPos(x, y, z), block);
			return true;
		}
	}
}
