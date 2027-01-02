package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A retreat can dry a column but cannot transfer its water to a second, higher reach. */
final class RiverChoice {
    private static final long INDEX = Long.MIN_VALUE;
    int segment;
    double parameter, ratio, width;
    private double rank, offset, reach, bankDistance, bankT, bankWidth;
    private int bank;
    private boolean near;
    private Index index;
    private RecessBanks candidates;
    private RiverEdges section;
    private boolean ready, expanded;

    RiverChoice begin() {
        near = expanded = false;
        rank = Double.POSITIVE_INFINITY;
        bankDistance = 3;
        segment = bank = -1;
        ratio = 1;
        return this;
    }

    void offer(FluvialReader r, int q, int x, int z) {
        offer(r, q, x, z, null, null, 0);
    }

    // The tangent bound subtracts the full extent. Even a widening chord
    // must beat the winning normalised distance before it can take over.
    boolean competes(double leastEdge, double widestHalf) {
        return leastEdge < 0 && (rank >= 1 || leastEdge < (rank - 1) * widestHalf);
    }

    private void offer(FluvialReader r, int q, int x, int z, RecessBanks banks, RingProjections rings, int slot) {
        ChannelVectors v = r.v;
        double ax = v.x[q], az = v.z[q], dx = v.x[q + 1] - ax, dz = v.z[q + 1] - az;
        if (dx == 0 && dz == 0 && r.repeated(q)) return;
        double rx = x - ax, rz = z - az;
        double t = ColumnComposer.projectionT(rx, rz, dx, dz, dx * dx + dz * dz);
        double px = ax + t * dx - x, pz = az + t * dz - z;
        double d = Math.sqrt(px * px + pz * pz);
        double w = RiverSection.width(v, q, t);
        double half = RiverSection.halfWidth(w, r.rp.minHalfWidth);
        double nd = d / half;
        if (banks == null && nd >= rank) return;
        double extent = RiverEdges.active(r, q) ? RiverEdges.extent(r, q, w) : 0;
        if (d - half >= 3 + extent) return;
        near = true;
        boolean outside = d >= half + extent;
        if (banks == null && outside) return;
        boolean right = dx == 0 && dz == 0 ? RiverSection.right(r, q, x, z) : dx * rz >= dz * rx;
        double signed = right ? d : -d;
        if (banks != null) banks.add(q, t, signed, w, extent);
        if (outside || nd >= rank) return;
        if (rings != null) rings.save(slot, q, x, z, t, w, nd, signed, extent);
        consider(q, t, w, nd, signed, extent);
    }

    private void bank(FluvialReader r, RiverEdges edges, int x, int z, int q, double t, double signed, double w, double extent) {
        double raw = Math.abs(signed) - RiverSection.halfWidth(w, r.rp.minHalfWidth);
        boolean taper = extent > 0 && r.v.tapers != null && r.v.tapers[r.streamOf(q)] != 0;
        if (!taper && raw > extent + 1e-6 + bankDistance) return;
        double dry = Math.max(0, extent == 0 ? raw : edges.pointDistance(r, q, t, signed, x, z));
        if (dry < bankDistance) {
            bankDistance = dry;
            bankT = t;
            bankWidth = w;
            bank = q;
        }
    }

    // Match the strip's first zero-distance bank even where the face vote
    // left a point inside an overlapping chord dry.
    private RiverChoice recess(FluvialReader r, int x, int z, Index full) {
        if (!near || r.v.table == null) return null;
        RiverEdges edges = section;
        RiverChoice pick = edges.adjacent.begin();
        if (full != null) {
            Square square = full.square(r, x, z);
            if (square == null || !square.cut) return null;
            RecessBanks banks = startBanks();
            for (int i = 0; i < square.possible; i++) {
                int q = square.banks[i];
                if (q == segment && pick != this) banks.add(q, parameter, offset, width, reach);
                else pick.offer(r, q, x, z, banks, null, 0);
            }
        }
        if (candidates == null || candidates.count == 0) return null;
        double limit = candidates.opening(r, x, z);
        if (limit <= 0) return null;
        pick.bankDistance = limit;
        candidates.closest(r, edges, x, z, pick);
        if (pick.bank < 0) return null;
        return candidates.count == 1 || pick.bankDistance < RiverSection.recess(r, pick.bank, pick.bankT, x, z, pick.bankWidth)
            ? pick : null;
    }

