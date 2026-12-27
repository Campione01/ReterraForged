package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.BitSet;

/**
 * Resolve channel contact at the sampled column, not at its nearest material
 * knot. The same thinned float vectors are used when the pack is published.
 * The dry material stencil and eligibility of every knot are independent of
 * this geometric outlet decision.
 */
final class ValleyWater implements TerraceDrainage.ParallelHeightSource {
    private final TerraceDrainage.HeightSource base;
    private final ChannelVectors vectors;
    private final BitSet dry;
    private final double minHalfWidth;

    ValleyWater(TerraceDrainage.HeightSource base, ChannelVectors vectors, double minHalfWidth) {
        this.base = base;
        this.vectors = vectors;
        this.minHalfWidth = minHalfWidth;
        dry = new BitSet(vectors.x.length);
        if (vectors.kind != null) {
            for (int i = 0; i < vectors.streamCount; i++) {
                if (vectors.isDry(i)) dry.set(vectors.start[i], vectors.start[i + 1]);
            }
        }
    }

    static ValleyWater prepare(ChannelNetwork net, ValleyGradeProjection.Inputs in, ReadParameters read,
                               TerraceDrainage.HeightSource base, int ox, int oz,
                               ValleyGradeProjection.Workspace workspace) {
        if (net == null || net.streams.isEmpty()) return null;
        int i = 0;
        while (i < in.dz().length) {
            if ((i & 4095) == 0) in.control().check();
            if (in.dz()[i] <= -4 && ValleyGradeProjection.dryBasis(in, i)) break;
            i++;
        }
        if (i == in.dz().length) return null;
        long mark = workspace.used();
        var state = in.state();
        var grid = state.lattice;
        int cells = ChannelVectors.indexCells(grid.width, grid.height, grid.spacing);
        int streams = net.streams.size() + net.relicts.size();
        int vertices = 0;
        long refs = 0;
        boolean table = read.riverTable || RiverPieces.table();
        for (int s = 0; s < streams; s++) {
            in.control().check();
            double[] x, z, widths;
            int join = -1;
            if (s < net.streams.size()) {
                var river = net.streams.get(s);
                x = river.x;
                z = river.z;
                widths = river.width;
            } else {
                var rel = net.relicts.get(s - net.streams.size());
                x = rel.x;
                z = rel.z;
                widths = rel.width;
                if (rel.kind == Planform.OPEN_BRANCH) join = rel.joinVertex;
            }
            vertices = Math.addExact(vertices, x.length);
            // Charge one cell rectangle per possible segment start. A long
            // raw link can survive thinning, but a combined chord is bounded.
            float max = 0;
            for (double width : widths) max = Math.max(max, (float) width);
            // The final chord may skip any intermediate station during thinning.
            double band = 2 * (s >= net.streams.size() && ChannelVectors.oldChannel(table, net.relicts.get(s - net.streams.size()).kind) ? ChannelVectors.oldReach(read, Math.nextUp(max), false)
                : ChannelVectors.reach(read, table ? Math.nextUp(max) : max));
            for (int k = 1; k < x.length; k++) {
                if ((k & 4095) == 0) in.control().check();
                double bx = x[k], bz = z[k];
                if (k + 1 == x.length && join >= 0) {
                    var parent = net.streams.get(net.relicts.get(s - net.streams.size()).stream);
                    bx = parent.x[join];
                    bz = parent.z[join];
                }
                long nx = extent(x[k - 1], bx, band);
                long nz = extent(z[k - 1], bz, band);
                refs += Math.min((long) cells, nx * nz);
            }
        }
        long index = ChannelVectors.actualVectorIndexBytes(cells, (int) Math.min(Integer.MAX_VALUE, refs));
        long scratch = ChannelVectors.actualVectorScratchBytes(vertices, streams, true);
        workspace.claim(4096L + scratch + index + 26L * vertices + 24L * streams + 8L * state.lakeCount);
        ChannelVectors v = ChannelVectors.build(net, state, read, ox, oz);
        long retained = ChannelVectors.actualVectorBytes(v) + 1024 + 8L * Math.ceilDiv(v.x.length, 64);
        workspace.restore(mark);
        workspace.claim(retained);
        return new ValleyWater(base, v, read.minHalfWidth);
    }

    private static long extent(double a, double b, double band) {
        double length = Math.max(ChannelVectors.THIN_MAX_LENGTH, Math.abs((double) (float) a - (float) b));
        return 2L + (long) Math.ceil((length + band) / ChannelVectors.INDEX_CELL);
    }

    // Keep the unmodified channel markers for authorization. The interpolation
    // view needs only material flags: the source supplies the exact wet exits.
    byte[] materialFlags(byte[] original, ValleyGradeProjection.Workspace workspace, SolveControl control) {
        workspace.claim(64L + original.length);
        byte[] flags = original.clone();
        for (int i = 0; i < flags.length; i++) {
            if ((i & 65535) == 0) control.check();
            flags[i] &= ~StoredForm.CHANNEL;
        }
        return flags;
    }

    @Override public float height(int x, int z) {
        return wet(x, z) ? Float.NaN : base.height(x, z);
    }

