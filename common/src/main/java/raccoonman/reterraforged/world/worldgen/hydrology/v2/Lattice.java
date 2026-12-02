package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Regular square lattice, row-major ({@code i = z * width + x}), with the eight neighbour directions in
 * counter-clockwise order so that {@code (k + 1) & 7} and {@code (k + 7) & 7} are the directions 45 degrees either side of k.
 */
public final class Lattice {
    public static final int[] DX = { 1, 1, 0, -1, -1, -1, 0, 1 };
    public static final int[] DZ = { 0, 1, 1, 1, 0, -1, -1, -1 };

    public final int width;
    public final int height;
    public final int size;
    /** Node spacing in blocks. */
    public final double spacing;
    /** Index delta per direction. */
    public final int[] offset = new int[8];
    /** Link length per direction in blocks. */
    public final double[] distance = new double[8];
    /** Reciprocal link length per direction. */
    public final double[] inverseDistance = new double[8];

    public Lattice(int width, int height, double spacing) {
        if (width < 3 || height < 3) throw new IllegalArgumentException("lattice too small");
        this.width = width;
        this.height = height;
        this.size = Math.multiplyExact(width, height);
        this.spacing = spacing;
        double diagonal = spacing * Math.sqrt(2.0);
        for (int k = 0; k < 8; k++) {
            offset[k] = DZ[k] * width + DX[k];
            distance[k] = (k & 1) == 0 ? spacing : diagonal;
            inverseDistance[k] = 1.0 / distance[k];
        }
    }

    public boolean onBorder(int i) {
        int x = i % width;
        int z = i / width;
        return x == 0 || z == 0 || x == width - 1 || z == height - 1;
    }

    public double cellArea() {
        return spacing * spacing;
    }
}
