package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

class BiomePatchesTest {
	private static final BiomeGround NO = BiomeGround.UNCHANGED;
	private static final BiomeGround STRIP = new BiomeGround(Site.GREEN_STRIP, true, null);
	private static final BiomeGround FLOOR = new BiomeGround(Site.VALLEY_FLOOR, true, null);

	@Test
	void twoMatchingAxisNeighboursSufficeIncludingAtABend() {
		for (int mask = 0; mask < 16; mask++) {
			int bits = mask;
			var kept = BiomePatches.vote(STRIP, -32, 16, (x, z) -> {
				assertEquals(4, Math.abs(x + 32) + Math.abs(z - 16));
				int bit = x < -32 ? 1 : x > -32 ? 2 : z < 16 ? 4 : 8;
				return (bits & bit) != 0 ? STRIP : FLOOR;
			});
			assertSame(Integer.bitCount(mask) >= 2 ? STRIP : NO, kept);
		}
	}

	@Test
	void aFiveQuartBankIsTooShortAndSixKeepsItsNarrowTips() {
		for (int length : new int[] {5, 6}) {
			var grid = new BiomePatches(16);
			for (int z = 3; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					boolean bank = z < 6 && x >= 2 && x < 2 + length;
					grid.set(x, z, (byte) (bank ? Site.GREEN_STRIP : Site.NONE).ordinal());
				}
			}
			grid.finish();
			for (int x = 2; x < 2 + length; x++) {
				assertSame(length == 6 ? Site.GREEN_STRIP : Site.NONE, grid.site(x, 3));
			}
			assertSame(Site.NONE, grid.site(2, 5));
			assertSame(length == 6 ? Site.GREEN_STRIP : Site.NONE, grid.site(4, 5));
			assertEquals(grid.site(3, 3).ordinal(), grid.chunk(0, 0) >>> 30);
		}
	}

	@Test
	void aNarrowRunMustAlsoCoverSixteenQuarts() {
		var grid = new BiomePatches(24);
		for (int z = 2; z < 24; z++) {
			for (int x = 0; x < 24; x++) {
				boolean strip = x >= 2 && x < 9 && z < 4;
				grid.set(x, z, (byte) (strip ? Site.GREEN_STRIP : Site.NONE).ordinal());
			}
		}
		grid.finish();
		assertSame(Site.NONE, grid.site(5, 2));
	}

	@Test
	void aShoulderCannotBorrowItsAreaFromTheMarginButAShoreCanContinue() {
		for (boolean shore : new boolean[] {false, true}) {
			var grid = new BiomePatches(32);
			for (int z = 0; z < 32; z++) {
				if (shore && z == 10) continue;
				for (int x = 0; x < 32; x++) {
					boolean bank = x < 11 && z >= 11 && z < 15;
					grid.set(x, z, (byte) (bank ? Site.GREEN_STRIP : Site.NONE).ordinal());
				}
			}
			grid.finish(8);
			assertSame(shore ? Site.GREEN_STRIP : Site.NONE, grid.site(8, 11));
		}
	}

	@Test
	void aBendLeavesRoomForDryGroundItWouldOtherwiseCutOff() {
		var grid = new BiomePatches(24);
		for (int z = 0; z < 24; z++) {
			for (int x = 0; x < 24; x++) {
				boolean strip = x >= 2 && x <= 22 && z >= 6 && z <= 8 && !(x == 10 && z == 7);
				grid.set(x, z, (byte) (strip ? Site.GREEN_STRIP : Site.NONE).ordinal());
			}
		}
		grid.finish();
		assertSame(Site.NONE, grid.site(10, 7));
		assertSame(Site.NONE, grid.site(10, 8));
		assertSame(Site.GREEN_STRIP, grid.site(16, 7));
	}

	@Test
	void diagonalSupportAndOneOtherBankDoNotCount() {
		assertSame(NO, BiomePatches.vote(STRIP, 0, 0, (x, z) -> x != 0 && z != 0 || x == 4 ? STRIP : NO));
		assertSame(NO, BiomePatches.vote(NO, 0, 0, (x, z) -> STRIP));
	}

	private static BiomeGround border(int centreX, float erosion) {
		var point = Climate.target(0, 0.4F, 0.5F, erosion, 0, 0);
		return new BiomeGround(Site.NONE, true, new BiomeGround.Neighbour(point, .6F, .2F, .4F, centreX, 16));
	}

	@Test
	void bordersRequireTheSameReceivingCentreButLocalErosionCanDiffer() {
		var centre = border(100, .1F);
		var same = border(100, .3F);
		var other = border(200, .1F);
		assertSame(NO, BiomePatches.vote(centre, 0, 0, (x, z) -> x == 4 ? same : other));
		assertSame(centre, BiomePatches.vote(centre, 0, 0, (x, z) -> x == 0 ? same : other));
	}

	@Test
	void theFillReadsAcrossChunksButNeverWrapsAtTheTileEdge() {
		Size size = Size.blocks(1, 0);
		Cell[] cells = new Cell[size.arraySize()];
		Arrays.setAll(cells, i -> new Cell());
		try (Tile tile = new Tile(-1, 0, 1, 0, size, Size.chunks(1, 0), new SimpleResource<>(cells, c -> {}),
				new SimpleResource<>(new Tile.Chunk[4], c -> {}))) {
			for (int z = 0; z < 32; z += 4) for (int x = -32; x < 0; x += 4) {
				Cell cell = tile.lookup(x, z);
				cell.terrain = TerrainType.HILLS;
				cell.height = .5F;
				cell.erosion = .2F;
				cell.continentEdge = .7F;
				cell.moisture = .5F;
				if (x <= -8) cell.fluvialLandform = FluvialLandform.FLOODPLAIN;
			}
			var grid = BiomePatches.prepare(tile, BiomeSiteTest.MAP, null);
			tile.setSites(grid);
			assertEquals(grid.site(4, 4).ordinal(), tile.getChunkReader(-1, 1).site(-16, 16));
			assertSame(Site.VALLEY_FLOOR, grid.site(3, 4));
			assertSame(Site.VALLEY_FLOOR, grid.site(4, 4));
			assertSame(Site.NONE, grid.site(7, 4));
			assertEquals(-32, tile.getChunkReader(-2, 0).getBlockX());
		}
	}
}
