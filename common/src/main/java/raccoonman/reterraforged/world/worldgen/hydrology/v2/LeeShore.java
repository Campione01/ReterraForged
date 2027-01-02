package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The side of a bar that lies away from the main current. The current cuts the other one even. In the slack water behind the bar its
 * sand settles in tongues of unlike length, with bays between them. The coarse head has none, and towards the tip they run out.
 */
final class LeeShore {
    /** Share of the beam that the deepest bay takes: on a fresh bar, on one that has lain for years, and between the roots of trees. */
    static final double FRESH = 0.22, MATURE = 0.40, WOODED = 0.30;
    /** Shortest half of a bay in blocks. The rows of the table stand four blocks apart. */
    private static final double LEAST_HALF = 6;
    /** Share of the length over which the bays run out before the tip. */
    private static final double TIP = 0.25;

    private LeeShore() {}

    /**
     * Blocks by which every row of a bar gives way on its lee side, never negative. Depends on its arguments alone.
     *
     * @param from its widest row, behind which the sand begins
     * @param beam its widest place in blocks
     */
    static double[] bays(int seed, int key, int rows, int from, double beam, double share) {
        double[] bays = new double[rows];
        double length = (rows - 1) * (double) RiverTable.ROW_BLOCKS;
        double at = from * (double) RiverTable.ROW_BLOCKS + 0.6 * beam * draw(seed, key, 0);
        for (int n = 1; at < length; n += 4) {
            double above = Math.max(LEAST_HALF, beam * (0.25 + 0.45 * draw(seed, key, n)));
            double below = Math.max(LEAST_HALF, beam * (0.35 + 0.75 * draw(seed, key, n + 1)));
            double centre = at + above;
            double deep = beam * share * (0.3 + 0.7 * draw(seed, key, n + 2)) * Planform.smooth((length - centre) / (TIP * length));
            for (int row = from; row < rows; row++) {
                double x = row * (double) RiverTable.ROW_BLOCKS - centre;
                bays[row] = Math.max(bays[row], deep * Planform.smooth(1 - Math.abs(x) / (x < 0 ? above : below)));
            }
            double run = draw(seed, key, n + 3);
            at = centre + below + beam * (0.2 + 1.8 * run * run);
        }
        return bays;
    }

    private static double draw(int seed, int key, int n) {
        return ValueNoise.at(seed + 137, key, n);
    }
}
