package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SandBand;

class BeachPatchTest {
	@Test
	void aSingleRowAboveALakeKeepsItsSoilBesideALevelBeach() {
		var levels = new Levels(256, 63);
		var cells = new Cell[16 * 16];
		Arrays.setAll(cells, i -> new Cell());
		var patch = new BeachPatch();
		for (int x = 2; x < 14; x++) {
			var water = cells[x];
			water.fluvialLandform = FluvialLandform.LAKE;
			water.fluvialWaterLevel = levels.scale(81);
			water.height = levels.scale(78);
			for (int z = 1; z <= (x < 7 ? 2 : 1); z++) {
				int i = z * 16 + x;
				var land = cells[i];
				land.fluvialFlags = Cell.RIVER_SURFACE;
				land.fluvialReach = RiverDeposit.shore(0, ColumnClass.GRAIN_GRAVEL_SAND);
				land.height = levels.scale(x < 8 ? 81 : 82);
				if (RiverCover.needsPatch(land)) patch.add(i);
			}
		}
		patch.finish(cells, 16, levels);
		for (int x = 2; x < 14; x++) {
			assertEquals(x < 7 ? RiverCover.Bank.OTHER : RiverCover.Bank.SOIL, RiverCover.bank(cells[16 + x]));
		}
	}

	@Test
	void onlyConnectedPatchesAtTheWettedEdgeKeepTheirSand() {
		var levels = new Levels(256, 63);
		int side = 16;
		var cells = new Cell[side * side];
		Arrays.setAll(cells, i -> new Cell());
		var patch = new BeachPatch();
		for (int z = 0; z < side; z++) {
			Cell wet = cells[z * side + 1];
			wet.height = levels.scale(85);
			wet.fluvialWaterLevel = levels.scale(90);
			wet.fluvialLandform = FluvialLandform.CHANNEL;
		}
		record Strip(int z, int first, int width, int height, boolean kept) {}
		var strips = new Strip[]{
			new Strip(0, 2, 6, 90, true), new Strip(3, 2, 6, 89, true),
			new Strip(6, 2, 6, 91, false), new Strip(9, 3, 6, 90, false), new Strip(12, 2, 1, 90, false)
		};
		for (var strip : strips) {
			for (int z = strip.z; z < strip.z + 2; z++) {
				for (int x = strip.first; x < strip.first + strip.width; x++) {
					Cell c = cells[z * side + x];
					c.height = levels.scale(strip.height);
					WetBed.apply(c, (long) SandBand.BEACH << 32, false);
					patch.add(z * side + x);
				}
			}
		}
		byte beach = cells[2].fluvialFlags;
		var soil = new Cell();
		WetBed.keepSoil(soil);
		patch.finish(cells, side, levels);
		for (var strip : strips) {
			assertEquals(strip.kept ? beach : soil.fluvialFlags,
				cells[strip.z * side + strip.first + strip.width - 1].fluvialFlags);
		}
	}
}