    void consider(int q, double t, double w, double nd, double signed, double extent) {
        // The original rank decides ownership even if the winning bank retreats.
        if (nd >= rank) return;
        near = true;
        rank = nd;
        segment = q;
        parameter = t;
        width = w;
        offset = signed;
        reach = extent;
    }

    // The signed offset retains the exact numerator of rank.
    void projected(FluvialReader r, int q, double t, double signed) {
        double w = RiverSection.width(r.v, q, t);
        consider(q, t, w, Math.abs(signed) / RiverSection.halfWidth(w, r.rp.minHalfWidth), signed,
            RiverEdges.active(r, q) ? RiverEdges.extent(r, q, w) : 0);
    }

    private void bind(RiverEdges section) {
        this.section = section;
        ready = false;
    }

    /** Whether the banks alone decide. Where they have been moved the neighbours have a word too. */
    private boolean resolve(FluvialReader r, RiverEdges section, int x, int z) {
        bind(section);
        expanded = segment >= 0 && reach > 0 && rank >= 1;
        if (segment < 0) return true;
        if (reach == 0) ratio = rank;
        else if (section.warp(r, segment, parameter, x, z)) ratio = Math.min(1, section.ratio(section.warpedOffset));
        else if (banks(r).distance(offset) < 0) ratio = Math.min(Math.nextDown(1.0), section.ratio(offset));
        if (ratio < 1 && r.rp.softWaters) {
            double pull = EndPools.pull(r, r.streamOf(segment), segment, parameter, x, z);
            if (pull > 0) ratio = Math.min(1, rank / (1 - pull));
        }
        return reach == 0;
    }

    RiverEdges banks(FluvialReader r) {
        if (!ready) {
            section.read(r, segment, parameter);
            ready = true;
        }
        return section;
    }

    boolean expansion() { return expanded; }

    /** The answer of an earlier visit to the same column. {@code vote} as in {@link RiverEdges#barVote}. */
    double replay(FluvialReader r, BlockSample out, int chord, double t, double value, byte vote) {
        begin();
        segment = Math.abs(chord) - 1;
        parameter = t;
        expanded = chord < 0;
        if (value >= 1) return 1;
        bind(ChannelWindow.edges(out));
        if (vote != 0) banks(r).barVote = vote;
        width = RiverSection.width(r.v, segment, t);
        ratio = value;
        return publish(out);
    }

    double publish(BlockSample out) {
        if (ratio < 1) {
            out.waterSegment = segment;
            out.waterParameter = parameter;
            out.channelWidth = width;
        }
        return ratio;
    }

    // A window's partial list must not publish a walk in another column's name.
    double neighbor(FluvialReader r, int x, int z, BlockSample out, boolean all) {
        if (!near && ratio >= 1) return Double.NEGATIVE_INFINITY;
        int q = segment;
        double t = parameter;
        Square square = all && index != null ? index.cached(r, x, z) : null;
        long bit = 1L << Square.slot(x, z);
        if (square != null && (square.tested & bit) != 0) {
            if ((square.water & bit) == 0) return Double.NEGATIVE_INFINITY;
        } else if (ratio >= 1) {
            RiverChoice pick = recess(r, x, z, all ? index : null);
            // A wet recess can belong to a different chord. Keep its
            // parameter out of the memo of the original winner.
            if (pick == null) {
                if (square != null) square.tested |= bit;
                return Double.NEGATIVE_INFINITY;
            }
            q = pick.bank;
            t = pick.bankT;
        } else {
            var face = RiverSection.land(r, q, t, x, z, true, all ? out.bars : null, rank, out, true, this);
            boolean wet = face != DepositEdge.Face.LAND && face != DepositEdge.Face.BAR;
            // A gravel walk may have reused this square on another bank.
            if (square != null && square.contains(r, x, z)) {
                square.tested |= bit;
                if (wet) square.water |= bit;
            }
            if (!wet) return Double.NEGATIVE_INFINITY;
        }
        out.waterSegment = q;
        out.waterParameter = t;
        return r.effectiveLevel(q, t);
    }

