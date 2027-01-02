package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Reads of the 4 x 4 nodes that support one block column. {@code firstRow} and {@code first} are the index of the first node. */
final class RasterStencil {
    private RasterStencil() {}

    static void measureDeposit(StoredForm.Tile t, int latticeWidth, int firstRow, int iu, int iv, double support, BlockSample out) {
        double largest = 0;
        for (int b = 0; b < 4; b++) {
            int row = firstRow + b * StoredForm.EDGE;
            for (int a = 0; a < 4; a++) {
                double contribution = out.wu[a] * out.wv[b] * t.landLaid[row + a] * support;
                out.laidThickness += contribution;
                if (contribution > largest) {
                    largest = contribution;
                    out.depositSource = (long) (iv - 1 + b) * latticeWidth + iu - 1 + a;
                }
            }
        }
    }

    // Neighbouring blocks can share all sixteen immutable nodes even when their weights differ.
    static int footprintFlags(byte[] flags, int first, BlockSample scratch) {
        if (scratch.flagSource != flags || scratch.flagFirst != first) {
            scratch.flagUnion = footprintFlags(flags, first);
            scratch.flagFirst = first;
            scratch.flagSource = flags;
        }
        return scratch.flagUnion;
    }

    static int footprintFlags(byte[] flags, int first) {
        int union = 0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            union |= flags[row] | flags[row + 1] | flags[row + 2] | flags[row + 3];
        }
        return union;
    }

    // Preserve the two distinct left folds, including their positive-zero seeds.
    static double interpolate(short[] data, int first, double[] x, double[] z) {
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            double value = 0.0;
            value += x[0] * data[row];
            value += x[1] * data[row + 1];
            value += x[2] * data[row + 2];
            value += x[3] * data[row + 3];
            sum += z[b] * value;
        }
        return sum;
    }

    static double interpolate(float[] data, int first, double[] x, double[] z) {
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            double value = 0.0;
            for (int a = 0; a < 4; a++) value += x[a] * data[row + a];
            sum += z[b] * value;
        }
        return sum;
    }

    /** B(dz) with the belt's correction (null: none), without the ocean nodes when {@code landOnly}; in dz quanta. */
    static double correctedRise(StoredForm.Tile t, short[] belt, boolean landOnly, int first, double[] x, double[] z) {
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            double value = 0.0;
            for (int a = 0; a < 4; a++) {
                int e = row + a;
                if (!landOnly || (t.flags[e] & StoredForm.OCEAN) == 0) value += x[a] * (t.dz[e] + (belt == null ? 0 : belt[e]));
            }
            sum += z[b] * value;
        }
        return sum;
    }

    /** What the ocean nodes alone add to B(dz), in dz quanta. */
    static double shoal(StoredForm.Tile t, int first, double[] x, double[] z) {
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            for (int a = 0; a < 4; a++) if ((t.flags[row + a] & StoredForm.OCEAN) != 0) sum += z[b] * x[a] * t.dz[row + a];
        }
        return sum;
    }

    /**
     * Blocks by which the stored change raises (or lowers) the ground of a column over its base: B(dz) in quanta and the share
     * from {@link #support}. The world and the drainage certification both take it from here, so they see the same ground.
     */
    static double change(double dzQuanta, double support) {
        return dzQuanta * StoredForm.DZ_QUANTUM * support;
    }

    /** Share of the stored change that a column takes, 0 .. 1. The offsets lead from its nearest node, in node spacings. */
    static double support(ReadParameters read, StoredForm.Tile tile, int nearest, double offsetX, double offsetZ) {
        return read.confinedTerrainWrites ? writeSupport(tile, nearest, offsetX, offsetZ, read.softWaters, 0) : 1.0;
    }

    /** As above, without the nodes that {@link ThinCuts#around} names. */
    static double supportWithout(ReadParameters read, StoredForm.Tile tile, int nearest, double offsetX, double offsetZ, int without) {
        return writeSupport(tile, nearest, offsetX, offsetZ, read.softWaters, without);
    }

    private static boolean writeSupported(StoredForm.Tile tile, int index) {
        return (tile.flags[index] & StoredForm.OCEAN) != 0
            || tile.flags2 != null && (tile.flags2[index] & StoredForm.WRITE_SUPPORT) != 0;
    }

    /** Fade inside the last admitted cell so the restored terrain meets the untouched base continuously. */
    static double writeSupport(StoredForm.Tile tile, int nearest, double offsetX, double offsetZ) {
        return writeSupport(tile, nearest, offsetX, offsetZ, false, 0);
    }

    private static double writeSupport(StoredForm.Tile tile, int nearest, double offsetX, double offsetZ, boolean roundCorners, int without) {
        if (!writeSupported(tile, nearest) || (without & ThinCuts.CENTRE) != 0) return 0.0;
        int acrossX = offsetX < 0.0 ? -1 : 1;
        int acrossZ = offsetZ < 0.0 ? -StoredForm.EDGE : StoredForm.EDGE;
        // Places of the three neighbours among the nine nodes.
        int besideX = acrossX, besideZ = offsetZ < 0.0 ? -3 : 3;
        double fx = 2.0 * Math.abs(offsetX);
        double fz = 2.0 * Math.abs(offsetZ);
        double weight = writeSupported(tile, nearest + acrossX) && (without >> 4 + besideX & 1) == 0 ? 1.0 : 1.0 - fx;
        if (!writeSupported(tile, nearest + acrossZ) || (without >> 4 + besideZ & 1) != 0) {
            // Two exposed land faces meet in a curve. Their product already vanishes on either face.
            if (roundCorners && weight < 1.0
                    && (tile.flags[nearest] & (StoredForm.OCEAN | StoredForm.LAKE | StoredForm.CHANNEL)) == 0) {
                return weight * (1.0 - fz);
            }
            weight = Math.min(weight, 1.0 - fz);
        }
        if (!writeSupported(tile, nearest + acrossX + acrossZ) || (without >> 4 + besideX + besideZ & 1) != 0) {
            weight = Math.min(weight, 1.0 - fx * fz);
        }
        return weight;
    }

    /** B-spline of the tile's rock values over the 4 x 4 support starting at firstRow, 0 .. 1. */
    static double hardness(StoredForm.Tile t, int firstRow, double[] wu, double[] wv) {
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = firstRow + b * StoredForm.EDGE;
            double r = 0.0;
            for (int a = 0; a < 4; a++) r += wu[a] * (t.rock[row + a] & 0xFF);
            sum += wv[b] * r;
        }
        return sum / 255.0;
    }
}
