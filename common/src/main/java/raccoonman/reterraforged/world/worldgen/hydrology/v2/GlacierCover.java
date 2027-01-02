package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce.*;

/** Dress one completed tongue. The firn line divides area, so a wide high basin
 * and a narrow steep one need not have the same line even at the same latitude. */
final class GlacierCover {
    private GlacierCover() {}

    static int dress(GlacierPlan.Valley valley, int seed, long[] ice, byte[] shade, SolveControl control) {
        int w = (valley.width() - 1) * valley.step();
        int h = (valley.height() - 1) * valley.step();
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE, count = 0;
        for (int j = 0; j < h; j++) {
            control.check();
            for (int i = w * j; i < w * (j + 1); i++) {
                if (ice[i] == 0) continue;
                int y = roof(ice[i]);
                int north = j >= 16 ? elevation(ice[i - 16 * w], y) : y;
                int south = j + 16 < h ? elevation(ice[i + 16 * w], y) : y;
                double sun = (north - south) / 16.0;
                double wind = ShoreCurve.noise(seed + 112, valley.x() + i % w, valley.z() + j, 195);
                shade[i] = (byte) Math.round(37 * sun / Math.sqrt(1 + sun * sun) + 13 * wind);
                min = Math.min(min, y - shade[i]);
                max = Math.max(max, y - shade[i]);
                count++;
            }
        }
        if (count == 0) return 0;
        int[] levels = new int[max - min + 1];
        for (int i = 0; i < ice.length; i++) {
            if (ice[i] != 0) levels[roof(ice[i]) - shade[i] - min]++;
        }
        int line = min;
        int needed = Math.ceilDiv(2 * count, 5);
        while (needed > levels[line - min]) {
            needed -= levels[line - min];
            ++line;
        }

        int[] axis = valley.axis();
        int last = axis[axis.length - 1];
        double dx = valley.worldX(last) - valley.worldX(axis[0]);
        double dz = valley.worldZ(last) - valley.worldZ(axis[0]);
        double length = Math.hypot(dx, dz);
        double east = dx / length, south = dz / length;
        for (int j = 0; j < h; j++) {
            control.check();
            for (int i = w * j; i < w * (j + 1); i++) {
                long col = ice[i];
                if (col == 0 || has(col, DEBRIS)) continue;
                int px = valley.x() + i % w, pz = valley.z() + j;
                int snow = roof(col) - shade[i] - line;
                int cover;
                if (has(col, BRIDGE)) cover = SNOW;
                else if (has(col, CRACK)) cover = BLUE;
                else if (snow > 34) cover = SNOW;
                else cover = exposed(seed, ice, i, w, Math.min(3, valley.step()), px, pz, east, south, snow);
                ice[i] = pack(rock(col), base(col), roof(col), cover, flags(col));
            }
        }
        return line;
    }

    private static int elevation(long col, int y) {
        return col == 0 ? y : roof(col);
    }

    private static int exposed(int seed, long[] ice, int i, int w, int d, int x, int z,
                               double east, double south, int snow) {
        // Drift across the prevailing wind, continuous through a fork and around a rock rib.
        double along = x * east + z * south;
        double across = z * east - x * south;
        double bend = ShoreCurve.noise(seed + 114, x, z, 98);
        double drift = ShoreCurve.noise(seed + 113, along, 9 * across + 1.5 * along + 71 * bend, 79);
        double fine = ShoreCurve.noise(seed + 111, x, z, 8);
        if (snow > 27 * drift + 7 * fine) return SNOW;

        // Only the lip of a break exposes fresh blue ice. A uniform steep slab is still packed.
        int y = roof(ice[i]);
        int lip = Math.min(y - rock(ice[i]), 12);
        int e = elevation(ice[i + d], y - lip), west = elevation(ice[i - d], y - lip);
        int s = elevation(ice[i + w * d], y - lip), n = elevation(ice[i - w * d], y - lip);
        if (4 * y - e - west - n - s > 6 + 4 * fine) return BLUE;
        double cold = ShoreCurve.fade(-83 - snow, 98);
        return 0.6 * drift + 0.41 * fine + 0.27 * bend > 0.11 + cold * 0.84 ? GRIT : PACKED;
    }
}