    // A simultaneous face vote, made from unadjusted projections. Never
    // change ownership, borrow another stream's level or grow past H + A.
    RiverChoice shore(FluvialReader r, int x, int z, RiverEdges section, ChannelWindow window, BlockSample out, boolean all) {
        return shore(r, x, z, section, window, out, all, null);
    }

    RiverChoice shore(FluvialReader r, int x, int z, RiverEdges section, ChannelWindow window, BlockSample out, boolean all,
                      SealVotes votes) {
        if (resolve(r, section, x, z)) return this;
        double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
        if (Math.abs(rank - 1) * half > reach || !banks(r).moved(r, segment)) return this;
        boolean wet = ratio < 1;
        int stream = r.streamOf(segment);
        RingProjections rings = RingProjections.at(r, out);
        if (rings != null && all) {
            rings.remember(x, z, window == null ? INDEX : window.square(), wet ? stream : RingProjections.DRY);
        }
        int same = 0;
        for (int i = 0; i < 4; i++) {
            int nx = x + FluvialReader.OFFSET_X[i], nz = z + FluvialReader.OFFSET_Z[i];
            boolean water = rawStream(r, nx, nz, section, window, rings, votes) == stream;
            if (wet == water && ++same == 2) return this;
            if (i - same >= 2) {
                ratio = wet ? 1 : Math.nextDown(1.0);
                break;
            }
        }
        return this;
    }

    private static int rawStream(FluvialReader r, int x, int z, RiverEdges section,
                                 ChannelWindow window, RingProjections rings, SealVotes votes) {
        boolean covered = window != null && window.covers(x, z);
        long source = covered ? window.square() : INDEX;
        if (rings != null) {
            int hit = rings.face(x, z, source);
            if (hit != RingProjections.MISS) return hit;
        }
        RiverChoice face = section.adjacent.begin();
        if (covered) {
            window.project(r, x, z, face);
            if (votes != null && votes == window.seals(x, z)) votes.projected(x, z, face, face.offset);
        } else section.choice.project(r, x, z, face);
        if (face.segment >= 0) face.resolve(r, section.face(), x, z);
        int stream = face.ratio < 1 ? r.streamOf(face.segment) : RingProjections.DRY;
        if (rings != null) rings.remember(x, z, source, stream);
        return stream;
    }

    // Placement already settled the wet mask. Its winning chord is selected before
    // the banks move and before the four-face vote, neither of which changes owners.
    static RiverChoice tangent(FluvialReader r, int x, int z, BlockSample scratch) {
        RiverChoice pick = ChannelWindow.edges(scratch).choice.begin();
        pick.project(r, x, z, pick);
        return pick;
    }

    static RiverChoice scan(FluvialReader r, int x, int z, BlockSample scratch, boolean all) {
        return scan(r, x, z, scratch, all, null);
    }

    static RiverChoice scan(FluvialReader r, int x, int z, BlockSample scratch, boolean all, RingProjections rings) {
        return scan(r, x, z, scratch, all, rings, ChannelWindow.edges(scratch));
    }

    static RiverChoice walk(FluvialReader r, int x, int z, BlockSample scratch) {
        return scan(r, x, z, scratch, true, null, ChannelWindow.edges(scratch).walk());
    }

