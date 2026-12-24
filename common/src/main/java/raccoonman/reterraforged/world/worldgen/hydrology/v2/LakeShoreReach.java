package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

/**
 * Finds the columns through which the components of the shore seeds leave their tile, over heights that are already
 * rendered. It only tells a {@link AdaptiveLakeShore.SeedPlan} what to render ahead: it consumes no survey column and
 * settles nothing, and naming a tile too many or too few changes no result of the ordered walk. Immutable. Each lane
 * needs its own {@link Walker}.
 */
public final class LakeShoreReach {
    /** A block column at which a component of this lake continues, if the column belongs to it. */
    public record Entry(int x, int z, int lake) {}

    /** Receives the reads that leave a tile. Called by the walking thread during {@link Walker#walk} only. */
    public interface Exits {
        /** A member on the edge of the walked tile. An entry equal to it leads to nothing new. */
        void member(Entry member);
        /** The next column of a component, in an edge neighbour of the walked tile. */
        void next(Entry entry);
        /** A block column outside the walked tile that only the perimeter check reads. */
        void perimeter(int x, int z);
    }

    private final FluvialReader reader;
    private final AdaptiveLakeShore.LatticeSupport support;
    private final int originX, originZ, spacing;
    private final int minCol, minRow, maxCol, maxRow;
    private final long columnLimit;

    LakeShoreReach(FluvialReader reader, AdaptiveLakeShore.LatticeSupport support, int originX, int originZ, int spacing,
                   int minCol, int minRow, int maxCol, int maxRow, long columnLimit) {
        this.reader = reader;
        this.support = support;
        this.originX = originX;
        this.originZ = originZ;
        this.spacing = spacing;
        this.minCol = minCol;
        this.minRow = minRow;
        this.maxCol = maxCol;
        this.maxRow = maxRow;
        this.columnLimit = columnLimit;
    }

    /** The columns the ordered walk may read before it refuses. */
    public long columnLimit() {
        return columnLimit;
    }

    /** @param side blocks along one side of a tile core */
    public Walker walker(int side) {
        return new Walker(side);
    }

    /** The scratch of one lane: eight bytes and one bit per core column. */
    public final class Walker {
        // Outside the range of a lake index and of its complement, which marks a column under that lake's water.
        private static final int UNKNOWN = Integer.MIN_VALUE;
        private static final int NEITHER = Integer.MAX_VALUE;

        private final int side;
        private final int reach;
        private final double strip;
        private final int[] kind;
        private final int[] queue;
        private final long[] members;
        private final BlockSample sampled = new BlockSample();
        private int left, top;
        private float[] heights;
        private double units;
        private Exits exits;
        private int columns;

        private Walker(int side) {
            this.side = side;
            this.strip = reader.header().read.lakeStrip;
            this.reach = (int) Math.ceil(strip);
            this.kind = new int[Math.multiplyExact(side, side)];
            this.queue = new int[kind.length];
            this.members = new long[Math.ceilDiv(kind.length, Long.SIZE)];
        }

        /**
         * Follows the components inside one tile.
         *
         * @param tileX tile coordinate; the core starts at block {@code tileX * side}
         * @param heights normalized heights of the whole core in row order
         * @param units blocks per normalized height
         * @param seeds whether to start at the lattice seeds of this tile
         * @param entries further columns to start at, inside this tile
         * @return the number of columns examined
         */
        public int walk(int tileX, int tileZ, float[] heights, double units, boolean seeds, List<Entry> entries, Exits exits) {
            this.left = Math.multiplyExact(tileX, side);
            this.top = Math.multiplyExact(tileZ, side);
            this.heights = heights;
            this.units = units;
            this.exits = exits;
            this.columns = 0;
            Arrays.fill(kind, UNKNOWN);
            Arrays.fill(members, 0L);
            if (seeds) seeds();
            for (Entry entry : entries) follow(entry.x - left, entry.z - top, entry.lake);
            this.heights = null;
            this.exits = null;
            return columns;
        }

