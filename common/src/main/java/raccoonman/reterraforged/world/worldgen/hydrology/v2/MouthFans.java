package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** One deposit per outlet. Positions belong to the toe of the short slope, in world blocks. */
final class MouthFans {
    static final int WORDS = 12, RUNOUT = 5, STREAM = 10;
    private static final int THICK = 6;
    // .35 R of offset and at most .35 R of disturbance beyond the long axis.
    private static final int LEAST_RADIUS = 25, MAX_RADIUS = 130, LIMIT = 221;
    /** Blocks in a deposit for each block of thickness and each square block of its radius, the mean of 270 deposits. */
    static final double BODY = .86;
    /** Share of a river's sand that waves and tide leave before its mouth, set so that the usual sand for a width gives {@link #size} 1. */
    private static final double KEPT = .006;
    private static final double MOST_THICK = 4.5;
    final int[] words;
    private final Fan[] fans;
    private final long[] continuing;

    MouthFans(int[] words, ChannelVectors rivers) {
        if (words.length % WORDS != 0) throw new IllegalArgumentException("incomplete sea fan");
        this.words = words;
        fans = new Fan[words.length / WORDS];
        continuing = new long[Math.ceilDiv(rivers.streamCount, Long.SIZE)];
        for (int i = 0; i < fans.length; i++) {
            int at = i * WORDS;
            int stream = words[at + STREAM];
            if (stream < 0 || stream >= rivers.streamCount || i > 0 && words[at] < words[at - WORDS]) {
                throw new IllegalArgumentException("sea fan order or stream");
            }
            fans[i] = new Fan(words, at, RiverEdges.key(rivers, rivers.start[stream]));
            if (fans[i].runout > 0) continuing[stream >>> 6] |= 1L << stream;
        }
    }

    long bytes() {
        // One fan and up to three tongues, each aligned separately.
        return 32 + AdaptiveLeaves.arrayBytes(4L * words.length) + AdaptiveLeaves.arrayBytes(8L * fans.length)
            + 240L * fans.length + 8L + AdaptiveLeaves.arrayBytes(8L * continuing.length);
    }

    boolean continues(int stream) {
        int word = stream >>> 6;
        return word < continuing.length && (continuing[word] & 1L << stream) != 0;
    }

    static double smooth(double t) {
        return t <= 0 ? 0 : t >= 1 ? 1 : t * t * (3 - 2 * t);
    }

    static double noise(int seed, double x, double z) {
        return (2 * ShoreCurve.noise(seed + 1559, x, z, 16) + ShoreCurve.noise(seed + 1613, x, z, 8)) / 3;
    }

    private static int bits(double x) { return Float.floatToIntBits((float) x); }

    static int[] record(int stream, int x, int z, double heading, double width, int seed) {
        return record(stream, x, z, heading, width, seed, 0);
    }

    static int[] record(int stream, int x, int z, double heading, double width, int seed, double runout) {
        return sized(stream, x, z, heading, width, seed, runout, 1);
    }

    /** @param sand blocks that the river has brought. With too few for a deposit only the runout is recorded */
    static int[] record(int stream, int x, int z, double heading, double width, int seed, double runout, double sand) {
        return sized(stream, x, z, heading, width, seed, runout, size(width, sand));
    }

    private static int[] sized(int stream, int x, int z, double heading, double width, int seed, double runout, double size) {
        double radius = radius(width) * (size > 0 ? size : 1), thickness = thickness(width) * size;
        return new int[]{x, z, bits(StrictMath.cos(heading)), bits(StrictMath.sin(heading)), bits(radius), bits(runout),
            bits(thickness), 0, 0, seed, stream, 0};
    }

    /** The same record without its deposit. Only the runout is left. */
    static int[] bare(int[] record) {
        int[] bare = record.clone();
        bare[THICK] = bits(0);
        return bare;
    }

    // The jet of a river spreads over so many of its widths before it drops what it carries.
    private static double radius(double width) { return Math.clamp(1.4 * width, LEAST_RADIUS, MAX_RADIUS); }