    private static RiverChoice scan(FluvialReader r, int x, int z, BlockSample scratch, boolean all,
                                    RingProjections rings, RiverEdges section) {
        RiverChoice choice = section.choice.begin();
        if (all) {
            Square square = choice.project(r, x, z, choice);
            if (choice.segment < 0) {
                choice.bind(section);
                return choice;
            }
            // Partial rings may borrow the chord, never the full decision.
            if (rings != null) {
                rings.save(rings.slot(r, x, z), choice.segment, x, z, choice.parameter, choice.width,
                    choice.rank, choice.offset, choice.reach);
            }
            int i = 3 * Square.slot(x, z) + 1;
            double vote = square.projection[i];
            if (!Double.isNaN(vote)) {
                choice.bind(section);
                choice.expanded = choice.rank >= 1 && choice.reach > 0;
                choice.ratio = vote;
                return choice;
            }
            choice.shore(r, x, z, section, null, scratch, true);
            if (square.contains(r, x, z)) square.projection[i] = choice.ratio;
            return choice;
        }
        choice.partial(r, x, z, scratch, rings);
        return choice.shore(r, x, z, section, null, scratch, false);
    }

    private Square project(FluvialReader r, int x, int z, RiverChoice result) {
        if (index == null) index = new Index();
        Square square = index.square(r, x, z);
        if (square != null) square.project(r, x, z, result);
        return square;
    }

    // Only complete index searches can share a winner. Keep it before
    // the vote so neither a partial ring nor a borrowed face can change it.
    private static final class Index {
        static final int KEPT = 4, SEGMENTS = 32, SIDE = 8, SIZE = SIDE * SIDE;
        final Square[] squares = new Square[KEPT];

        private static int slot(int x, int z) {
            return ((x & -SIDE) / SIDE + 2 * ((z & -SIDE) / SIDE)) & (KEPT - 1);
        }

        Square cached(FluvialReader r, int x, int z) {
            Square square = squares[slot(x, z)];
            return square != null && square.contains(r, x, z) ? square : null;
        }

        Square square(FluvialReader r, int x, int z) {
            int left = x & -SIDE, top = z & -SIDE;
            int slot = slot(x, z);
            Square square = squares[slot];
            if (square == null) squares[slot] = square = new Square();
            else if (square.contains(r, x, z)) return square;
            int cell = ColumnComposer.channelCell(r.v, x, z);
            if (cell < 0) return null;
            if (square.reader != r.identity || square.left != left || square.top != top || square.cell != cell) {
                square.pick(r, cell, left, top);
            }
            return square;
        }
    }

    static final long INDEX_BYTES = 144 + AdaptiveLeaves.arrayBytes(4L * Index.SEGMENTS)
        + AdaptiveLeaves.arrayBytes(32L * Index.SEGMENTS) + AdaptiveLeaves.arrayBytes(8L * Index.KEPT) + Index.KEPT *
        (128 + 2 * AdaptiveLeaves.arrayBytes(4L * Index.SEGMENTS)
            + AdaptiveLeaves.arrayBytes(4L * Index.SIZE)
            + AdaptiveLeaves.arrayBytes(24L * Index.SIZE));

    // Capacity beyond the initial index, including a crowded recess or a square with many banks.
    long retainedBytes() {
        long bytes = INDEX_BYTES;
        if (candidates != null) bytes += 36L * (candidates.segments.length - Index.SEGMENTS);
        if (index != null) {
            for (Square square : index.squares) {
                if (square == null) continue;
                bytes += 4L * (square.segments.length + square.banks.length - 2 * Index.SEGMENTS)
                    + 8L * (square.projection.length - 3 * Index.SIZE);
            }
        }
        return bytes;
    }

    private static final class Square {
        private int[] segments = new int[Index.SEGMENTS];
        private int[] banks = new int[Index.SEGMENTS];
        private int possible;
        private boolean cut;
        private final int[] winner = new int[Index.SIZE];
        private double[] projection = new double[3 * Index.SIZE];
        private Object reader;
        private int cell, left, top, count;
        private long known, tested, water;

        static int slot(int x, int z) {
            return (z & (Index.SIDE - 1)) * Index.SIDE + (x & (Index.SIDE - 1));
        }

