package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;

/** Check only proposed turf against the completed water mask, while the tile still has its padding. */
public final class DesertBank {
	private final BitSet turf = new BitSet();

	public void add(int index) {
		this.turf.set(index);
	}

	public void finish(Cell[] cells, int side) {
		for (int i = this.turf.nextSetBit(0); i >= 0; i = this.turf.nextSetBit(i + 1)) {
			Cell cell = cells[i];
			int x = i % side, z = i / side;
			int angle = Math.abs((cell.fluvialReach & RiverDeposit.AXIS) - 4);
			if (angle <= 2 && attached(cells, i, 1, x, side) || angle >= 2 && attached(cells, i, side, z, side)) {
				if (x == 0 || x + 1 == side || z == 0 || z + 1 == side || !this.turf.get(i - 1)
						|| !this.turf.get(i + 1) || !this.turf.get(i - side) || !this.turf.get(i + side)) {
					cell.fluvialGrowth |= RiverGrowth.TURF_EDGE;
				}
			} else {
				cell.fluvialReach &= ~RiverDeposit.SWAMP;
				cell.fluvialGrowth = 0;
			}
		}
	}

	// Six blocks along the normal span at most nine on the nearer grid axis.
	private boolean attached(Cell[] cells, int i, int step, int axis, int side) {
		int a = 0, b = 0;
		while (a < 8 && a < axis && this.turf.get(i - (a + 1) * step)) a++;
		while (b < 8 && axis + b + 1 < side && this.turf.get(i + (b + 1) * step)) b++;
		if (a + b < 2) return false;
		return a < axis && wet(cells[i - (a + 1) * step])
			|| axis + b + 1 < side && wet(cells[i + (b + 1) * step]);
	}

	private static boolean wet(Cell c) {
		return c.fluvialLandform == FluvialLandform.CHANNEL && c.fluvialWaterLevel > c.height;
	}
}
