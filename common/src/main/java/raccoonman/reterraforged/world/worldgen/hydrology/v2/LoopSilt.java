package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Fill inside the old footprint. The former rim still seals the water at the stored level. */
final class LoopSilt {
    private LoopSilt() {}

    static boolean stillReach(FluvialReader reader, int stream) {
        ChannelVectors v = reader.v;
        if (stream < 0 || v.kind == null) return false;
        if (v.kind[stream] == ChannelVectors.KIND_WETLAND) return !v.isDry(stream);
        if (v.kind[stream] != ChannelVectors.KIND_OXBOW) return false;
        // Springs and holes in a dry bed also carry the oxbow mark. Neither has two former river mouths.
        if (v.parent[stream] >= 0 && v.kind[v.parent[stream]] == ChannelVectors.KIND_DRY_RIVER) return false;
        int first = v.start[stream], last = v.start[stream + 1] - 1;
        return reader.arcAt[last] >= 6 * Math.min(v.width[first], v.width[last]);
    }

    static void place(FluvialReader reader, int x, int z, double base, double ground, int q, double t, double radial,
                      BlockSample out) {
        ChannelVectors v = reader.v;
        int stream = out.stream;
        if (!stillReach(reader, stream)) return;
        int first = v.start[stream], last = v.start[stream + 1] - 1;
        double[] arc = reader.arcAt;
        double length = arc[last];
        double at = arc[q] + t * (arc[q + 1] - arc[q]);
        double width = out.channelWidth;
        boolean pond = v.kind[stream] == ChannelVectors.KIND_WETLAND;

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
                // Ease the one-block depression into the saturated end without cutting below the seal.
                double cut = Planform.smooth(2 * (1 - radial));
                double rise = Math.max(0, ground - cut - level) * Planform.smooth(1 - end / trough);
                dry(out, base, level + rise, mouth - end, BlockSample.BANK);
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

        // The deepest part follows the outside of the turn. The inside shelves carry one block of water.
        double offset = across / reach - 0.3 * bank;
        double cut = Math.max(0, RiverSection.depth(v, q, t) - 1) + 1.25 * bend + 0.3 * wave;
        int depth = 1 + (int) Math.round(fullness * cut * Math.max(0, 1 - offset * offset));
        out.height = out.bed = level - Math.min(WidthLaw.MAX_DEPTH_BLOCKS, depth);
        out.correction = out.height - base;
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
