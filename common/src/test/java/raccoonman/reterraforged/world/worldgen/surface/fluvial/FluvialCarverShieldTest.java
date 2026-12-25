package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.chunk.CarvingMask;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** The carver shield on a hand-made halo: which columns it closes, from which block, and how it joins the game's own predicate. */
class FluvialCarverShieldTest {
	static final Levels LEVELS = new Levels(256, 63);
	static final int MIN_X = 32, MIN_Z = -48;
	static final int MIN_Y = -64, MAX_Y = 319;

	// Per local x (-1..16; every z alike): landform, floor block, top water block (none when -1), ground the chunk reports.
	static final byte[] LANDFORM = new byte[18];
	static final int[] FLOOR = new int[18], WATER = new int[18], GROUND = new int[18];
	// What the shield must close, per local x 0..15.
	static final int[] EXPECTED = new int[16];

	static void column(int x, byte landform, int floor, int water, int ground, int expected) {
		LANDFORM[x + 1] = landform;
		FLOOR[x + 1] = floor;
		WATER[x + 1] = water;
		GROUND[x + 1] = ground;
		if (x >= 0 && x < 16) {
			EXPECTED[x] = expected;
		}
	}

	static {
		int open = FluvialCarverShield.OPEN, m = FluvialCarverShield.MARGIN;
		column(-1, FluvialLandform.CHANNEL, 58, 61, 58, open); // in the halo
		column(0, FluvialLandform.WALL, 70, -1, 70, 58 - m); // a wall beside water: closed from the side
		column(1, FluvialLandform.NONE, 62, -1, 62, open); // not owned, at the sea's top water block
		column(2, FluvialLandform.WALL, 70, -1, 70, open);
		column(3, FluvialLandform.FLOODPLAIN, 66, -1, 67, 67 - m); // the chunk's ground, not the cell's floor
		column(4, FluvialLandform.BANK, 65, -1, 65, 60 - m); // bank beside the channel at 5
		column(5, FluvialLandform.CHANNEL, 60, 63, 60, 60 - m);
		column(6, FluvialLandform.CHANNEL, 62, 63, 62, 60 - m); // its lower neighbour's bed decides
		column(7, FluvialLandform.BANK, 64, -1, 64, 62 - m);
		column(8, FluvialLandform.SEA, 50, -1, 50, open);
		column(9, FluvialLandform.FILLED_BASIN, 66, -1, 66, open);
		column(10, FluvialLandform.LAKE, 66, 66, 66, open); // a water level at the floor holds no water
		column(11, FluvialLandform.FLOODPLAIN, 70, -1, 70, 70 - m);
		column(12, FluvialLandform.BANK, 72, -1, 72, 72 - m);
		column(13, FluvialLandform.FLOODPLAIN, 62, -1, 62, 62 - m); // owned ground at the sea's top water block
		column(14, FluvialLandform.BANK, 63, -1, 63, 63 - m);
		column(15, FluvialLandform.WALL, 62, -1, 62, 62 - m); // there the class does not count, ownership does
		column(16, FluvialLandform.NONE, 75, -1, 75, open);
	}

	static float height(int y) {
		return (y + 0.5F) / LEVELS.worldHeight;
	}

	static FluvialCarverShield shield(List<Integer> groundReads) {
		return shield(groundReads, new ArrayList<>());
	}

	static FluvialCarverShield shield(List<Integer> groundReads, List<Integer> ownershipCalls) {
		return shield(groundReads, ownershipCalls, new ArrayList<>(), false);
	}