    private static double thickness(double width) {
        return 1 + .4 * Math.clamp((width - 16) / 14, 0, 1)
            + .6 * Math.clamp((width - 30) / 26, 0, 1) + .5 * Math.clamp((width - 56) / 44, 0, 1);
    }

    /**
     * The size of a deposit in every direction against that of a river with the usual sand for its width.
     *
     * @param sand blocks that the river has brought
     * @return 0 where the deposit would be less than a block thick
     */
    static double size(double width, double sand) {
        double radius = radius(width), thickness = thickness(width);
        double size = StrictMath.cbrt(KEPT * sand / (BODY * thickness * radius * radius));
        if (!(size * thickness >= 1 && size * radius >= LEAST_RADIUS)) return 0;
        return Math.min(size, Math.min(MAX_RADIUS / radius, MOST_THICK / thickness));
    }

    // The angle spans both flanks. Keep trigonometry out of the column reader.
    private record Tongue(double dx, double dz, double flank) {
        static Tongue at(double angle, double width) {
            double a = StrictMath.toRadians(angle);
            return new Tongue(StrictMath.cos(a), StrictMath.sin(a), 1 - StrictMath.cos(StrictMath.toRadians(.5 * width)));
        }

        double weight(double u, double v) {
            return smooth(1 - (1 - u * dx - v * dz) / flank);
        }
    }

    // Only a column inside a tongue needs these fields. Adjacent columns share the same
    // immutable reader, often the same ocean rectangle and six of the nine margin queries.
    static final class Work {
        static final long BYTES = 96 + 3 * 64 + 2 * AdaptiveLeaves.arrayBytes(16 * 8) + AdaptiveLeaves.arrayBytes(64 * 8);
        final RiverBedRelief.Field broad = new RiverBedRelief.Field(0, 60);
        final RiverBedRelief.Field middle = new RiverBedRelief.Field(0, 25);
        final RiverBedRelief.Field fine = new RiverBedRelief.Field(0, 11);
        final long[] keys = new long[16];
        final double[] weights = new double[16];
        final long[] coast = new long[64];
        Object owner;
        int valid, mapped, west, east, north, south;

        void bind(FluvialReader reader) {
            if (owner == reader.identity) return;
            owner = reader.identity;
            valid = mapped = 0;
            west = Integer.MAX_VALUE;
            east = Integer.MIN_VALUE;
        }
    }

    private static final class Fan {
        final int x, z, seed, stream;
        final double dx, dz, radius, height, runout;
        final Tongue main, second, third;

        Fan(int[] data, int at, int key) {
            x = data[at];
            z = data[at + 1];
            dx = Float.intBitsToFloat(data[at + 2]);
            dz = Float.intBitsToFloat(data[at + 3]);
            radius = Float.intBitsToFloat(data[at + 4]);
            runout = Float.intBitsToFloat(data[at + RUNOUT]);
            height = Float.intBitsToFloat(data[at + THICK]);
            seed = data[at + 9];
            stream = data[at + STREAM];
            // A river's own cut keeps its runout without any deposit.
            if (!(Math.abs(dx * dx + dz * dz - 1) < 1e-6 && radius >= LEAST_RADIUS && radius <= MAX_RADIUS
                    && (height >= 1 || height == 0 && runout > 0) && height <= MOST_THICK && runout >= 0 && Double.isFinite(runout))) {
                throw new IllegalArgumentException("sea fan geometry");
            }
            double hand = (key & 1) == 0 ? 1 : -1;
            double angle = 22 * ValueNoise.at(seed, key, 0) - 11;
            main = Tongue.at(angle, 58 + 12 * ValueNoise.at(seed, key, 1));
            second = Tongue.at(angle + hand * (40 + 16 * ValueNoise.at(seed, key, 2)), 50 + 14 * ValueNoise.at(seed, key, 3));
            third = radius < 40 ? null : Tongue.at(angle - hand * (42 + 21 * ValueNoise.at(seed, key, 4)),
                40 + 16 * ValueNoise.at(seed, key, 5));
        }

