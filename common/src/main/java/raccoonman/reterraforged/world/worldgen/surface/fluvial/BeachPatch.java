package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;

/** Only level patches connected to the wetted edge can replace the bank's soil. */
public final class BeachPatch {
	private final BitSet proposed = new BitSet();

	public void add(int index) {
		this.proposed.set(index);
	}

	public void finish(Cell[] cells, int side, Levels levels) {
		// Overlapping 2x2 squares give every surviving block two neighbours, including the ends.
		var remaining = new BitSet();
		int[] queue = new int[this.proposed.cardinality()];
		int end = 0;
		for (int p = this.proposed.nextSetBit(0); p >= 0; p = this.proposed.nextSetBit(p + 1)) {
			if (p % side == side - 1 || !this.proposed.get(p + 1)
					|| !this.proposed.get(p + side) || !this.proposed.get(p + side + 1)) continue;
			int y = level(cells[p], levels);
			if (y == Integer.MIN_VALUE || level(cells[p + 1], levels) != y
					|| level(cells[p + side], levels) != y || level(cells[p + side + 1], levels) != y) continue;
			if (touches(cells, p, side, y, levels)) queue[end++] = p;
			else remaining.set(p);
		}
		// The twelve-block beach and its contact test fit within even a one-chunk margin.
		int next = 0;
		for (int step = 0; step < 12 && next < end; step++) {
			int stop = end;
			while (next < stop) {
				int p = queue[next++];
				if (levels.beachTurf && RiverDeposit.guest(cells[p].fluvialReach)) {
					behind(cells, p, side, 1, p % side);
					behind(cells, p, 1, side, p / side);
				}
				this.proposed.clear(p, p + 2);
				this.proposed.clear(p + side, p + side + 2);
				if (step == 11) continue;
				for (int dz = -side; dz <= side; dz += side) {
					for (int q = p + dz - 1; q <= p + dz + 1; q++) {
						if (q < 0 || !remaining.get(q)) continue;
						// The last column is never a square origin, so an offset cannot wrap a row.
						remaining.clear(q);
						queue[end++] = q;
					}
				}
			}
		}
		for (int p = this.proposed.nextSetBit(0); p >= 0; p = this.proposed.nextSetBit(p + 1)) WetBed.keepSoil(cells[p]);
	}

	// Only accepted 2x2 squares can leave a grass line between their sand and the six-block flood limit.
	private static void behind(Cell[] cells, int p, int along, int across, int coordinate) {
		int side = Math.max(along, across);
		if (coordinate >= 3) {
			strip(cells, p, -across);
			strip(cells, p + along, -across);
		}
		if (coordinate + 4 < side) {
			strip(cells, p + across, across);
			strip(cells, p + across + along, across);
		}
	}

	private static void strip(Cell[] cells, int edge, int step) {
		Cell first = cells[edge + step];
		if (!soil(first, ColumnClass.BAND_FLOODED)) return;
		int angle = Math.abs((first.fluvialReach & RiverDeposit.AXIS) - 4);
		if (Math.abs(step) == 1 ? angle > 2 : angle < 2) return;
		Cell second = cells[edge + step * 2];
		if (soil(second, ColumnClass.BAND_FLOODED)) {
			if (!soil(cells[edge + step * 3], ColumnClass.BAND_BANK)) return;
			WetBed.localSoil(second);
		} else if (!soil(second, ColumnClass.BAND_BANK)) return;
		WetBed.localSoil(first);
	}

	private static boolean soil(Cell c, int band) {
		return ColumnClass.band(c.fluvialClass) == band && RiverDeposit.guest(c.fluvialReach)
			&& RiverCover.bank(c) == RiverCover.Bank.SOIL;
	}

	private static int level(Cell c, Levels levels) {
		if (c.fluvialRill != null || (c.fluvialFlags & Cell.BLUFF) != 0 || RiverCover.wet(c)) return Integer.MIN_VALUE;
		return WaterSurfaceResolver.floorY(c, levels);
	}

	private static boolean touches(Cell[] cells, int p, int side, int y, Levels levels) {
		int x = p % side;
		return x > 0 && (wet(cells[p - 1], y, levels) || wet(cells[p + side - 1], y, levels))
			|| x + 2 < side && (wet(cells[p + 2], y, levels) || wet(cells[p + side + 2], y, levels))
			|| p >= side && (wet(cells[p - side], y, levels) || wet(cells[p - side + 1], y, levels))
			|| p + 2 * side < side * side && (wet(cells[p + 2 * side], y, levels) || wet(cells[p + 2 * side + 1], y, levels));
	}

	private static boolean wet(Cell c, int y, Levels levels) {
		if (c.fluvialLandform != FluvialLandform.CHANNEL && c.fluvialLandform != FluvialLandform.LAKE) return false;
		int water = WaterSurfaceResolver.surfaceY(c, levels);
		return water == y || water == y + 1;
	}
}
