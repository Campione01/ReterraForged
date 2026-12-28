package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntUnaryOperator;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.APRON_HI;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.APRON_LO;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.EDGE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.TILE;

/** Shape the lattice after routing, while the packer still owns every tile and its apron. */
public final class LakeRidge {
    private final StoredForm.Header h;
    private final StoredForm.Tile[] tiles;
    private final ChannelVectors v;
    private final IntUnaryOperator routing;

    private LakeRidge(StoredForm.Header h, StoredForm.Tile[] tiles, ChannelVectors v, IntUnaryOperator routing) {
        this.h = h;
        this.tiles = tiles;
        this.v = v;
        this.routing = routing;
    }

    public static void shape(StoredForm.Header h, StoredForm.Tile[] tiles, ChannelVectors v, ErosionState state, SolveControl control) {
        if (RiverPieces.lakeRidges() && v.lakeCount > 1) {
            // Membership and active outlets survive routing. BREACHED records the conditioning history,
            // including cuts across ground that subsequently filled again.
            project(h, tiles, v, i -> state.lakeId.get(i) >= 0 ? NodeFlags.LAKE
                : state.flags[i] & (NodeFlags.LAKE_OUTLET | NodeFlags.CHANNEL), control);
        }
    }

    static void project(StoredForm.Header h, StoredForm.Tile[] tiles, ChannelVectors v, IntUnaryOperator routing, SolveControl control) {
        var ridge = new LakeRidge(h, tiles, v, routing);
        for (var tile : tiles) {
            if (tile == null || tile.lake == null) continue;
            control.check();
            for (int z = 0; z < TILE; z++) {
                for (int x = 0; x < TILE; x++) {
                    int p = (z + APRON_LO) * EDGE + x + APRON_LO;
                    if (tile.lake[p] != 0 || !dry(tile, p)) continue;
                    int n = (tile.tz * TILE + z) * h.width + tile.tx * TILE + x;
                    if (tile.lake[p - EDGE] != 0 && tile.lake[p + EDGE] != 0) ridge.run(n, 1, h.width);
                    if (tile.lake[p - 1] != 0 && tile.lake[p + 1] != 0) ridge.run(n, h.width, 1);
                }
            }
        }
    }

    private static boolean dry(StoredForm.Tile t, int p) {
        return (t.flags[p] & (StoredForm.OWNED | StoredForm.CHANNEL | StoredForm.OUTSIDE | StoredForm.OCEAN)) == StoredForm.OWNED;
    }

    private StoredForm.Tile tile(int n) {
        return tiles[(n / h.width / TILE) * h.tilesX + n % h.width / TILE];
    }

    private int cell(int n) {
        return (n / h.width % TILE + APRON_LO) * EDGE + n % h.width % TILE + APRON_LO;
    }

    private int lake(int n) {
        var t = tile(n);
        return t == null || t.lake == null ? 0 : t.lake[cell(n)];
    }

    private double height(int n) {
        return tile(n).zFinal[cell(n)] * StoredForm.Z_QUANTUM;
    }

    private boolean candidate(int n, int across, int a, int b) {
        if (n <= 0 || n >= h.width * h.height - 1 || n % h.width == 0 || n % h.width == h.width - 1
            || n < h.width || n >= h.width * (h.height - 1)) return false;
        var t = tile(n);
        int p = cell(n);
        if ((routing.applyAsInt(n) & NodeFlags.LAKE) != 0 || t == null || t.lake == null || t.lake[p] != 0 || !dry(t, p)
            || t.lake[p - across] != a || t.lake[p + across] != b) return false;
        // A full solve can keep a saddle at the higher plane without marking it as fill.
        return (t.flags[p] & (StoredForm.FILLED | StoredForm.FLOODPLAIN)) != 0
            || Math.floor(height(n)) == Math.floor(Math.max(v.lakeLevel[a - 1], v.lakeLevel[b - 1]));
    }