        boolean contains(FluvialReader r, int x, int z) {
            return reader == r.identity && left == (x & -Index.SIDE) && top == (z & -Index.SIDE)
                && (known & 1L << slot(x, z)) != 0;
        }

        void pick(FluvialReader r, int cell, int left, int top) {
            ChannelVectors v = r.v;
            count = possible = 0;
            cut = false;
            known = tested = water = 0;
            double best = Double.POSITIVE_INFINITY;
            for (int i = v.cellStart[cell]; i < v.cellStart[cell + 1]; i++) {
                int q = v.cellSegment[i];
                if (r.dryAt != null && r.dryAt[q] || r.repeated(q)) continue;
                double radius = RiverEdges.radius(r, q), reach = radius + 4;
                double ax = v.x[q], az = v.z[q], bx = v.x[q + 1], bz = v.z[q + 1];
                if (left > Math.max(ax, bx) + reach || left + 7.0 < Math.min(ax, bx) - reach
                    || top > Math.max(az, bz) + reach || top + 7.0 < Math.min(az, bz) - reach) continue;
                double dx = bx - ax, dz = bz - az, u = left + 3.5 - ax, w = top + 3.5 - az;
                double t = ColumnComposer.projectionT(u, w, dx, dz, dx * dx + dz * dz);
                u -= t * dx;
                w -= t * dz;
                // Every centre is less than five blocks from the midpoint.
                double distance = Math.sqrt(u * u + w * w);
                if (distance > reach + 5) continue;
                // Winning by normalised distance does not imply winning by edge.
                if (possible == banks.length) banks = java.util.Arrays.copyOf(banks, 2 * possible);
                banks[possible++] = q;
                if (!cut && v.table != null) cut = ChannelWindow.cutNear(r, q);
                if (distance - 5 > best * radius) continue;
                if (count == segments.length) {
                    segments = java.util.Arrays.copyOf(segments, 2 * count);
                }
                // No projection is live until this list has been reduced.
                if (count == projection.length) projection = java.util.Arrays.copyOf(projection, segments.length);
                // Only a chord which owns water geometrically throughout
                // the square can put an upper bound on the winning rank.
                double small = v.width[q] + Math.min(0.0, v.width[q + 1] - v.width[q]);
                double half = RiverSection.halfWidth(small, r.rp.minHalfWidth);
                if (distance + 5 < half) best = Math.min(best, (distance + 5) / half);
                projection[count] = (distance - 5) / radius;
                segments[count++] = q;
            }
            // With no cut, a chord outside its entire swing throughout
            // the square cannot wet even a face of a neighbouring column.
            if (!cut) best = Math.min(best, 1);
            if (best <= 1) {
                int kept = 0;
                for (int i = 0; i < count; i++) if (projection[i] <= best) segments[kept++] = segments[i];
                count = kept;
            }
            this.cell = cell;
            this.left = left;
            this.top = top;
            reader = r.identity;
        }

        void project(FluvialReader r, int x, int z, RiverChoice result) {
            int i = slot(x, z);
            int p = 3 * i;
            if ((known & 1L << i) == 0) {
                for (int k = 0; k < count; k++) result.offer(r, segments[k], x, z);
                known |= 1L << i;
                if (result.segment < 0) {
                    result.near &= cut;
                    winner[i] = result.near ? -1 : -2;
                    return;
                }
                winner[i] = result.segment;
                projection[p] = result.parameter;
                // The signed offset retains the exact numerator of rank.
                // Use the middle slot for the vote, never for raw faces.
                projection[p + 1] = Double.NaN;
                projection[p + 2] = result.offset;
            } else {
                int q = winner[i];
                if (q < 0) {
                    result.near = q == -1;
                    return;
                }
                result.projected(r, q, projection[p], projection[p + 2]);
            }
        }
    }

