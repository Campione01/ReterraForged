package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Reads ownership, ground height and water level for drainage certification. */
final class SpillReader {
    private static final int RASTER_EDGE = StoredForm.EDGE;
    private static final int FLOOR_FLAGS = StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.LAKE;
    private static final int SHAPED_SUPPORT = StoredForm.DEPOSIT | StoredForm.TERRACE_MASK | StoredForm.SUPPORT_BELT;

    private final StoredForm.Header header;
    private final TileSource tiles;
    private final ChannelVectors vectors;
    private final FluvialReader reader;
    private final double invSpacing;
    private final boolean repaired;
    private final boolean terraces;

    SpillReader(StoredForm form) {
        this(form, false);
    }

    SpillReader(StoredForm form, boolean repaired) {
        this(form, repaired, true);
    }

    SpillReader(StoredForm form, boolean repaired, boolean terraces) {
        this.repaired = repaired;
        this.terraces = terraces;
        header = form.header;
        tiles = form.source();
        vectors = form.vectors;
        reader = new FluvialReader(header, tiles, vectors);
        invSpacing = 1.0 / header.spacing;
    }

    FluvialReader reader() {
        return reader;
    }

    /** Reused by one worker. Sample coordinates are local to the most recently opened frame. */
    static final class Window {
        private final Axis x = new Axis();
        private final Axis z = new Axis();

        // Keep the most recent z support at each x. Sparse probes can switch rows without clearing a whole frame.
        private int[] supportZ = new int[0];
        private boolean[] plainSupport = new boolean[0];
        private int[] sumsZ = new int[0];
        private double[] rowSums = new double[0];

        private SpillReader spill;
        private int worldX;
        private int worldZ;

        void open(SpillReader reader, int worldX, int worldZ, int edge) {
            spill = reader;
            this.worldX = worldX;
            this.worldZ = worldZ;
            var h = reader.header;
            var v = reader.vectors;
            x.open(worldX, edge, h.originX, reader.invSpacing, h.width, 1, v.indexOriginX, v.cellsX, 1);
            z.open(worldZ, edge, h.originZ, reader.invSpacing, h.height, RASTER_EDGE, v.indexOriginZ, v.cellsZ, v.cellsX);
            if (x.groups > supportZ.length) {
                supportZ = new int[x.groups];
                plainSupport = new boolean[x.groups];
            }
            if (edge > sumsZ.length) {
                sumsZ = new int[edge];
                rowSums = new double[edge * 4];
            }
            Arrays.fill(supportZ, 0, x.groups, -1);
            Arrays.fill(sumsZ, 0, edge, -1);
        }

        void sample(int localX, int localZ, float base, BlockSample out) {
            int tx = x.tile[localX];
            int tz = z.tile[localZ];
            StoredForm.Tile tile = tx < 0 || tz < 0 ? null : spill.tiles.tile(tx, tz);
            if (tile == null || (tile.flags[z.nearest[localZ] + x.nearest[localX]] & StoredForm.OWNED) == 0) {
                out.owned = false;
                out.height = base;
                out.water = Double.NaN;
                return;
            }

            int vx = x.bin[localX];
            int vz = z.bin[localZ];
            if (vx >= 0 && vz >= 0) {
                int bin = vx + vz;
                int[] start = spill.vectors.cellStart;
                if (start[bin] < start[bin + 1]) {
                    spill.reader.sampleForSpill(worldX + localX, worldZ + localZ, base, out, spill.terraces);
                    applyRepair(tile, localX, localZ, base, out);
                    return;
                }
            }

            int groupZ = z.group[localZ];
            int wx = localX * 4;
            if (sumsZ[localX] != groupZ) {
                int first = z.first[localZ] + x.first[localX];
                int groupX = x.group[localX];
                if (supportZ[groupX] != groupZ) {
                    plainSupport[groupX] = plain(tile, first);
                    supportZ[groupX] = groupZ;
                }
                if (!plainSupport[groupX]) {
                    spill.reader.sampleForSpill(worldX + localX, worldZ + localZ, base, out, spill.terraces);
                    applyRepair(tile, localX, localZ, base, out);
                    return;
                }
                fillRowSums(tile.dz, first, wx);
                sumsZ[localX] = groupZ;
            }

            int wz = localZ * 4;
            double dzq = 0.0;
            for (int b = 0; b < 4; b++) dzq += z.weights[wz + b] * rowSums[wx + b];
            double dz = dzq * StoredForm.DZ_QUANTUM;
            double hgt = base + dz;
            double sea = spill.header.seaLevel;
            if (hgt < sea) {
                double aboveSea = spill.header.read.landAboveSea;
                if (aboveSea != 0.0 && base >= sea) hgt = sea + aboveSea;
            }
            out.owned = true;
            out.height = hgt;
            out.water = hgt < sea ? sea : Double.NaN;
            applyRepair(tile, localX, localZ, base, out);
        }

