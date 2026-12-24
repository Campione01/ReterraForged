package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/** Directed material D8 faces. Geometry survives a solve, the selected pass belongs to one surface. */
final class RegularFaces {
    final RegularGrid.Layout mesh;
    final float[] surface;
    final byte[] closed;
    final int[] hint;
    /** Nodes and step of the layout whose flood on this surface the flow columns still hold. Zero nodes: none. */
    int settled, settledStep;
    boolean signedZero;
    // Columns of the settled flow. A split leaf leaves its complemented rank, its origin and its side there.
    private final int[] rank, origins, sides;
    private final double[] lengths = new double[64];
    // A square of side s has 12s-4 outgoing material links. Keep only
    // offsets, never per-leaf adjacencies. The source/D8 order is canonical.
    private final int[] perimeter = new int[4 * (8 + 20 + 44)];
    static final long TABLE_PAYLOAD = 64L * Double.BYTES + 4L * (8 + 20 + 44) * Integer.BYTES;

    /** Takes surface, hint and closed from the step columns when they lend them to the flow. {@code columns} may be null. */
    RegularFaces(RegularGrid.Layout mesh, int controls, int[] rank, int[] origins, int[] sides, EpochColumns columns) {
        this.mesh = mesh;
        this.rank = rank;
        this.origins = origins;
        this.sides = sides;
        boolean lent = columns != null && columns.lendsToFlow();
        surface = lent ? columns.heights() : new float[controls];
        closed = lent ? columns.marks() : new byte[controls];
        hint = lent ? columns.ids() : new int[mesh.owners.length];
        int at = 0;
        for (int span = 1; span <= 4; span *= 2) {
            for (int z = 0; z < span; z++) for (int x = 0; x < span; x++) {
                for (int d = 0; d < 8; d++) {
                    int xx = x + Lattice.DX[d], zz = z + Lattice.DZ[d];
                    if (xx >= 0 && zz >= 0 && xx < span && zz < span) continue;
                    perimeter[at++] = z * mesh.pitch + x;
                    perimeter[at++] = zz * mesh.pitch + xx;
                    perimeter[at++] = zz * mesh.width + xx;
                    perimeter[at++] = d | ((xx + 1) << 4) | ((zz + 1) << 8);
                }
            }
        }
        for (int z = 0; z < 8; z++) for (int x = 0; x < 8; x++)
            lengths[8 * z + x] = Math.hypot((double) x * mesh.s, (double) z * mesh.s);
    }

    void bind(RegularGrid g, boolean base) {
        var st = g.st;
        if (st.epochColumns != null) st.epochColumns.lend();
        int[] offsets = st.lattice.offset;
        settled = 0;
        var negative = new java.util.concurrent.atomic.AtomicBoolean();
        // One surface revision per solve, including all its refinement passes.
        // Only lake members can block an outgoing material contact.
        g.forRange(surface.length, (lo, hi) -> {
            boolean zero = false;
            for (int i = lo; i < hi; i++) {
                int lake = base ? -1 : st.lakeId.get(i);
                int blocked = 0;
                if (lake >= 0) {
                    for (int d = 0; d < 8; d++) {
                        int j = i + offsets[d];
                        if (st.lakeId.get(j) != lake && st.lakeOutlet[lake] != j) blocked |= 1 << d;
                    }
                }
                closed[i] = (byte) blocked;
                surface[i] = base ? (st.active(i) ? g.base[i] : g.baseOutlet(i))
                    : lake < 0 ? st.z[i] : st.lakeLevel[lake];
                zero |= Float.floatToRawIntBits(surface[i]) == Integer.MIN_VALUE;
            }
            if (zero) negative.set(true);
            // One hint per cell of the layout, which has at most as many as the lattice.
            if (lo < mesh.owners.length) java.util.Arrays.fill(hint, lo, Math.min(hi, mesh.owners.length), Integer.MIN_VALUE);
        });
        signedZero = negative.get();
    }

    int rawHint(int i) {
        int p = hint[mesh.origin[i]];
        return p < 0 ? p : mesh.owners[p];
    }

    void remember(int i, int j) { hint[mesh.origin[i]] = j < 0 ? -1 : mesh.origin[j]; }

    // A split can change only rows on the split support or touching its
    // perimeter. Mark the old origin, even when it lies beyond the perimeter.
    // Workers may do this side by side, once per support: they can only race to store the same hint.
    void invalidate(int i) {
        int p = mesh.origin[i], x = p % mesh.width, z = p / mesh.width, d = mesh.span(i);
        if (settled != 0 && rank[i] >= 0) {
            rank[i] = ~rank[i];
            origins[i] = p;
            sides[i] = d;
        }
        for (int b = Math.max(z - 1, 0); b < Math.min(z + d + 1, mesh.depth); b++) {
            for (int a = Math.max(x - 1, 0); a < Math.min(x + d + 1, mesh.width); a++) {
                int q = b * mesh.width + a, owner = mesh.owners[q];
                hint[q] = Integer.MIN_VALUE;
                if (owner >= 0) hint[mesh.origin[owner]] = Integer.MIN_VALUE;
            }
        }
    }

    Cursor cursor() { return new Cursor(); }

    // At most (4*4 + 4) distinct controls surround a 4s square. Enumerating
    // boundary links in row-major source and D8 order preserves the first
    // minimum crossing, independently of the current dense leaf order.
    final class Cursor {
        final int[] target = new int[20];
        final float[] pass = new float[20], reverse = new float[20];
        int size;