	// The overlay keeps the surfaces of this halo's floodplain and bank columns (FluvialOverlay.keepsSurface answers from the
	// position); with dryLandformsAsBank every dry cell carries BANK instead of its landform, as a cell path can give a column the
	// read layer raised to a bank floor.
	static FluvialCarverShield shield(List<Integer> groundReads, List<Integer> ownershipCalls, List<Integer> surfaceCalls, boolean dryLandformsAsBank) {
		Cell cell = new Cell();
		return FluvialCarverShield.plan(LEVELS, (blockX, blockZ) -> {
			int x = blockX - MIN_X + 1;
			cell.reset();
			cell.fluvialLandform = dryLandformsAsBank && WATER[x] < 0 ? FluvialLandform.BANK : LANDFORM[x];
			cell.height = height(FLOOR[x]);
			cell.fluvialWaterLevel = WATER[x] < 0 ? 0.0F : height(WATER[x]);
			return cell;
		}, MIN_X, MIN_Z, (x, z) -> {
			groundReads.add(x);
			return GROUND[x + 1];
		}, (blockX, blockZ) -> {
			ownershipCalls.add(blockX - MIN_X);
			return LANDFORM[blockX - MIN_X + 1] != FluvialLandform.NONE;
		}, (blockX, blockZ) -> {
			surfaceCalls.add(blockX - MIN_X);
			byte landform = LANDFORM[blockX - MIN_X + 1];
			return landform == FluvialLandform.FLOODPLAIN || landform == FluvialLandform.BANK;
		});
	}