    @Override public TerraceDrainage.HeightSource pointSampler() {
        var source = ((TerraceDrainage.ParallelHeightSource) base).pointSampler();
        if (source instanceof HeightColumns columns) return new DryColumns(columns);
        return (x, z) -> wet(x, z) ? Float.NaN : source.height(x, z);
    }

    // A wet column is never read from the base, alone or in a list.
    private final class DryColumns implements HeightColumns {
        private final HeightColumns source;
        private int[] dryX = new int[0], dryZ = dryX, at = dryX;
        private float[] values = new float[0];

        DryColumns(HeightColumns source) { this.source = source; }

        @Override public float height(int x, int z) { return wet(x, z) ? Float.NaN : source.height(x, z); }

        @Override public void heights(int[] x, int[] z, int count, float[] heights) {
            if (dry(x, z, count)) {
                source.heights(x, z, count, heights);
                return;
            }
            if (at.length < count) {
                dryX = new int[count];
                dryZ = new int[count];
                at = new int[count];
                values = new float[count];
            }
            int n = 0;
            for (int i = 0; i < count; i++) {
                if (wet(x[i], z[i])) {
                    heights[i] = Float.NaN;
                    continue;
                }
                dryX[n] = x[i];
                dryZ[n] = z[i];
                at[n++] = i;
            }
            source.heights(dryX, dryZ, n, values);
            for (int i = 0; i < n; i++) heights[at[i]] = values[i];
        }
    }

    // Whether no column of a list can be wet. Lists of one page are short enough to ask first. No segment is wet farther
    // out than its wider end says, and a block more covers all rounding.
    private boolean dry(int[] x, int[] z, int count) {
        int west = Integer.MAX_VALUE, north = west, east = Integer.MIN_VALUE, south = east;
        for (int i = 0; i < count; i++) {
            west = Math.min(west, x[i]);
            east = Math.max(east, x[i]);
            north = Math.min(north, z[i]);
            south = Math.max(south, z[i]);
        }
        if (Math.max((long) east - west, (long) south - north) >= HeightColumns.PAGE) return false;
        var v = vectors;
        int x0 = Math.max(0, cell(west, v.indexOriginX)), x1 = Math.min(v.cellsX - 1, cell(east, v.indexOriginX));
        int z0 = Math.max(0, cell(north, v.indexOriginZ)), z1 = Math.min(v.cellsZ - 1, cell(south, v.indexOriginZ));
        if (x0 > x1) return true;
        for (int cz = z0; cz <= z1; cz++) {
            for (int k = v.cellStart[cz * v.cellsX + x0], end = v.cellStart[cz * v.cellsX + x1 + 1]; k < end; k++) {
                int q = v.cellSegment[k];
                if (dry.get(q)) continue;
                double reach = Math.max(minHalfWidth, RiverSection.widest(v, q) * 0.5) + 1;
                if (Math.max(v.x[q], v.x[q + 1]) + reach >= west && Math.min(v.x[q], v.x[q + 1]) - reach <= east
                        && Math.max(v.z[q], v.z[q + 1]) + reach >= north && Math.min(v.z[q], v.z[q + 1]) - reach <= south) {
                    return false;
                }
            }
        }
        return true;
    }

    private static int cell(int block, double origin) {
        return (int) Math.floor((block - origin) / ChannelVectors.INDEX_CELL);
    }

    boolean wet(int x, int z) {
        var v = vectors;
        int cx = cell(x, v.indexOriginX), cz = cell(z, v.indexOriginZ);
        if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return false;
        int cell = cz * v.cellsX + cx;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k];
            if (dry.get(q)) continue;
            double ax = v.x[q], az = v.z[q];
            double dx = v.x[q + 1] - ax, dz = v.z[q + 1] - az;
            double len = dx * dx + dz * dz;
            double t = len == 0 ? 0 : Math.clamp(((x - ax) * dx + (z - az) * dz) / len, 0.0, 1.0);
            double px = ax + t * dx - x, pz = az + t * dz - z;
            double width = v.width[q] + t * (v.width[q + 1] - v.width[q]);
            if (Math.sqrt(px * px + pz * pz) < Math.max(minHalfWidth, width * 0.5)) return true;
        }
        return false;
    }

    // Reuse is legal only for an identical partition into wet and dry points.
    void stamp(MessageDigest sha, ByteBuffer bytes, SolveControl control) {
        var v = vectors;
        bytes.clear();
        bytes.putDouble(minHalfWidth).putDouble(v.indexOriginX).putDouble(v.indexOriginZ)
            .putInt(v.streamCount).putInt(v.x.length);
        for (int s = 0; s < v.streamCount; s++) {
            for (int q = v.start[s]; q < v.start[s + 1]; q++) {
                if ((q & 4095) == 0) control.check();
                if (bytes.remaining() < 17) {
                    sha.update(bytes.array(), 0, bytes.position());
                    bytes.clear();
                }
                bytes.putInt(s).putFloat(v.x[q]).putFloat(v.z[q]).putFloat(v.width[q]).put((byte) (dry.get(q) ? 1 : 0));
            }
        }
        sha.update(bytes.array(), 0, bytes.position());
    }
}