        private double reach(double along, double across) {
            double r = Math.sqrt(along * along + across * across);
            if (r <= .25) return 1;
            double u = along / r, v = across / r;
            double spread = Math.max(.60 * main.weight(u, v), .35 * second.weight(u, v));
            if (third != null) spread = Math.max(spread, .15 * third.weight(u, v));
            // Share one broad body near the lip. Only its rim separates into tongues.
            return 1 - (.60 - spread) * smooth((r - .25) / .7);
        }

        double lift(int bx, int bz, BlockSample out) {
            if (height == 0) return 0;
            double u = ((double) bx - x) / radius, v = ((double) bz - z) / radius;
            double along = u * dx + v * dz;
            double across = v * dx - u * dz;
            double a = along - .35, b = across / .8;
            double m = Math.sqrt(a * a + b * b);
            if (m >= 1.35) return 0;
            double reach = reach(along, across);
            m /= reach;
            if (m >= 1.35) return 0;
            double p = .866 * bx + .5 * bz, q = .866 * bz - .5 * bx;
            if (out != null && out.seaFan == null) out.seaFan = new Work();
            Work work = out == null ? null : out.seaFan;
            double broad = work == null ? ShoreCurve.noise(seed + 1559, p, q, 60) : work.broad.sample(seed + 1559, p, q);
            double middle = work == null ? ShoreCurve.noise(seed + 1613, p, q, 25) : work.middle.sample(seed + 1613, p, q);
            double small = work == null ? ShoreCurve.noise(seed + 1627, p, q, 11) : work.fine.sample(seed + 1627, p, q);
            double rim = .20 * broad + .12 * middle + .06 * small;
            // On a flank the fall of the floor can cancel the lift for a whole row of blocks.
            // Move the contours together, leaving the central thickness and the survey box fixed.
            double flank = smooth(Math.abs(across) * 4);
            if (flank > 0) {
                double u45 = ShoreCurve.noise(seed + 1663, q, -p, 45);
                double u20 = ShoreCurve.noise(seed + 1667, q, -p, 20);
                double u9 = ShoreCurve.noise(seed + 1669, .6 * bx - .8 * bz, .8 * bx + .6 * bz, 9);
                rim += flank * (.075 * u45 + .085 * u20 + .115 * u9);
            }
            double inward = 1 - m - Math.clamp(rim, -.35, .35);
            double feather = smooth(inward * radius * reach / Math.clamp(.18 * radius, 10, 20));
            return (height + .20 * middle + .15 * small) * smooth(inward / .65) * feather;
        }

        boolean owns(FluvialReader reader, int x, int z, BlockSample out) {
            if (runout == 0) return false;
            DeltaColumns d = reader.v.deltas;
            int cell = d.cellAt(x, z, out);
            if (cell < 0 || d.cellMouths() == null) return false;
            int m = d.cellMouths()[cell];
            int end = reader.v.start[stream + 1] - 1;
            return m >= 0 && d.mouths()[2 * m] == Math.round(reader.v.x[end])
                && d.mouths()[2 * m + 1] == Math.round(reader.v.z[end]);
        }
    }

    // Lose a section's lift over one width before the last two widths of the outlet.
    private static double immersion(FluvialReader r, int stream, int q, double t, double water) {
        var v = r.v;
        // Plans and cuts read the river's own section, before anything of a mouth is known. The floor pass reads the ends of MouthSurvey.
        if (v.deltas == null && v.fans == null && v.tapers == null) return 0;
        if (water != r.h.seaLevel || v.end[stream] != ChannelVectors.END_OCEAN) return 0;
        int end = v.start[stream + 1] - 1;
        double width = Math.max(8, v.width[end]);
        double back = r.arcAt[end] - r.arcAt[q] - t * (r.arcAt[q + 1] - r.arcAt[q]);
        return back >= 3 * width ? 0 : back <= 2 * width ? 1 : smooth(3 - back / width);
    }