	@Test
	void closesWaterItsBankZoneAndFloodplainSurfacesAndNothingElse() {
		List<Integer> groundReads = new ArrayList<>(), ownershipCalls = new ArrayList<>();
		FluvialCarverShield shield = shield(groundReads, ownershipCalls);
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				int bottom = shield.bottom(WaterPlan.column(x, z));
				assertEquals(EXPECTED[x], bottom, "column " + x + "," + z + " (landform " + LANDFORM[x + 1] + ")");
				if (bottom == FluvialCarverShield.OPEN) {
					for (int y = MIN_Y; y <= MAX_Y; y++) {
						assertFalse(shield.test(x, y, z), "open column " + x + " at y " + y);
					}
				} else {
					assertFalse(shield.test(x, bottom - 1, z), "below the closed range of column " + x);
					assertTrue(shield.test(x, bottom, z) && shield.test(x, MAX_Y, z), "closed range of column " + x);
					assertTrue(shield.test(x + MIN_X, bottom, z + MIN_Z), "absolute coordinates name the same column");
				}
			}
		}
		assertTrue(shield.closesAnything());
		// The margin from the data: loose layers (sand, gravel) on banks and beds reach five blocks, so the sixth stays.
		assertEquals(55, shield.bottom(WaterPlan.column(5, 0)), "bed 60: the bed and five blocks below it stay");
		assertEquals(62, shield.bottom(WaterPlan.column(3, 0)), "floodplain ground 67");
		assertEquals(57, shield.bottom(WaterPlan.column(13, 0)), "owned ground at y 62");
		assertEquals(List.of(0, 1, 2, 3, 4, 7, 8, 9, 10, 11, 12, 13, 14, 15), groundReads.stream().distinct().sorted().toList(), "the ground is read for dry columns only");
		assertEquals(14 * 16, groundReads.size(), "once per dry column");
		assertEquals(List.of(1, 13, 15), ownershipCalls.stream().distinct().sorted().toList(), "ownership is asked only at the sea's top water block");
		assertEquals(3 * 16, ownershipCalls.size());
		assertEquals(62, LEVELS.waterY, "the sea's top water block for sea level 63");
	}

	// The tile filters change a dry cell's height and so the landform the overlay composes there (a bank floor raised on one path
	// only); the shield asks the overlay about the position instead, so it is the same whatever landform the cells carry.
	@Test
	void aDryColumnsLandformInTheCellsDoesNotChangeTheShield() {
		List<Integer> surfaceCalls = new ArrayList<>();
		FluvialCarverShield asComposed = shield(new ArrayList<>(), new ArrayList<>(), surfaceCalls, false);
		FluvialCarverShield asBank = shield(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), true);
		assertEquals(asComposed, asBank, "dry cells composed as BANK");
		assertEquals(List.of(0, 2, 3, 4, 7, 9, 10, 11, 12, 14), surfaceCalls.stream().distinct().sorted().toList(), "the overlay is asked about dry columns above the sea's top water block");
		assertEquals(10 * 16, surfaceCalls.size(), "once per such column");
	}

	@Test
	void dryDepositsKeepTheSameCarverShieldAsFloodplains() {
		var floodplain = dryFloodplainShield(false);
		var deposit = dryFloodplainShield(true);
		assertEquals(68, floodplain.bottom(0), "floodplain ground at Y=73");
		assertEquals(floodplain.bottom(0), deposit.bottom(0), "deposit starts the shield at the same Y");
		assertFalse(deposit.test(0, 67, 0), "below the deposit's shield");
		assertTrue(deposit.test(0, 68, 0), "first closed block under the deposit");
	}

	private static FluvialCarverShield dryFloodplainShield(boolean deposit) {
		int x = 32, z = 32, worldHeight = 256;
		var header = new StoredForm.Header(0, 0, 8, 16, 16, 62, new ReadParameters());
		int indexSize = (int) Math.ceil((header.width - 1) * header.spacing / ChannelVectors.INDEX_CELL) + 1;
		var floats = new float[0];
		var ints = new int[0];
		var vectors = ChannelVectors.of(new int[] {0}, floats, floats, floats, floats, floats, ints, ints,
			new byte[0], floats, ints, 0, 0, indexSize, indexSize, new int[indexSize * indexSize + 1], ints);
		int nodes = StoredForm.EDGE * StoredForm.EDGE;
		var flags = new byte[nodes];
		var correction = new short[nodes];
		var top = new short[nodes];
		Arrays.fill(flags, (byte) (StoredForm.OWNED | StoredForm.FLOODPLAIN));
		Arrays.fill(correction, (short) Math.round(3.0 / StoredForm.DZ_QUANTUM));
		Arrays.fill(top, (short) Math.round(73.0 / StoredForm.Z_QUANTUM));
		var flags2 = deposit ? new byte[nodes] : null;
		var cover = deposit ? new byte[nodes] : null;
		var laid = deposit ? new float[nodes] : null;
		if (deposit) {
			Arrays.fill(flags2, (byte) (StoredForm.DEPOSIT | StoredForm.RAISED));
			Arrays.fill(cover, (byte) 12);
			Arrays.fill(laid, 3.0f);
		}
		var tile = new StoredForm.Tile(0, 0, correction, top, flags, null, null, cover, flags2, laid);
		var form = new StoredForm(header, new StoredForm.Tile[] {tile}, vectors);
		var reader = new FluvialReader(header, form.source(), vectors);
		var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 127, 127)), worldHeight);

		var sample = new BlockSample();
		reader.sample(x, z, 70, sample);
		assertEquals(deposit ? BlockSample.DEPOSIT : BlockSample.FLOODPLAIN, sample.landform);
		assertEquals(16.0, sample.distanceToWater);
		var cell = new Cell();
		cell.height = 70.0f / worldHeight;
		overlay.mark(cell, x, z);
		assertEquals(FluvialLandform.FLOODPLAIN, cell.fluvialLandform);
		overlay.compose(cell, x, z);
		assertEquals(FluvialLandform.FLOODPLAIN, cell.fluvialLandform);
		assertEquals(0.0f, cell.fluvialWaterLevel);
		assertEquals(73.0f, cell.height * worldHeight);
		assertTrue(overlay.keepsSurface(x, z, new BlockSample()),
			deposit ? "dry deposit keeps its surface" : "dry floodplain keeps its surface");

		return FluvialCarverShield.plan(new Levels(worldHeight, 62), (a, b) -> cell, x, z,
			(a, b) -> (int) (cell.height * worldHeight), overlay::owns, FluvialCarverShield.surfaces(overlay));
	}

	@Test
	void joinsTheGamesOwnPredicateInsteadOfReplacingIt() {
		FluvialCarverShield shield = shield(new ArrayList<>());
		CarvingMask.Mask game = (x, y, z) -> x == 2 && y == 10;
		CarvingMask mask = new CarvingMask(MAX_Y - MIN_Y + 1, MIN_Y);
		mask.setAdditionalMask(FluvialCarverShield.compose(game, shield));
		assertTrue(mask.get(2, 10, 7), "the game's old-chunk filter still holds");
		assertFalse(mask.get(2, 11, 7), "an open wall position");
		assertTrue(mask.get(5, 60 - FluvialCarverShield.MARGIN, 7), "the shield closes the channel");
		assertFalse(mask.get(5, 60 - FluvialCarverShield.MARGIN - 1, 7), "below the channel's closed range");
		mask.set(1, 5, 1);
		assertTrue(mask.get(1, 5, 1), "a carved position stays carved");
		assertFalse(mask.get(1, 6, 1));
	}
}
