package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Silted ends and still water of an old loop at the cutoff's stored level. */
final class LoopSilt {
    /** Stored width below which a loop is closed ground. A square of two blocks around any point of the line fits into this width. */
    static final double OPEN = 2 * Math.sqrt(2);

    private LoopSilt() {}

    static boolean stillReach(FluvialReader reader, int stream) {
        ChannelVectors v = reader.v;
        if (stream < 0 || v.kind == null) return false;
        if (v.kind[stream] == ChannelVectors.KIND_WETLAND) return !v.isDry(stream);
        if (v.kind[stream] != ChannelVectors.KIND_OXBOW) return false;
        // Springs and holes in a dry bed also carry the oxbow mark. Neither has two former river mouths.
        int first = v.start[stream], last = v.start[stream + 1] - 1;
        // A cutoff can outlive the river. DryRiversPack stores a dry-bed pool with just two pins.
        if (v.parent[stream] >= 0 && v.kind[v.parent[stream]] == ChannelVectors.KIND_DRY_RIVER
                && (!reader.rp.softWaters || last == first + 1)) return false;
        return reader.arcAt[last] >= 6 * Math.min(v.width[first], v.width[last]);
    }

    static void place(FluvialReader reader, int x, int z, double base, double ground, int q, double t, double radial,
                      BlockSample out) {
        place(reader, x, z, base, ground, q, t, radial, out, false);
    }

    static void place(FluvialReader reader, int x, int z, double base, double ground, int q, double t, double radial,
                      BlockSample out, boolean marking) {
        ChannelVectors v = reader.v;
        int stream = out.stream;
        if (!stillReach(reader, stream)) return;
        int first = v.start[stream], last = v.start[stream + 1] - 1;
        double[] arc = reader.arcAt;
        double length = arc[last];
        double at = arc[q] + t * (arc[q + 1] - arc[q]);
        double width = out.channelWidth;
        boolean pond = v.kind[stream] == ChannelVectors.KIND_WETLAND;
        if (reader.rp.softWaters && !pond && last - first > 2) {
            crescent(reader, q, t, x, z, base, ground, radial, out, marking, first, last, at);
            return;
        }

        int salt = Math.round(v.x[first]) * 73856093 ^ Math.round(v.z[first]) * 19349663;
        double end = Math.min(at, length - at);
        double level = out.water;
        double fullness = 1, mouth = 0;
        if (!pond) {
            int tip = at <= length * 0.5 ? first : last;
            double unit = Math.min(length / 10, v.width[(first + last) >>> 1]);
            double trough = unit * 0.75;
            mouth = trough + unit * (1 + ValueNoise.at(salt + 11, v.x[tip], v.z[tip]));
            double run = Math.min(length * 0.5 - mouth, unit * (3 + 3 * ValueNoise.at(salt + 13, v.x[tip], v.z[tip])));
            if (end < trough) {
                rise(out, base, ground, radial, Planform.smooth(1 - end / trough), mouth - end, BlockSample.BANK);
                return;
            }
            fullness = Planform.smooth((end - mouth) / run);
        }

        double bank = bank(reader, q, t, x, z, first, last, at, width);
        double bend = Math.abs(bank);
        double wave = ValueNoise.at(salt + 17, at / Math.max(9, 3 * width), 0);
        double span = pond ? 0.78 : 0.60 + 0.24 * wave + 0.21 * bend;
        double side = Math.min(1, span + 0.27 * bank);
        double half = RiverSection.halfWidth(width, reader.rp.minHalfWidth);
        double reach = fullness == 0 ? 0 : Math.max(Math.min(half, 1.05), half * side * Math.sqrt(fullness));
        double across = radial * half;
        if (across >= reach) {
            double distance = Math.max(across - reach, mouth - end);
            dry(out, base, level, distance, BlockSample.WETLAND);
            return;
        }

        if (marking) return;
        // The deepest part follows the outside of the turn. The inside shelves carry one block of water.
        double offset = across / reach - 0.3 * bank;
        double cut = Math.max(0, RiverSection.depth(v, q, t) - 1) + 1.25 * bend + 0.3 * wave;
        int depth = 1 + (int) Math.round(fullness * cut * Math.max(0, 1 - offset * offset));
        out.height = out.bed = level - Math.min(WidthLaw.MAX_DEPTH_BLOCKS, depth);
        out.correction = out.height - base;
    }

    /** The solve has stored the open width of the loop at every point. The reader only keeps that water whole. */
    private static void crescent(FluvialReader r, int q, double t, int x, int z, double base, double ground, double radial,
                                 BlockSample out, boolean marking, int first, int last, double at) {
        double half = RiverSection.halfWidth(out.channelWidth, r.rp.minHalfWidth);
        if (out.channelWidth < OPEN) {
            double silted = 1 - out.channelWidth / OPEN;
            rise(out, base, ground, radial, Planform.smooth(silted), mouth(r, first, last, at), silted > 0.5 ? BlockSample.BANK : BlockSample.WETLAND);
            return;
        }
        if (!wet(r, q, t, x, z, first, last, at, half)) {
            dry(out, base, out.water, Math.max(0, radial * half - half + Math.sqrt(0.5)), BlockSample.WETLAND);
            return;
        }
        if (marking) return;
        double bank = bank(r, q, t, x, z, first, last, at, out.channelWidth);
        double offset = radial - 0.32 * bank;
        double cut = Math.max(0, RiverSection.depth(r.v, q, t) - 1) + 0.5 + bank;
        double depth = 1 + Math.round(Math.max(0, cut) * Math.max(0, 1 - offset * offset));
        out.height = out.bed = out.water - Math.min(WidthLaw.MAX_DEPTH_BLOCKS, depth);
        out.correction = out.height - base;
    }