    static double submerged(FluvialReader r, int stream, int q, double t, int x, int z,
                            double water, double floor, double bed) {
        double share = immersion(r, stream, q, t, water);
        if (share == 0) return bed;
        if (r.v.fans != null) floor += r.v.fans.lift(x, z, floor, water);
        if (floor >= bed) return bed;
        return share == 1 ? floor : bed + (floor - bed) * share;
    }

    static boolean needsFloor(FluvialReader r, int q, double t) {
        return immersion(r, r.streamOf(q), q, t, r.effectiveLevel(q, t)) > 0;
    }

    // Dry gravel can stand on a bank, but a crest held up only by the section has no footing at sea.
    static void bank(FluvialReader r, int x, int z, double base, double floor, int q, double t, double water, BlockSample out) {
        if (out.seal > water || out.height != water) return;
        double share = immersion(r, out.stream, q, t, water);
        if (share == 0 || r.v.deltas != null && r.v.deltas.at(x, z, out) != 0
                || r.adaptiveFacts.blockFacts().column(x, z) != null) return;
        double bed = share == 1 ? floor : water + (floor - water) * share;
        if (bed >= water) return;
        out.height = out.bed = out.relative = bed;
        out.correction = bed - base;
        out.water = water;
        out.landform = BlockSample.SEA;
        out.columnClass = 0;
        out.stream = out.bankSegment = -1;
        out.channelWidth = out.edgeLevel = Double.NaN;
        out.seal = Double.NEGATIVE_INFINITY;
        // The usual SEA pass adds the local fan once, after exact columns and deltas.
    }

    double lift(int x, int z, double floor, double sea) {
        return lift(x, z, floor, sea, null);
    }

    private double lift(int x, int z, double floor, double sea, BlockSample out) {
        double room = sea - 1.5 - floor;
        if (!(room > 0) || x < fans[0].x - (double) LIMIT || x > fans[fans.length - 1].x + (double) LIMIT) return 0;
        double sum = 0, squares = 0;
        for (int i = first(x); i < fans.length && fans[i].x <= x + LIMIT; i++) {
            Fan fan = fans[i];
            if (Math.abs((double) fan.z - z) >= 1.70 * fan.radius) continue;
            // The ellipse extends at most 1.35 + .35 radii. Allow for the stored unit vector tolerance.
            if (Math.abs((double) fan.x - x) > 1.701 * fan.radius) continue;
            double rise = fan.lift(x, z, out);
            squares += rise * rise;
            sum += rise;
        }
        return sum == 0 ? 0 : Math.min(room, squares / sum);
    }