        private void seeds() {
            int width = reader.header().width;
            long fromCol = Math.max(minCol, Math.ceilDiv((long) left - originX, (long) spacing));
            long toCol = Math.min(maxCol, Math.floorDiv((long) left + side - 1 - originX, (long) spacing));
            long fromRow = Math.max(minRow, Math.ceilDiv((long) top - originZ, (long) spacing));
            long toRow = Math.min(maxRow, Math.floorDiv((long) top + side - 1 - originZ, (long) spacing));
            for (long row = fromRow; row <= toRow; row++) {
                for (long col = fromCol; col <= toCol; col++) {
                    int lake = AdaptiveLakeShore.seedLake(support, (int) (row * width + col), width);
                    if (lake >= 0) follow((int) (originX + col * spacing - left), (int) (originZ + row * spacing - top), lake);
                }
            }
        }

        private void follow(int x, int z, int lake) {
            int start = z * side + x;
            if (member(start) || kind(x, z) != lake) return;
            int size = 0;
            queue[size++] = start;
            members[start >>> 6] |= 1L << start;
            // Without water at the lake's level the ordered walk drops the component before it looks at the wider perimeter.
            // Where the component goes on in another tile, the water may stand there.
            boolean wide = false;
            for (int next = 0; next < size; next++) {
                int at = queue[next], cx = at % side, cz = at / side;
                if (cx == 0 || cz == 0 || cx == side - 1 || cz == side - 1) exits.member(new Entry(left + cx, top + cz, lake));
                for (int dir = 0; dir < 4; dir++) {
                    int nx = cx + LakeShoreRefinement.DX[dir], nz = cz + LakeShoreRefinement.DZ[dir];
                    if (outside(nx, nz)) {
                        exits.next(new Entry(left + nx, top + nz, lake));
                        wide = true;
                        continue;
                    }
                    int index = nz * side + nx;
                    if (member(index)) continue;
                    int found = kind(nx, nz);
                    if (found == lake) {
                        members[index >>> 6] |= 1L << index;
                        queue[size++] = index;
                    } else if (found == ~lake) {
                        wide = true;
                    }
                }
            }
            if (!wide || reach == 0) return;
            for (int i = 0; i < size; i++) perimeter(queue[i] % side, queue[i] / side);
        }

        private void perimeter(int x, int z) {
            if (x >= reach && z >= reach && x < side - reach && z < side - reach) return;
            for (int dz = -reach; dz <= reach; dz++) {
                for (int dx = -reach; dx <= reach; dx++) {
                    if ((double) dx * dx + (double) dz * dz > strip * strip || !outside(x + dx, z + dz)) continue;
                    exits.perimeter(left + x + dx, top + z + dz);
                }
            }
        }

        private boolean outside(int x, int z) {
            return x < 0 || z < 0 || x >= side || z >= side;
        }

        private boolean member(int index) {
            return (members[index >>> 6] & 1L << index) != 0;
        }

        // The survey's view of one column: the lake whose dry component may hold it, the complement of the lake whose
        // water covers it, or neither.
        private int kind(int x, int z) {
            int index = z * side + x;
            int known = kind[index];
            if (known != UNKNOWN) return known;
            columns++;
            int found = NEITHER;
            double height = heights[index] * units;
            if (Double.isFinite(height)) {
                var site = AdaptiveLakeShore.site(reader, support, originX, originZ, spacing, left + x, top + z, height, sampled);
                if (site != null) {
                    if (Double.isNaN(sampled.water)) {
                        if (site.recoveryLake() >= 0) found = site.recoveryLake();
                    } else if (sampled.landform == BlockSample.LAKE && sampled.lake >= 0 && Double.isFinite(sampled.water)) {
                        found = ~sampled.lake;
                    }
                }
            }
            return kind[index] = found;
        }
    }
}