        double distance(int i, int j) {
            int a = mesh.anchor(i), b = mesh.anchor(j), pitch = mesh.pitch;
            if (mesh.span(i) == 1 && mesh.span(j) == 1) {
                int delta = Math.abs(a - b);
                return lengths[delta == 1 || delta == pitch ? 1 : 9];
            }
            return lengths[8 * Math.abs(a / pitch - b / pitch) + Math.abs(a % pitch - b % pitch)];
        }

        void read(int i) {
            size = 0;
            int p = mesh.origin[i], x = p % mesh.width, z = p / mesh.width;
            int span = mesh.span(i);
            int first = span == 1 ? 0 : span == 2 ? 32 : 112;
            int end = first + 4 * (12 * span - 4);
            int origin = z * mesh.pitch + x;
            boolean clipped = x == 0 || z == 0 || x + span >= mesh.width || z + span >= mesh.depth;
            if (!clipped && mesh.step == mesh.s) {
                single(p, origin);
                return;
            }
            float centre = surface[mesh.anchor(i)], crest = centre;
            // Neighbouring links mostly meet the same leaf. Look it up once per run of links.
            int last = -1, anchor = -1, k = 0;
            boolean land = false;
            for (int at = first; at < end; at += 4) {
                int code = perimeter[at + 3];
                if (clipped) {
                    int xx = x + ((code >>> 4) & 15) - 1, zz = z + (code >>> 8) - 1;
                    if (xx < 0 || zz < 0 || xx >= mesh.width || zz >= mesh.depth) continue;
                }
                int j = mesh.owners[p + perimeter[at + 2]];
                if (j < 0) continue;
                if (j != last) {
                    last = j;
                    land = mesh.owned(j);
                    anchor = mesh.anchor(j);
                    crest = Math.max(centre, surface[anchor]);
                    k = size;
                    if (span != 1 || mesh.span(j) != 1) {
                        k = 0;
                        while (k < size && target[k] != j) k++;
                    }
                }
                int u = origin + perimeter[at], v = origin + perimeter[at + 1], d = code & 7;
                if (!land && anchor != v) continue;
                float h = Math.max(Math.max(surface[u], surface[v]), crest);
                float f = (closed[u] & (1 << d)) == 0 ? h : Float.POSITIVE_INFINITY;
                float r = land && (closed[v] & (1 << (d ^ 4))) == 0 ? h : Float.POSITIVE_INFINITY;
                if (k == size) {
                    target[k] = j;
                    pass[k] = f;
                    reverse[k] = r;
                    size++;
                } else {
                    if (f < pass[k]) pass[k] = f;
                    if (r < reverse[k]) reverse[k] = r;
                }
            }
        }

        private void single(int p, int u) {
            float centre = surface[u];
            int gates = closed[u];
            for (int d = 0; d < 8; d++) {
                int j = mesh.owners[p + perimeter[4 * d + 2]];
                if (j < 0) continue;
                int v = u + perimeter[4 * d + 1];
                float h = Math.max(centre, surface[v]);
                target[size] = j;
                pass[size] = (gates & (1 << d)) == 0 ? h : Float.POSITIVE_INFINITY;
                reverse[size] = mesh.owned(j) && (closed[v] & (1 << (d ^ 4))) == 0 ? h : Float.POSITIVE_INFINITY;
                size++;
            }
        }
    }

    // Only selected links need the actual crossing coordinates. Reconstruct
    // them from this snapshot's immutable surface, never the next epoch.
    long pair(int i, int j) {
        int a = mesh.anchor(i), b = mesh.anchor(j);
        if (mesh.span(i) == 1 && mesh.span(j) == 1) return ((long) a << 32) | b;
        int p = mesh.origin[i], x = p % mesh.width, z = p / mesh.width;
        int q = mesh.origin[j], xj = q % mesh.width, zj = q / mesh.width;
        int span = mesh.span(i), reach = mesh.span(j);
        long bestPair = -1;
        float best = Float.POSITIVE_INFINITY;
        // Only cells next to the support of j have a link to it.
        for (int row = Math.max(z, zj - 1); row < Math.min(z + span, zj + reach + 1); row++) {
            for (int col = Math.max(x, xj - 1); col < Math.min(x + span, xj + reach + 1); col++) {
                int u = row * mesh.pitch + col;
                for (int d = 0; d < 8; d++) {
                    int xx = col + Lattice.DX[d], zz = row + Lattice.DZ[d];
                    if (xx < 0 || zz < 0 || xx >= mesh.width || zz >= mesh.depth
                            || mesh.owners[zz * mesh.width + xx] != j || (closed[u] & (1 << d)) != 0) continue;
                    int v = zz * mesh.pitch + xx;
                    if (!mesh.owned(j) && v != b) continue;
                    float h = Math.max(surface[u], surface[v]);
                    if (h < best) {
                        best = h;
                        bestPair = ((long) u << 32) | v;
                    }
                }
            }
        }
        if (bestPair < 0) throw new Refusal(Reason.UNCERTIFIED_CROSSING, "closed regular face " + i);
        return bestPair;
    }

    Crossing crossing(int i, int j) {
        long contact = pair(i, j);
        int u = (int) (contact >>> 32), v = (int) contact;
        float h = Math.max(Math.max(surface[u], surface[v]), Math.max(surface[mesh.anchor(i)], surface[mesh.anchor(j)]));
        return new Crossing(mesh.ox + u % mesh.pitch * mesh.s, mesh.oz + u / mesh.pitch * mesh.s,
            mesh.ox + v % mesh.pitch * mesh.s, mesh.oz + v / mesh.pitch * mesh.s, h, false);
    }
}
