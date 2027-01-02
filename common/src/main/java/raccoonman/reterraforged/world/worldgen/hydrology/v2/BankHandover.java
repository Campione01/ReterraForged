package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable.BANK_AS_GROUND;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable.FINE_BLOCKS;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable.SHORT_BANK;

/** Cut the end of a high bank into unequal steps, before the rows leave the solve. */
final class BankHandover {
    private BankHandover() {}

    // A cut always leaves its low anchor (0, 8 or SHORT_BANK) on the same
    // side of this stream. A uniform side can instead be neutral freeboard.
    static byte[] rims(byte[] tops, int[] start) {
        byte[] rims = tops;
        for (int s = 0; s + 1 < start.length; s++) {
            int first = start[s], end = start[s + 1];
            int next = first + 1;
            while (next < end && tops[next] == tops[first]) next++;
            if (next >= end) continue;
            for (int i = first; i < end; i++) {
                int top = tops[i] & 255;
                if (top > 8 && top < SHORT_BANK) {
                    if (rims == tops) rims = tops.clone();
                    rims[i] = (byte) BANK_AS_GROUND;
                }
            }
        }
        return rims;
    }

    static void write(StoredForm form, float[] base, int seed, BlockCompositionAssembly.Lease lease) {
        ChannelVectors v = form.vectors;
        RiverTable table = v.table;
        for (int s = 0; s < v.streamCount; s++) {
            if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) continue;
            int first = table.start[s], end = table.start[s + 1];
            int head = v.start[s], last = v.start[s + 1] - 1;
            if (end - first < 2 || last <= head) continue;
            int key = seed * 977 + Math.round(v.x[head]) * 73856093 + Math.round(v.z[head]) * 19349663;
            int q = head;
            double from = 0;
            for (int i = first + 1; i < end; i++) {
                int left = change(table.bankLeft, i), right = change(table.bankRight, i);
                if ((left | right) == 0) continue;
                double at = (i - first - 0.5) * RiverTable.ROW_BLOCKS;
                double dx, dz, length;
                while (true) {
                    dx = (double) v.x[q + 1] - v.x[q];
                    dz = (double) v.z[q + 1] - v.z[q];
                    length = Math.sqrt(dx * dx + dz * dz);
                    if (from + length >= at || q + 1 == last) break;
                    from += length;
                    q++;
                }
                if (length == 0) continue;
                double t = Math.min(1, (at - from) / length);
                double x = v.x[q] + t * dx, z = v.z[q] + t * dz;
                double level = v.water[q] + t * ((double) v.water[q + 1] - v.water[q]);
                double scale = (0.5 * RiverSection.width(v, q, t) + 4) / length;
                if (left != 0) cut(table, first, end, i, left, false, key, rise(form, base, x + dz * scale, z - dx * scale, level), lease);
                if (right != 0) cut(table, first, end, i, right, true, key, rise(form, base, x - dz * scale, z + dx * scale, level), lease);
            }
        }
    }

    private static int change(byte[] side, int i) {
        int a = side[i - 1] & 255, b = side[i] & 255;
        if (a == b) return 0;
        if (b == BANK_AS_GROUND) return 1;
        return a == BANK_AS_GROUND ? -1 : 0;
    }

    private static void cut(RiverTable table, int first, int end, int i, int direction, boolean right, int seed,
                            double rise, BlockCompositionAssembly.Lease lease) {
        byte[] side = right ? table.bankRight : table.bankLeft;
        byte[] tops = right ? table.rightTop() : table.leftTop();
        if (tops == side) {
            long bytes = AdaptiveLeaves.arrayBytes(side.length);
            lease.reserveRequired(RiverTable.PART, bytes);
            tops = side.clone();
            lease.allocated(RiverTable.PART, bytes);
            var column = right ? RiverTable.Column.BANK_RIGHT : RiverTable.Column.BANK_LEFT;
            table.columns()[column.ordinal()] = tops;
        }
        int place = i - first;
        boolean leading = right == (ValueNoise.corner(seed, place, 1) < 0.5);
        int length = ValueNoise.corner(seed, place, 2) < 0.5 ? 3 : 4;
        int shift = 0;
        if (leading) {
            int extra = length == 3 && ValueNoise.corner(seed, place, 3) < 0.5 ? 2 : 1;
            length += extra;
            shift = 1 + (int) (ValueNoise.corner(seed, place, 4) * (3 - extra));
        }
        int low = direction > 0 ? i - 1 : i;
        int toe = RiverTable.bank(side, low, 8);
        int ledge = 1 + (int) (ValueNoise.corner(seed, place, right ? 5 : 6) * (length - 1));
        // Work inward from the unchanged rim. A short wall between two pools
        // takes the lower of their ceilings, independent of visit order.
        for (int d = 1; d < shift + length; d++) {
            int row = low + direction * d;
            if (row < first || row >= end || (side[row] & 255) != BANK_AS_GROUND) break;
            int step = Math.max(0, d - shift);
            double fraction = (step - (step >= ledge ? 0.65 : 0)) / (length - 0.65);
            int height = Math.clamp(Math.round(toe + (rise / FINE_BLOCKS - toe) * fraction), 9, SHORT_BANK - 1);
            tops[row] = (byte) Math.min(tops[row] & 255, height);
        }
    }

    // Sample the hillside behind the bank. This sets the scale only. The
    // dry section still intersects the profile with the actual column.
    private static double rise(StoredForm form, float[] base, double x, double z, double water) {
        var h = form.header;
        int i = Math.clamp(Math.round((x - h.originX) / h.spacing), 0, h.width - 1);
        int j = Math.clamp(Math.round((z - h.originZ) / h.spacing), 0, h.height - 1);
        var tile = form.tiles[j / StoredForm.TILE * h.tilesX + i / StoredForm.TILE];
        int k = (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO;
        if (tile == null || tile.zFinal == null && base == null) return 16;
        double ground = tile.zFinal == null ? base[j * h.width + i] + tile.dz[k] * StoredForm.DZ_QUANTUM
            : tile.zFinal[k] * StoredForm.Z_QUANTUM;
        return Math.clamp(ground - water, 5, (SHORT_BANK - 1) * FINE_BLOCKS);
    }
}