    private int first(int x) {
        int lo = 0, hi = fans.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (fans[mid].x < x - LIMIT) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    // The beach pass raises an ordinary shoal into sand. Give the shoal its
    // wave before that rise, leaving actual dry ground and the cut intact.
    private void sand(FluvialReader reader, int x, int z, double base, BlockSample out) {
        double depth = reader.h.seaLevel - out.height;
        if (!(depth > 0 && depth < 1.25) || out.absolute || out.correction != 0 || Double.isFinite(out.floor)
                || out.lake >= 0 || out.relict >= 0 || out.stream >= 0
                || reader.v.deltas == null || reader.v.deltas.at(x, z, out) != 0) return;
        double retreat = 0;
        for (int i = first(x); i < fans.length && fans[i].x <= x + LIMIT; i++) {
            Fan f = fans[i];
            if (f.runout == 0) continue;
            double dx = x - (double) f.x, dz = z - (double) f.z;
            double room = Math.min(f.runout, f.radius) - Math.hypot(dx, dz);
            if (room <= 0) continue;
            double arc = dx * f.dx + dz * f.dz;
            int key = RiverEdges.key(reader.v, reader.v.start[f.stream]);
            double wave = RiverEdges.swing(dz * f.dx > dx * f.dz, arc, key, 16);
            // Map both signs to scour. Keep the swing through the middle:
            // a linear half-amplitude shift rounds a whole low spit to one row.
            double swing = smooth(.5 + wave / 5);
            retreat = Math.max(retreat, smooth(room / 8) * 2.5 * swing);
        }
        if (retreat == 0) return;
        // The ordinary beach lift fades out over a quarter block of correction.
        // Spend at most half of it on the shallow skirt, fading at both ends.
        double scour = .05 * retreat * smooth(depth / .3) * smooth((1.25 - depth) / .45);
        out.height = out.relative = out.bed = out.height - scour;
        out.correction = out.height - base;
    }

    void place(FluvialReader reader, int x, int z, double base, BlockSample out) {
        if (!out.owned || out.exactColumn != null || out.atLake() || !Double.isFinite(out.water)) return;
        boolean river = out.landform == BlockSample.CHANNEL;
        if (!river && out.landform != BlockSample.SEA && out.landform != BlockSample.DELTA_ARM) return;
        if (reader.v.deltas != null && out.deltaCell >= 0) {
            int kind = DeltaColumns.kind(reader.v.deltas.at(x, z, out));
            if (kind == DeltaColumns.ARM || kind == DeltaColumns.OPEN) {
                for (int i = first(x); i < fans.length && fans[i].x <= x + LIMIT; i++) {
                    Fan fan = fans[i];
                    if (fan.runout == 0 || river && out.stream != fan.stream || !fan.owns(reader, x, z, out)) continue;
                    MouthSeam.bed(reader, fan.stream, fan.runout, fan.x, fan.z, x, z, base, out);
                    break;
                }
            }
        }
        if (river) return;
        if (out.landform == BlockSample.SEA && out.height > reader.h.seaLevel - 1.5) {
            sand(reader, x, z, base, out);
            return;
        }
        double rise = lift(x, z, out.height, Math.min(reader.h.seaLevel, DeltaColumns.seaTop(reader.h.seaLevel)), out);
        if (rise <= 0) return;
        out.seaFan.bind(reader);
        double share = weight(reader, x, z, out);
        if (share <= 0) return;
        double border = border(reader, x, z, out.seaFan);
        if (border == 0) return;
        rise *= share * border * margin(reader, x, z, out);
        if (rise <= 0) return;
        out.height += rise;
        out.bed = out.height;
        out.correction = out.height - base;
        out.absolute = true;
    }

    private double weight(FluvialReader r, int x, int z, BlockSample out) {
        Work work = out.seaFan;
        int i = (x & 3) + 4 * (z & 3);
        long key = (long) x << 32 | (z & 0xffffffffL);
        if ((work.valid & 1 << i) == 0 || work.keys[i] != key) {
            work.weights[i] = share(r, x, z, out);
            work.keys[i] = key;
            work.valid |= 1 << i;
        }
        return work.weights[i];
    }

    // The final width of a cut joins the same capped shelf as the open sea.
    // Running river sections never enter here. Other arms keep their own floors.
    private double share(FluvialReader reader, int x, int z, BlockSample out) {
        if (reader.adaptiveFacts.blockFacts().column(x, z) != null) return 0;
        short code = reader.v.deltas == null ? 0 : reader.v.deltas.at(x, z, out);
        if (code == 0 || DeltaColumns.kind(code) == DeltaColumns.LAND && DeltaColumns.aboveSea(code) < 0) return 1;
        if (DeltaColumns.kind(code) != DeltaColumns.ARM && DeltaColumns.kind(code) != DeltaColumns.OPEN) return 0;
        for (int i = first(x); i < fans.length && fans[i].x <= x + LIMIT; i++) {
            Fan f = fans[i];
            if (f.owns(reader, x, z, out)) return smooth(1 + ((x - f.x) * f.dx + (z - f.z) * f.dz) / f.runout);
        }
        return 0;
    }

    // A submerged LAND column is part of the continuous substrate, including the last graded row.
    private double margin(FluvialReader reader, int x, int z, BlockSample out) {
        if (out.ringSegment >= 0) return .5;
        double weight = 1;
        for (int j = -1; j <= 1; j++) {
            for (int i = -1; i <= 1; i++) {
                if ((i | j) == 0) continue;
                if (weight(reader, x + i, z + j, out) == 0) {
                    if (i == 0 || j == 0) return .5;
                    weight = smooth(Math.sqrt(.5));
                }
            }
        }
        return weight;
    }

    // Distance to the closest edge of an unowned nearest-node cell, including diagonal corners.
    static double border(FluvialReader reader, int x, int z) {
        return border(reader, x, z, null);
    }

    private static double border(FluvialReader reader, int x, int z, Work work) {
        var h = reader.h;
        double u = (x - h.originX) * reader.invSpacing, v = (z - h.originZ) * reader.invSpacing;
        double span = 32 * reader.invSpacing + .5, best = 32 * 32;
        int nx = (int) Math.floor(u + .5), nz = (int) Math.floor(v + .5);
        int west = (int) Math.ceil(u - span), east = (int) Math.floor(u + span);
        int north = (int) Math.ceil(v - span), south = (int) Math.floor(v + span);
        if (work != null && west >= work.west && east <= work.east && north >= work.north && south <= work.south) return 1;
        boolean clear = true;
        for (int j = north; j <= south; j++) {
            for (int word = west >> 5; word <= east >> 5; word++) {
                int first = word << 5;
                long flags = coast(reader, work, first, j);
                int bits = (int) flags & (-1 << Math.max(0, west - first)) & (-1 >>> Math.max(0, first + 31 - east));
                if (bits == 0) continue;
                clear = false;
                int centre = nx - first;
                if (j == nz && centre >= 0 && centre < 32 && (flags & 1L << (32 + centre)) != 0) return 0;
                // All these cells have the same z distance. Only the closest on each side can win.
                int left = centre < 0 ? 0 : bits & (-1 >>> Math.max(0, 31 - centre));
                int right = bits ^ left;
                double distance = left == 0 ? Double.POSITIVE_INFINITY
                    : Math.abs(first + 31 - Integer.numberOfLeadingZeros(left) - u);
                if (right != 0) distance = Math.min(distance, Math.abs(first + Integer.numberOfTrailingZeros(right) - u));
                double dx = Math.max(0, distance - .5) * h.spacing;
                double dz = Math.max(0, Math.abs(j - v) - .5) * h.spacing;
                best = Math.min(best, dx * dx + dz * dz);
                if (best <= 64) return 0;
            }
        }
        if (clear && work != null) {
            work.west = west;
            work.east = east;
            work.north = north;
            work.south = south;
        }
        return smooth((Math.sqrt(best) - 8) / 24);
    }

    // Two aligned words per row, sixteen rows. A larger stencil simply visits more words.
    private static long coast(FluvialReader reader, Work work, int first, int j) {
        if (work == null) return coastWord(reader, first, j);
        int slot = (j & 15) * 2 + ((first >> 5) & 1);
        long key = (long) first << 32 | (j & 0xffffffffL);
        if ((work.mapped & 1 << slot) == 0 || work.coast[2 * slot] != key) {
            work.coast[2 * slot + 1] = coastWord(reader, first, j);
            work.coast[2 * slot] = key;
            work.mapped |= 1 << slot;
        }
        return work.coast[2 * slot + 1];
    }

    // The low bits mark everything except owned ocean. The high bits keep the nearest-node
    // ocean test separate. A 32-node word never straddles a 128-node tile boundary.
    private static long coastWord(FluvialReader reader, int first, int j) {
        if (first < 0 || first >= reader.h.width || j < 0 || j >= reader.h.height) return -1L;
        var tile = reader.tiles.tile(first / StoredForm.TILE, j / StoredForm.TILE);
        if (tile == null) return -1L;
        int p = (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE
            + first % StoredForm.TILE + StoredForm.APRON_LO;
        long bits = -1L;
        int count = Math.min(32, reader.h.width - first);
        for (int i = 0; i < count; i++) {
            int flags = tile.flags[p + i];
            if ((flags & StoredForm.OCEAN) == 0) continue;
            bits &= ~(1L << (32 + i));
            if ((flags & StoredForm.OWNED) != 0) bits &= ~(1L << i);
        }
        return bits;
    }
}