        private void applyRepair(StoredForm.Tile tile, int x, int z, float base, BlockSample out) {
            if (spill.repaired && tile.joins != null && out.owned && Double.isNaN(out.water)) {
                tile.joins.apply(worldX + x, worldZ + z, base, out);
            }
        }

        private void fillRowSums(short[] dz, int first, int wx) {
            // Preserve the reader's separate left-to-right sums and their initial positive zero.
            for (int b = 0; b < 4; b++) {
                int row = first + b * RASTER_EDGE;
                double rowDz = 0.0;
                rowDz += x.weights[wx] * dz[row];
                rowDz += x.weights[wx + 1] * dz[row + 1];
                rowDz += x.weights[wx + 2] * dz[row + 2];
                rowDz += x.weights[wx + 3] * dz[row + 3];
                rowSums[wx + b] = rowDz;
            }
        }
    }

    private static boolean plain(StoredForm.Tile tile, int first) {
        int support2 = tile.support2 == null ? 0 : tile.support2[first];
        if ((support2 & SHAPED_SUPPORT) != 0) return false;
        int mask = FLOOR_FLAGS;
        // Raised coastal supports can omit sea-node corrections or take the sea cap.
        if ((support2 & StoredForm.RAISED) != 0) mask |= StoredForm.OCEAN;
        byte[] flags = tile.flags;
        int combined = 0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * RASTER_EDGE;
            combined |= flags[row] | flags[row + 1] | flags[row + 2] | flags[row + 3];
        }
        return (combined & mask) == 0;
    }

    private static final class Axis {
        private final double[] scratch = new double[4];
        private int[] tile = new int[0];
        private int[] first = new int[0];
        private int[] nearest = new int[0];
        private int[] bin = new int[0];
        private int[] group = new int[0];
        private double[] weights = new double[0];
        private int groups;

        private void open(int start, int edge, double latticeOrigin, double invSpacing, int nodes, int rasterStride,
                          double vectorOrigin, int bins, int binStride) {
            if (edge > tile.length) {
                tile = new int[edge];
                first = new int[edge];
                nearest = new int[edge];
                bin = new int[edge];
                group = new int[edge];
                weights = new double[edge * 4];
            }
            int previous = -1;
            groups = 0;
            for (int local = 0; local < edge; local++) {
                int world = start + local;
                double u = (world - latticeOrigin) * invSpacing;
                int i = (int) Math.floor(u);
                if (i < 0 || i >= nodes) {
                    tile[local] = -1;
                    continue;
                }
                if (i != previous) {
                    groups++;
                    previous = i;
                }
                group[local] = groups - 1;
                int t = i / StoredForm.TILE;
                int origin = t * StoredForm.TILE - StoredForm.APRON_LO;
                tile[local] = t;
                first[local] = (i - 1 - origin) * rasterStride;
                nearest[local] = ((int) Math.floor(u + 0.5) - origin) * rasterStride;
                int c = (int) Math.floor((world - vectorOrigin) / ChannelVectors.INDEX_CELL);
                bin[local] = c < 0 || c >= bins ? -1 : c * binStride;
                CubicBSpline.weights(u - i, scratch);
                System.arraycopy(scratch, 0, weights, local * 4, 4);
            }
        }
    }
}
