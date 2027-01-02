package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;

/** Short dry gaps between a raised lake shore and the rock behind it. */
final class LakeSlots {
    private static final int MAX_GAP = 4;

    private LakeSlots() {}

    static void close(IntArrayList lips, Cell[] cells, int size, int x0, int z0, int units, SideSteps steps) {
        IntArrayList lifts = new IntArrayList();
        BitSet own = new BitSet(cells.length);
        for (int i = 0; i < lips.size(); i++) own.set(lips.getInt(i));
        for (int i = 0; i < lips.size(); i++) {
            int p = lips.getInt(i);
            if (cells[p].fluvialLandform != FluvialLandform.BANK) continue;
            int rim = top(cells[p], units);
            int x = p % size, z = p / size;
            slot(cells, own, p, -1, x, size, units, rim, lifts);
            slot(cells, own, p, 1, size - 1 - x, size, units, rim, lifts);
            slot(cells, own, p, -size, z, size, units, rim, lifts);
            slot(cells, own, p, size, size - 1 - z, size, units, rim, lifts);
        }
        // A lift must never become the opposite wall of the next gap.
        int changed = 0;
        for (int i = 0; i < lifts.size(); i += 2) {
            int p = lifts.getInt(i);
            int x = x0 + p % size, z = z0 + p / size;
            int below = (int) (3 * ValueNoise.at(7859, (x + z * 0.5) / 4, (z - x * 0.5) / 4));
            float target = (lifts.getInt(i + 1) - below + 0.5F) / units;
            if (target <= cells[p].height) continue;
            cells[p].height = target;
            lifts.set(changed++, p);
        }
        // All lifts now stand. The earlier west-face screen could not see these
        // changes, so visit their four neighbours directly, including the east one.
        for (int i = 0; i < changed; i++) {
            int p = lifts.getInt(i);
            if (p % size > 1) shaft(steps, cells, own, p - 1, size);
            if (p % size < size - 2) shaft(steps, cells, own, p + 1, size);
            if (p >= 2 * size) shaft(steps, cells, own, p - size, size);
            if (p < (size - 2) * size) shaft(steps, cells, own, p + size, size);
        }
    }

    private static void shaft(SideSteps steps, Cell[] cells, BitSet own, int p, int size) {
        if (!foot(cells, own, p) && protectedGround(cells[p]) || river(cells[p - 1]) || river(cells[p + 1])
                || river(cells[p - size]) || river(cells[p + size])) return;
        steps.fillShaft(p);
    }

    /** Ground that the lake's own bank runs out over. However little it has been raised, it is no rim but the floor of the gap. */
    private static boolean foot(Cell[] cells, BitSet own, int p) {
        Cell c = cells[p];
        return own.get(p) && c.fluvialLandform == FluvialLandform.BANK && c.fluvialBlock == null && !river(c);
    }

    private static boolean protectedGround(Cell c) {
        return c.fluvialLandform == FluvialLandform.BANK || c.fluvialLandform == FluvialLandform.SEA
            || c.fluvialLandform == FluvialLandform.DELTA
            || c.fluvialLandform == FluvialLandform.GLACIER || FluvialLandform.holdsWater(c.fluvialLandform)
            || c.fluvialBlock != null || river(c);
    }

    private static void slot(Cell[] cells, BitSet own, int p, int step, int room, int size, int units, int rim, IntArrayList lifts) {
        int across = Math.abs(step) == 1 ? size : 1;
        if (across == 1 && (p % size == 0 || p % size == size - 1)
                || across == size && (p < size || p >= size * (size - 1))) return;
        for (int i = 1; i <= Math.min(MAX_GAP + 1, room); i++) {
            int q = p + i * step;
            Cell c = cells[q];
            boolean foot = foot(cells, own, q);
            if (!foot && protectedGround(c)) return;
            if (top(c, units) >= rim) {
                for (int k = p + step; k != q; k += step) {
                    if (top(cells[k], units) < rim - 2) {
                        lifts.add(k);
                        lifts.add(rim);
                    }
                }
                return;
            }
            if (river(cells[q - across]) || river(cells[q + across])) return;
            // The low bank of another lake stands at that lake's water.
            if (foot && (FluvialLandform.holdsWater(cells[q - across].fluvialLandform)
                    || FluvialLandform.holdsWater(cells[q + across].fluvialLandform))) return;
        }
    }

    private static int top(Cell c, int units) {
        return (int) (c.height * units);
    }

    private static boolean river(Cell c) {
        return c.fluvialRill != null || c.fluvialLandform == FluvialLandform.CHANNEL || c.fluvialGorgeWall
            || FluvialLandform.isRill(c.fluvialLandform) || (c.fluvialFlags & Cell.CREEK_SIDE) != 0;
    }
}
