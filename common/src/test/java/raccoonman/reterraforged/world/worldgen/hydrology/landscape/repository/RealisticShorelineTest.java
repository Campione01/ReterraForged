package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class RealisticShorelineTest {
	private static final double SEA_LEVEL = 62.0;

	private static BlockSample ordinary(double height) {
		BlockSample sample = new BlockSample();
		sample.owned = true;
		sample.height = height;
		sample.floor = Double.NaN;
		return sample;
	}

	private static double height(BlockSample sample, double beachNoise, double inlandDistance) {
		return sample.height + RealisticFluvialOverlay.shoreRelief(sample, SEA_LEVEL, beachNoise)
			* RealisticFluvialOverlay.shoreWaterWeight(inlandDistance);
	}

	@Test
	void ordinaryShelfVariesWhichBlocksEmergeAboveTheSea() {
		BlockSample sample = ordinary(SEA_LEVEL + 0.25);
		assertTrue(height(sample, 1, 16) < SEA_LEVEL);
		assertEquals(sample.height, height(sample, 2.5, 16));
		sample.height = SEA_LEVEL - 0.25;
		sample.landform = BlockSample.SEA;
		assertTrue(height(sample, 4, 16) > SEA_LEVEL);
	}

	@Test
	void reliefTapersToZeroAtBothEdgesOfTheShallowBand() {
		BlockSample sample = ordinary(SEA_LEVEL + 2);
		assertEquals(sample.height, height(sample, 1, 16));
		sample.height = SEA_LEVEL - 2;
		sample.landform = BlockSample.SEA;
		assertEquals(sample.height, height(sample, 1, 16));
		for (double height : new double[] { SEA_LEVEL - 1.999, SEA_LEVEL + 1.999 }) {
			sample.height = height;
			double lowered = height(sample, 1, 16);
			assertTrue(lowered < height && height - lowered < 0.001);
		}
	}

	@Test
	void plannedLandformsAndTheirFloorsKeepTheReadLayersHeights() {
		for (byte landform : new byte[] { BlockSample.CHANNEL, BlockSample.OPEN_BRANCH, BlockSample.LAKE,
			BlockSample.OXBOW, BlockSample.WETLAND, BlockSample.BANK, BlockSample.FLOODPLAIN, BlockSample.FILLED,
			BlockSample.DEPOSIT, BlockSample.TERRACE, BlockSample.PALEOCHANNEL, BlockSample.WALL }) {
			BlockSample marked = ordinary(SEA_LEVEL + 1);
			marked.landform = landform;
			assertEquals(marked.height, height(marked, 1, 16));
		}
		BlockSample absolute = ordinary(SEA_LEVEL + 1);
		absolute.absolute = true;
		assertEquals(absolute.height, height(absolute, 1, 16));
		BlockSample floor = ordinary(SEA_LEVEL + 1);
		floor.floor = SEA_LEVEL + 0.5;
		assertEquals(floor.height, height(floor, 1, 16));
	}

	@Test
	void fadesIntoReachSurroundingsAndExistingTerrainCorrections() {
		BlockSample sample = ordinary(SEA_LEVEL + 1);
		double full = height(sample, 1, 16);
		double near = height(sample, 1, 9);
		assertTrue(near > full && near < sample.height);
		assertEquals(sample.height, height(sample, 1, 6));
		sample.correction = -0.125;
		double corrected = height(sample, 1, 16);
		assertTrue(corrected > full && corrected < sample.height);
		sample.correction = 0.25;
		assertEquals(sample.height, height(sample, 1, 16));
	}

	@Test
	void seaSideUsesInlandWaterDistanceInsteadOfZero() {
		FluvialReader reader = shelfWithChannel();
		int units = 128;
		var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 120, 120)), units);
		BlockSample sample = new BlockSample();
		double base = SEA_LEVEL - 0.25;
		int[] columns = { 96, 77, 73, 64 };
		int[] distances = { 16, 9, 5, 0 };
		for (int i = 0; i < columns.length; i++) {
			int z = columns[i];
			reader.sample(64, z, base, sample);
			assertEquals(i < 3 ? BlockSample.SEA : BlockSample.CHANNEL, sample.landform);
			assertEquals(0.0, sample.distanceToWater);
			float expected = (float) (height(sample, 4, distances[i]) / units);
			Cell cell = new Cell();
			cell.height = (float) (base / units);
			cell.beachNoise = 4.0F / units;
			overlay.compose(cell, 64, z);
			assertEquals(expected, cell.height, "distance from inland water at z=" + z);
			assertEquals(i < 2 ? FluvialLandform.NONE : i == 2 ? FluvialLandform.SEA : FluvialLandform.CHANNEL, cell.fluvialLandform);
		}
	}

	@Test
	void preparedRillKeepsItsExactBedAndWaterWhereOrdinaryShoreMoves() {
		FluvialReader reader = shelfWithChannel();
		int units = 128;
		var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 120, 120);
		var column = new RillPlan.Column(64, 96, 60, 61);
		var ordinary = new RealisticFluvialOverlay(List.of(island), units);
		var withRill = new RealisticFluvialOverlay(List.of(island.withRills(RillPlan.of(List.of(column)))), units);
		float base = (float) ((SEA_LEVEL + 0.25) / units);
		Cell shelf = new Cell();
		shelf.height = base;
		shelf.beachNoise = 1.0F / units;
		Cell rill = new Cell();
		rill.copyFrom(shelf);

		assertTrue(ordinary.compose(shelf, 64, 96));
		assertEquals(FluvialLandform.SEA, shelf.fluvialLandform);
		withRill.compose(rill, 64, 96);
		assertEquals(base, rill.height);
		assertEquals(FluvialLandform.CREEK, rill.fluvialLandform);
		assertEquals(column, rill.fluvialRill);
		assertEquals(61.0F / units, rill.fluvialWaterLevel);
	}


	private static FluvialReader shelfWithChannel() {
		int cells = 4;
		int[] offsets = new int[cells * cells + 1];
		Arrays.setAll(offsets, i -> i);
		ChannelVectors vectors = ChannelVectors.of(new int[] { 0, 2 }, new float[] { 16, 112 }, new float[] { 64, 64 },
			new float[] { 62, 62 }, new float[] { 2, 2 }, new float[] { 8, 8 }, new int[] { 1 }, new int[] { -1 },
			new byte[] { ChannelVectors.END_OCEAN }, new float[0], new int[0], 0, 0, cells, cells, offsets, new int[cells * cells]);
		ReadParameters read = new ReadParameters();
		read.sideReach = 0.0;
		StoredForm.Header header = new StoredForm.Header(0, 0, 8, 16, 16, SEA_LEVEL, read);
		int size = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		StoredForm.Tile tile = new StoredForm.Tile(0, 0, new short[size], new short[size], flags, null, null);
		StoredForm form = new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
		return new FluvialReader(header, form.source(), vectors);
	}
}
