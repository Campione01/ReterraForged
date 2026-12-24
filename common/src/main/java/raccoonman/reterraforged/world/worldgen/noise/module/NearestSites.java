package raccoonman.reterraforged.world.worldgen.noise.module;

import java.util.Arrays;

/**
 * The nearest of the nine sites around the unit cell of a lane, searched for all lanes of a cell together. The caller
 * places the sites of one cell in rows from the north west, measures them and asks for the winners before the next cell.
 */
public final class NearestSites {
    private static final int SITES = 9;

    private final LaneCells cells;
    private final float[] first, second;
    private final float[] siteX = new float[SITES], siteZ = new float[SITES];
    private boolean natural;

    /** The two arrays receive the lowest and second lowest distance of every lane, in group order. */
    public NearestSites(int capacity, float[] first, float[] second) {
        cells = new LaneCells(capacity);
        this.first = first;
        this.second = second;
    }

    /** False when a lane is not finite, too far out, or when the lanes spread over too many cells to group them. */
    public boolean group(float[] x, float[] z, int n) {
        if (!cells.group(x, z, n)) return false;
        Arrays.fill(first, 0, n, Float.MAX_VALUE);
        Arrays.fill(second, 0, n, Float.MAX_VALUE);
        return true;
    }

    public LaneCells cells() { return cells; }

    /** The cell of a site, relative to the cell of the lanes. */
    public static int column(int site) { return site % 3 - 1; }
    public static int row(int site) { return site / 3 - 1; }

    public void place(int site, float x, float z) {
        siteX[site] = x;
        siteZ[site] = z;
    }

    public float siteX(int site) { return siteX[site]; }
    public float siteZ(int site) { return siteZ[site]; }

    /** The two lowest distances of the lane at a place in group order, after its group was measured. */
    public float lowest(int place) { return first[place]; }
    public float second(int place) { return second[place]; }

    /** Measures by DistanceFunction.NATURAL or, without natural, by the squared distance. */
    public void measure(int group, boolean natural) {
        this.natural = natural;
        int from = cells.from(group), to = cells.to(group);
        for (int i = 0; i < SITES; i++) {
            if (natural) LaneMath.nearestNatural(cells.x, cells.z, from, to, siteX[i], siteZ[i], first, second);
            else LaneMath.nearest(cells.x, cells.z, from, to, siteX[i], siteZ[i], first, second);
        }
    }

    /** The first site at the lowest distance. The winner of the lane before is a good guess, -1 stands for none. */
    public int winner(int place, int guess) {
        float lowest = first[place];
        if (guess >= 0 && lowest != second[place] && distance(guess, place) == lowest) return guess;
        for (int i = 0; i < SITES; i++) if (distance(i, place) == lowest) return i;
        throw new IllegalStateException("no site at distance " + lowest);
    }

    private float distance(int site, int place) {
        float dx = siteX[site] - cells.x[place], dz = siteZ[site] - cells.z[place];
        return natural ? Math.abs(dx) + Math.abs(dz) + (dx * dx + dz * dz) : dx * dx + dz * dz;
    }
}