    private void run(int start, int along, int across) {
        int a = lake(start - across), b = lake(start + across);
        if (a == b || a <= 0 || b <= 0) return;
        float left = v.lakeLevel[a - 1], right = v.lakeLevel[b - 1];
        if (Math.floor(left) == Math.floor(right)) return;
        int stride = across == 1 ? 1 : EDGE;
        if (!candidate(start, stride, a, b) || candidate(start - along, stride, a, b)) return;
        int count = 1;
        while (candidate(start + count * along, stride, a, b)) count++;
        if (count == 1) return;
        // Each cross section must overlap the previous one so the pools cannot meet diagonally.
        int prevLo = 0, prevHi = 0;
        double phase = ValueNoise.at(631, a, b) * 2 * Math.PI;
        double period = 150 + 90 * ValueNoise.at(109, b, a);
        boolean fixed = reserved(start);
        int nextL = fixed ? 0 : room(start, -across, a), nextR = fixed ? 0 : room(start, across, b);
        for (int i = 0; i < count; i++) {
            int n = start + i * along;
            int l = nextL, r = nextR;
            fixed = i + 1 == count || reserved(n + along);
            nextL = fixed ? 0 : room(n + along, -across, a);
            nextR = fixed ? 0 : room(n + along, across, b);
            if (l + r == 0) {
                prevLo = prevHi = 0;
                continue;
            }
            double u = i * h.spacing;
            double wave = StrictMath.sin(phase + u * (2 * Math.PI / period));
            double swell = StrictMath.sin(phase + u * (2 * Math.PI / 113));
            double bias = Math.clamp((left - height(n - across)) - (right - height(n + across)), -1, 1);
            int width = Math.min(l + r + 1, (int) Math.round(2.6 + 1.2 * swell + 0.3 * wave));
            double centre = 2.1 * wave + 0.45 * bias;
            int lo = (int) Math.round(centre - 0.5 * (width - 1));
            int min = Math.max(-l, prevLo - width + 1), max = Math.min(r - width + 1, prevHi);
            lo = Math.clamp(lo, min, max);
            int hi = lo + width - 1;
            // Come back to the saddle while there is still room to overlap the preceding row.
            if (lo > nextR) {
                lo = 0;
                hi = Math.max(width - 1, prevLo);
            } else if (hi < -nextL) {
                hi = 0;
                lo = Math.min(1 - width, prevHi);
            }
            width = hi - lo + 1;
            double rise = 2 + StrictMath.sin(phase + u * (2 * Math.PI / 91));
            for (int k = Math.min(0, lo); k <= Math.max(0, hi); k++) {
                int node = n + k * across;
                if (k < lo) write(node, a, left - 1.5 - (lo - k - 1));
                else if (k > hi) write(node, b, right - 1.5 - (k - hi - 1));
                else {
                    double t = (k - lo + 1.0) / (width + 1.0);
                    double bank = t <= 0.5 ? left : right;
                    double crest = Math.max(left, right) + rise;
                    double weight = Math.min(1, 2 * Math.min(t, 1 - t) * (width % 2 == 0 ? 1 + 1.0 / width : 1));
                    write(node, 0, bank + weight * (crest - bank));
                }
            }
            prevLo = lo;
            prevHi = hi;
        }
    }

    private int room(int n, int step, int id) {
        int edge = step == -1 ? n % h.width : step == 1 ? h.width - 1 - n % h.width
            : step < 0 ? n / h.width : h.height - 1 - n / h.width;
        int k = 0;
        // Keep an uninterrupted row of wet cells beyond the new shore.
        while (k < 5 && k + 2 < edge && lake(n + (k + 2) * step) == id) {
            int next = n + (k + 1) * step;
            var t = tile(next);
            if (t == null || (t.flags[cell(next)] & StoredForm.OWNED) == 0 || reserved(next)) break;
            k++;
        }
        return k;
    }

    private boolean reserved(int n) {
        int i = n % h.width, j = n / h.width;
        if (i < 1 || i >= h.width - 1 || j < 1 || j >= h.height - 1) return true;
        for (int z = -1; z <= 1; z++) for (int x = -1; x <= 1; x++) {
            int p = n + z * h.width + x;
            var t = tile(p);
            if ((routing.applyAsInt(p) & (NodeFlags.LAKE_OUTLET | NodeFlags.CHANNEL)) != 0
                || t == null || (t.flags[cell(p)] & StoredForm.CHANNEL) != 0) return true;
        }
        double x = h.originX + i * h.spacing, z = h.originZ + j * h.spacing;
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return false;
        int c = cz * v.cellsX + cx;
        for (int at = v.cellStart[c]; at < v.cellStart[c + 1]; at++) {
            int q = v.cellSegment[at];
            double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
            double d = dx * dx + dz * dz;
            double t = d == 0 ? 0 : Math.clamp(((x - v.x[q]) * dx + (z - v.z[q]) * dz) / d, 0, 1);
            double band = Math.max(v.width[q], v.width[q + 1]) * 0.5 + 2 * h.spacing;
            if (Math.hypot(v.x[q] + t * dx - x, v.z[q] + t * dz - z) <= band) return true;
        }
        return false;
    }

    private void write(int n, int id, double height) {
        int old = lake(n);
        if (old > 0) v.lakeNodes[old - 1]--;
        if (id > 0) v.lakeNodes[id - 1]++;
        int x = n % h.width, z = n / h.width;
        // A tile's apron holds the same quantized sample as the tile owning the node.
        for (int j = Math.max(0, z - APRON_HI) / TILE; j <= Math.min(h.tilesZ - 1, (z + APRON_LO) / TILE); j++) {
            for (int i = Math.max(0, x - APRON_HI) / TILE; i <= Math.min(h.tilesX - 1, (x + APRON_LO) / TILE); i++) {
                var t = tiles[j * h.tilesX + i];
                if (t == null) continue;
                int p = (z - j * TILE + APRON_LO) * EDGE + x - i * TILE + APRON_LO;
                double base = t.zFinal[p] * StoredForm.Z_QUANTUM - t.dz[p] * StoredForm.DZ_QUANTUM;
                t.zFinal[p] = StoredForm.quantize(height, StoredForm.Z_QUANTUM);
                t.dz[p] = StoredForm.quantize(height - base, StoredForm.DZ_QUANTUM);
                t.lake[p] = (short) id;
                t.flags[p] = (byte) (StoredForm.OWNED | (id == 0 ? StoredForm.FILLED : StoredForm.LAKE));
            }
        }
    }
}