    /** Blocks along the line from closed ground to the nearest open water. */
    private static double mouth(FluvialReader r, int first, int last, double at) {
        var v = r.v;
        int step = at <= 0.5 * r.arcAt[last] ? 1 : -1;
        for (int i = step > 0 ? first : last; i >= first && i <= last; i += step) {
            if (v.width[i] < OPEN || (r.arcAt[i] - at) * step < 0) continue;
            int before = i - step;
            if (before < first || before > last || v.width[before] >= OPEN) return Math.abs(r.arcAt[i] - at);
            double share = (OPEN - v.width[before]) / ((double) v.width[i] - v.width[before]);
            return Math.max(0, Math.abs(r.arcAt[before] - at + share * (r.arcAt[i] - r.arcAt[before])));
        }
        return r.arcAt[last];
    }

    // Four columns that share one wet corner stay together. So the water is two blocks wide in both directions everywhere, also
    // where it ends and in the neck of a slanting stretch.
    private static boolean wet(FluvialReader r, int q, double t, int x, int z, int first, int last, double at, double half) {
        double dx = x - r.v.x[q] - t * ((double) r.v.x[q + 1] - r.v.x[q]);
        double dz = z - r.v.z[q] - t * ((double) r.v.z[q + 1] - r.v.z[q]);
        double sx = dx >= 0 ? -0.5 : 0.5, sz = dz >= 0 ? -0.5 : 0.5;
        for (int i = 0; i < 4; i++) {
            double a = x + ((i & 1) == 0 ? sx : -sx);
            double b = z + ((i & 2) == 0 ? sz : -sz);
            if (square(r, q, a, b)) return true;
            // A corner across a bend may belong to either adjoining chord.
            if (q > first && at - r.arcAt[q] <= half + 1 && square(r, q - 1, a, b)) return true;
            if (q + 1 < last && r.arcAt[q + 1] - at <= half + 1 && square(r, q + 1, a, b)) return true;
        }
        return false;
    }

    private static boolean square(FluvialReader r, int q, double x, double z) {
        var v = r.v;
        double dx = x - v.x[q], dz = z - v.z[q];
        double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
        double t = ColumnComposer.projectionT(dx, dz, ex, ez, ex * ex + ez * ez);
        double width = RiverSection.width(v, q, t);
        if (width < OPEN) return false;
        dx -= t * ex;
        dz -= t * ez;
        double room = 0.5 * width - Math.sqrt(0.5);
        if (!(dx * dx + dz * dz <= room * room)) return false;
        if (!r.rp.gradedFills) return true;
        // On a taper the four centres project to different widths. A corner
        // can be open even though the upstream centre is already silted.
        int a = (int) Math.floor(x), b = (int) Math.floor(z);
        return open(v, q, a, b) && open(v, q, a + 1, b) && open(v, q, a, b + 1) && open(v, q, a + 1, b + 1);
    }

    private static boolean open(ChannelVectors v, int q, int x, int z) {
        double t = ChannelBanks.parameterOn(v, q, x, z);
        double width = RiverSection.width(v, q, t);
        if (width < OPEN) return false;
        double dx = x - (double) v.x[q] - t * ((double) v.x[q + 1] - v.x[q]);
        double dz = z - (double) v.z[q] - t * ((double) v.z[q + 1] - v.z[q]);
        return dx * dx + dz * dz < 0.25 * width * width;
    }

    // Ease the one-block depression into the saturated end without cutting below the seal.
    private static void rise(BlockSample out, double base, double ground, double radial, double share, double distance, byte landform) {
        double cut = Planform.smooth(2 * (1 - radial));
        dry(out, base, out.water + Math.max(0, ground - cut - out.water) * share, distance, landform);
    }

    private static void dry(BlockSample out, double base, double height, double distance, byte landform) {
        out.edgeLevel = out.water;
        out.bed = out.water = Double.NaN;
        out.waterSegment = -1;
        out.landform = landform;
        out.height = out.relative = height;
        out.correction = height - base;
        out.distanceToWater = distance;
    }

    // Positive on the outer bank. A reader without the bank-asymmetry field uses its stored chords.
    private static double bank(FluvialReader r, int q, double t, int x, int z, int first, int last, double at, double width) {
        if (r.bendAt != null) return r.bank(q, t, x, z) / r.rp.bendAsymmetry;
        ChannelVectors v = r.v;
        int a = q, b = q + 1;
        while (a > first && at - r.arcAt[a] < width) a--;
        while (b < last && r.arcAt[b] - at < width) b++;
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        double px = v.x[q] + t * dx, pz = v.z[q] + t * dz;
        double ax = px - v.x[a], az = pz - v.z[a], bx = v.x[b] - px, bz = v.z[b] - pz;
        double scale = Math.sqrt((ax * ax + az * az) * (bx * bx + bz * bz));
        if (scale == 0) return 0;
        double turn = Math.clamp(3 * (ax * bz - az * bx) / scale, -1, 1);
        return -Math.signum(dx * (z - pz) - dz * (x - px)) * turn;
    }
}