    static DepositEdge.Face face(FluvialReader r, int stream, int x, int z, BlockSample scratch) {
        RiverChoice pick = walk(r, x, z, scratch);
        if (pick.ratio < 1) {
            if (r.streamOf(pick.segment) != stream) return DepositEdge.Face.OTHER;
            return RiverSection.land(r, pick.segment, pick.parameter, x, z, true,
                scratch == null ? null : scratch.bars, pick.rank, scratch, false, pick);
        }
        RiverChoice cut = pick.recess(r, x, z, pick.index);
        if (cut == null) return DepositEdge.Face.LAND;
        return r.streamOf(cut.bank) == stream ? DepositEdge.Face.RECESS : DepositEdge.Face.OTHER;
    }

    private RecessBanks startBanks() {
        if (candidates == null) candidates = new RecessBanks();
        candidates.count = 0;
        return candidates;
    }

    private void partial(FluvialReader r, int x, int z, BlockSample out, RingProjections rings) {
        ChannelVectors v = r.v;
        int slot = rings == null ? 0 : rings.slot(r, x, z);
        // A losing projection is useful only if some bank can wet the
        // column through a recess. Keep the entire order in that case.
        RecessBanks banks = null;
        if (candidates != null) candidates.count = 0;
        if (v.table != null) {
            for (int i = 0; i < out.candidateCount; i++) {
                int q = out.candidates[i];
                if (r.dryAt != null && r.dryAt[q]) continue;
                if (rings == null || rings.cutNear(r, q)) {
                    banks = startBanks();
                    break;
                }
            }
        }
        for (int i = 0; i < out.candidateCount; i++) {
            int q = out.candidates[i];
            if (r.dryAt != null && r.dryAt[q]) continue;
            if (rings != null && rings.replay(slot, q, x, z, this, banks)) continue;
            double radius = RiverEdges.radius(r, q);
            if (banks != null) radius += 4;
            else radius = radius * Math.min(1, rank) + 1e-6;
            if (x < Math.min(v.x[q], v.x[q + 1]) - radius || x > Math.max(v.x[q], v.x[q + 1]) + radius
                || z < Math.min(v.z[q], v.z[q + 1]) - radius || z > Math.max(v.z[q], v.z[q + 1]) + radius) continue;
            offer(r, q, x, z, banks, rings, slot);
        }
    }

    // Carry the projections through the face vote. Only a scar or a watering
    // place on this side of the projected row can put water in a dry column.
    // When one can, all overlapping banks still compete in their original order.
    static final class RecessBanks {
        private int count;
        private int[] segments = new int[Index.SEGMENTS];
        private double[] values = new double[4 * Index.SEGMENTS];

        void add(int q, double t, double signed, double width, double extent) {
            if (count == segments.length) {
                segments = java.util.Arrays.copyOf(segments, 2 * count);
                values = java.util.Arrays.copyOf(values, 8 * count);
            }
            int p = 4 * count;
            segments[count++] = q;
            values[p] = t;
            values[p + 1] = signed;
            values[p + 2] = width;
            values[p + 3] = extent;
        }

        // A lone bank must beat its own opening. On a bend even an
        // unmarked chord can be nearer, so keep the original three blocks.
        double opening(FluvialReader r, int x, int z) {
            for (int i = 0; i < count; i++) {
                int q = segments[i], s = r.streamOf(q);
                double t = values[4 * i];
                double row = RiverSection.row(r.v, r.arcAt, s, q, t);
                boolean right = Double.doubleToRawLongBits(values[4 * i + 1]) >= 0;
                int cause = RiverSection.feature(r.v.table, s, row, right);
                if (cause != RiverTable.CAUSE_SCAR && cause != RiverTable.CAUSE_WATERING_PLACE) continue;
                if (count > 1) return 3;
                if (r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return 0;
                return Math.min(3, RiverSection.bankMotion(r, s, q, t, row, values[2], right, x, z));
            }
            return 0;
        }

        void closest(FluvialReader r, RiverEdges edges, int x, int z, RiverChoice pick) {
            for (int i = 0; i < count && pick.bankDistance > 0; i++) {
                int p = 4 * i;
                pick.bank(r, edges, x, z, segments[i], values[p], values[p + 1], values[p + 2], values[p + 3]);
            }
        }
    }
}
