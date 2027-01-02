package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Valley sides, bank floors and the water of the channels around one block column (revision 5a). */
final class ChannelBanks {
    private ChannelBanks() {}

    /** Width of the bench beside a channel w wide (revision 5a): none up to sideBenchFrom, then sideBenchWidths per block of
     * width. At most the bank zone (0.75 widths) the channel index already reaches over. */
    private static double bench(ReadParameters rp, double w) {
        return rp.sideBenchWidths * Math.max(0.0, w - rp.sideBenchFrom);
    }

    /** Height of the valley-side profile above the bank top at distance e from the bench's outer edge (revision 5a). */
    private static double sideRise(ReadParameters rp, double e) {
        double r = rp.sideRadius;
        if (e <= r) return rp.sideBankSlope * e + (rp.sideWallSlope - rp.sideBankSlope) * e * e / (2.0 * r);
        return rp.sideBankSlope * r + (rp.sideWallSlope - rp.sideBankSlope) * r * 0.5 + rp.sideWallSlope * (e - r);
    }

    /**
     * How far a valley side lowers ground standing {@code above} its profile where the ground keeps {@code share} of that
     * height: the share is the distance from the bench's outer edge over the side's reach, so all of the height goes at
     * that edge, none at the reach, linear between; the ground keeps its relief, growing away from the water, and the side
     * ends without a step.
     */
    private static double sideCut(double share, double above) {
        return above * (1.0 - share);
    }

    /**
     * Revision 5a. Upper bound of a bank floor at block (x, z), from the channel water within the reach: each segment
     * within it is taken at two of its points, at its effective level there, the point nearest the block and its downstream
     * end (segments are a few blocks long, so the bound's lowest point inside a segment adds next to nothing). See
     * {@link #cone} for the bound of one point: the floor's own stream bounds it by the cone of leveeSlope, its water along its
     * channel not below its level at the block's projection while the block lies in that stream's bank zone; another stream
     * bounds it only where the block lies between the two channels. Only asked for blocks a bank floor would raise.
     */
    static double floorCap(FluvialReader r, int x, int z, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        boolean[] dryAt = r.dryAt;
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        int c = cz * v.cellsX + cx;
        int fq = out.floorQ;
        double ft = out.floorT;
        out.floorDx = v.x[fq] + ft * ((double) v.x[fq + 1] - v.x[fq]) - x;
        out.floorDz = v.z[fq] + ft * ((double) v.z[fq + 1] - v.z[fq]) - z;
        out.floorLevel = out.floorE < out.floorZone ? r.effectiveLevel(fq, ft) : Double.NEGATIVE_INFINITY;
        double cap = Double.POSITIVE_INFINITY;
        for (int k = v.cellStart[c], e = v.cellStart[c + 1]; k < e; k++) {
            int q = v.cellSegment[k];
            if (!r.inOrdinaryCell(q, cx, cz) || (dryAt != null && dryAt[q])) continue;
            double x0 = v.x[q];
            double z0 = v.z[q];
            double ex = v.x[q + 1] - x0;
            double ez = v.z[q + 1] - z0;
            double len2 = ex * ex + ez * ez;
            double tt = len2 > 0.0 ? ((x - x0) * ex + (z - z0) * ez) / len2 : 0.0;
            tt = Math.max(0.0, Math.min(1.0, tt));
            double px = x0 + tt * ex - x;
            double pz = z0 + tt * ez - z;
            double d = Math.sqrt(px * px + pz * pz);
            double w = RiverSection.width(v, q, tt);
            double reach = rp.sideReach + bench(rp, w);
            if (rp.softWaters && reach > 0
                    && RiverEdges.leastOutside(r, q, d - RiverSection.halfWidth(w, rp.minHalfWidth), w) >= reach) continue;
            if (RiverEdges.dry(r, q, tt, x, z, d, w, out) >= reach) continue;
            cap = Math.min(cap, cone(r, q, tt, x, z, out));
            if (tt < 1.0) cap = Math.min(cap, cone(r, q, 1.0, x, z, out));
        }
        return cap;
    }

    /**
     * The bound of {@link #floorCap} from the point at parameter t of segment q: its level + bank + leveeSlope per
     * block of distance from its wetted edge (the cone), so a raised bank does not stand as a face above water beside it.
     * When the point belongs to the stream whose bank floor (out.floorTop, at out.floorE from its own edge) is bounded and
     * lies on the side of its channel (along it or beyond it, seen from the block), the bound is at least that stream's
     * level at the block's projection while the block lies in its bank zone: on a reach falling faster than leveeSlope
     * the stream's own water a few blocks downstream would otherwise pull the bank below the water beside it; a reach of
     * the same stream across the block (the other leg of a bend) bounds it by the cone alone. When it belongs to another
     * stream, it applies only where the block lies between the two channels (the point does not lie beyond the
     * centreline of the floor's own channel, seen from the block): water on the far side of the block's own channel is
     * not beside the block. There it is at least the even grade from the floor down to the point's bank top, so the
     * ground between two streams at different levels descends evenly from bank to bank instead of dropping at the
     * higher one.
     */
    private static double cone(FluvialReader r, int q, double t, int x, int z, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int[] streamAt = r.streamAt;
        double px = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]) - x;
        double pz = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]) - z;
        double toward = px * out.floorDx + pz * out.floorDz;
        boolean own = streamAt[q] == out.floorStream;
        if (!own && toward > out.floorDx * out.floorDx + out.floorDz * out.floorDz) return Double.POSITIVE_INFINITY;
        double edge = RiverEdges.outside(r, q, t, x, z, Math.sqrt(px * px + pz * pz), RiverSection.width(v, q, t), out);
        double level = r.effectiveLevel(q, t);
        double top = level + RiverSection.sealRise(r, q, t, x, z, out.floorTop - level);
        double cone = top + rp.leveeSlope * edge;
        if (own) return toward < 0.0 ? cone : Math.max(cone, out.floorLevel);
        double bound = between(cone, top, edge, out);
        // The block's nearest channel, when the floor comes from another stream: along or beyond the block's projection its
        // points keep at least its level there, as the floor's own stream does (a higher floor elsewhere must not cost the
        // block the protection of the channel beside it).
        if (streamAt[q] == out.edgeStream && px * out.edgeDx + pz * out.edgeDz >= 0.0) bound = Math.max(bound, out.edgeLevel);
        return bound;
    }

    /** The bound from another stream's point between the two channels: at least the even grade from the floor down to the
     * point's bank top. */
    private static double between(double cone, double top, double edge, BlockSample out) {
        if (!(out.floorTop > top) || !(edge + out.floorE > 0.0)) return cone;
        return Math.max(cone, top + (out.floorTop - top) * edge / (edge + out.floorE));
    }

    /**
     * One stream's part in a dry block (revision 5a), for ground at hgt: its bank floor from its segment nearest by wetted
     * edge among those within their cap (nearQ at parameter nearT, distance nearE, width nearW), returned, and its valley
     * side, the largest lowering over its segments within their cap (amendment 2: before, the nearest segment's alone, so
     * the side jumped where the width changes within a few blocks). Each side refers to the stream's bank top at the
     * nearest segment (its reference level + the bank there), so along a reach of one width the nearest segment's side is the
     * lowest and only the width (bench, bank zone, cap) differs between them. Amendment 3: the wider segments are read
     * (the stream's index entries kFrom .. kTo - 1 again) only where the widest within its cap (wideW) is {@link #wider}
     * than the nearest, and a wider segment's side refers to the higher of that bank top and its own (a wide pool
     * spilling into a narrow falling chute keeps the pool's side). Called only where {@link #sideAt} says the stream can
     * reach the block.
     */
    static double streamSide(FluvialReader r, int nearQ, double nearT, double nearE, double nearW, double wideW, double hgt, int x, int z,
                             int cx, int cz, int kFrom, int kTo, boolean gorgeCandidates, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int[] streamAt = r.streamAt;
        boolean[] dryAt = r.dryAt;
        double[] bendAt = r.bendAt;
        boolean sections = r.sections;
        boolean floorHere = Math.max(0.0, nearE - bench(rp, nearW)) < rp.sideReach;
        boolean wider = wider(rp, nearW, wideW);
        double ref = r.referenceLevel(nearQ, nearT, nearE);
        double top = RiverSection.bankTop(r, nearQ, nearT, x, z, ref, hgt);
        if (!sections) {
            segmentSide(r, nearQ, nearT, nearE, nearW, top, hgt, bendAt == null ? 0.0 : r.bank(nearQ, nearT, x, z),
                x, z, gorgeCandidates, out);
        }
        // A segment no wider than the nearest one lowers the block no more (its bench is no wider, so its far is no less, and
        // its cap no larger, so its reach no larger): only wider ones are read, where the width changes.
        if (!sections && wider) {
            for (int k = kFrom; k < kTo; k++) {
                int q = v.cellSegment[k];
                if (!r.inOrdinaryCell(q, cx, cz) || (dryAt != null && dryAt[q])) continue;
                double x0 = v.x[q];
                double z0 = v.z[q];
                double ex = v.x[q + 1] - x0;
                double ez = v.z[q + 1] - z0;
                double len2 = ex * ex + ez * ez;
                double tt = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, ((x - x0) * ex + (z - z0) * ez) / len2)) : 0.0;
                double px = x0 + tt * ex - x;
                double pz = z0 + tt * ez - z;
                double d = Math.sqrt(px * px + pz * pz);
                double w = RiverSection.width(v, q, tt);
                if (w <= nearW) continue;
                double edge = RiverEdges.dry(r, q, tt, x, z, d, w, out);
                if (edge >= 0 && edge < RiverSection.sideReach(r, q, w)) {
                    double other = RiverSection.bankTop(r, q, tt, x, z, r.referenceLevel(q, tt, edge), hgt);
                    segmentSide(r, q, tt, edge, w, Math.max(top, other), hgt,
                        bendAt == null ? 0.0 : r.bank(q, tt, x, z), x, z, gorgeCandidates, out);
                }
            }
        }
        // C4 takes the cardinal water seal below. All side cuts above still participate.
        if (rp.c4Hydraulics || !floorHere) return Double.NEGATIVE_INFINITY;
        double bank = RiverSection.sealRise(r, nearQ, nearT, x, z, hgt - ref);
        double zone = RiverSection.bankZone(rp, nearW);
        double floor = nearE < zone ? ref + bank * (1.0 - nearE / zone) : ref - rp.leveeSlope * (nearE - zone);
        if (floor > out.floorTop) {
            out.floorTop = floor;
            out.floorE = nearE;
            out.floorStream = streamAt[nearQ];
            out.floorQ = nearQ;
            out.floorT = nearT;
            out.floorZone = zone;
        }
        return floor;
    }

    /**
     * Whether a stream with its nearest segment nearQ at distance nearE, width nearW (its widest within its cap wideW), can
     * reach a block of ground hgt ({@link #streamSide}): within sideReach of the bench (a bank floor), where its wider
     * segments are read,
     * or where the ground stands more than sideClimb x far above the bank top (beyond sideReach a segment's side reaches
     * only so far); the bank top is at least sideLow + the segment's lowest bank, so most blocks beyond sideReach need no
     * reference level.
     */
    static boolean sideAt(FluvialReader r, int nearQ, double nearE, double nearW, double wideW, double hgt, boolean gorgeCandidates) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int[] streamAt = r.streamAt;
        double nearFar = Math.max(0.0, nearE - bench(rp, nearW));
        if ((gorgeCandidates && gorge(v, nearQ)) || nearFar < rp.sideReach || wider(rp, nearW, wideW)) return true;
        double bank = RiverSection.lowestBank(r, nearQ);
        boolean ordinary = hgt > r.sideLow[nearQ] + bank + rp.sideClimb * nearFar;
        if (r.pending == null) return ordinary;
        int s = streamAt[nearQ];
        StreamBends.Outlet head = r.pending[s];
        if (head == null) return ordinary;
        double low = r.sideBound(head.sum, 0, head.sum.length - 1, r.sampleStep[s], nearQ);
        boolean kept = hgt > low + bank + rp.sideClimb * nearFar;
        return ordinary != kept && r.isOutlet(s, head) ? kept : ordinary;
    }

    /** Amendment 3: whether a stream's widest segment within its cap (wideW) has a bench, or a cap (bank zone - bench), longer
     * than its nearest segment's (nearW) by more than WIDER_STEP: a wider segment lowers a block more only through those. */
    private static boolean wider(ReadParameters rp, double nearW, double wideW) {
        double more = bench(rp, wideW) - bench(rp, nearW);
        return more > FluvialReader.WIDER_STEP
            || RiverSection.bankZone(rp, wideW) - RiverSection.bankZone(rp, nearW) - more > FluvialReader.WIDER_STEP;
    }

    static boolean[] indexGorges(ChannelVectors v) {
        if (v.shoulder == null) return null;
        boolean[] cells = new boolean[v.cellStart.length - 1];
        for (int c = 0; c < cells.length; c++) {
            for (int k = v.cellStart[c], end = v.cellStart[c + 1]; k < end; k++) {
                if (gorge(v, v.cellSegment[k])) {
                    cells[c] = true;
                    break;
                }
            }
        }
        return cells;
    }

    static boolean gorge(ChannelVectors v, int q) {
        return v.shoulder != null && Float.isFinite(v.shoulder[q]) && Float.isFinite(v.shoulder[q + 1]);
    }

    /**
     * One segment's valley side in a dry block (revision 5a): at distance e from its wetted edge, width w there, under the
     * stream's bank top (reference level + bank), for ground at hgt. The side counts its distance from the outer edge
     * of the channel's bench ({@link #bench}); its reach beyond that is the ground's height above the bank top / sideClimb,
     * at least sideReach and at most sideReach + the bank zone - the bench (the channel index lists a segment for every
     * block within the bank zone + waterSearch of its wetted edge): a deep cut gets a wide side, a shallow one stays
     * narrow. Within the reach the ground above the line (bank top and the profile's rise) keeps the share distance /
     * reach of its height above it; {@code out.sideMost} takes the largest lowering over the segments and streams, so a
     * block's side is the lowest of the sides around it and does not jump where one of them ends. Where the rock stands
     * as a cliff (hard, 0 .. 1, from the stored rock values) the lowering is, in that proportion, the cliff's instead: all
     * of the height above the line within sideApron of the bench's outer edge, nothing beyond.
     */
    private static void segmentSide(FluvialReader r, int q, double t, double e, double w, double top, double hgt, double bank,
                                    int x, int z, boolean gorgeCandidates, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        double[] arcAt = r.arcAt;
        int[] streamAt = r.streamAt;
        byte[] kindAt = r.kindAt;
        boolean sections = r.sections;
        boolean entrenched = gorgeCandidates && gorge(v, q);
        double zone = RiverSection.bankZone(rp, w);
        boolean old = RiverSection.oldChannel(r, q);
        double wide = old ? 0 : bench(rp, w);
        // Revision 5c: the outer bank of a bend has no bench.
        if (bank > 0.0) wide *= 1.0 - bank;
        if (entrenched) wide *= bank < 0.0 ? -bank : 0.0;
        double far = Math.max(0.0, e - wide);
        double most = old ? ChannelVectors.OLD_SHORE : rp.sideClimb > 0.0 ? rp.sideReach + zone - wide : rp.sideReach;
        if (!sections && far >= most) return;
        double reach = old ? most : rp.sideReach;
        if (rp.sideClimb > 0.0 && hgt > top) reach = Math.min(most, Math.max(reach, (hgt - top) / rp.sideClimb));
        if (entrenched) reach = most;
        if (sections && !old) reach = DryBankCut.reach(hgt - top, rp.sideReach, rp.sideReach + zone, rp.sideWallSlope);
        double rise = sideRise(rp, far);
        // Revision 5c: steeper toward the wall slope on the outer bank, flatter on the inner one.
        if (bank > 0.0) rise += bank * Math.max(0.0, rp.sideWallSlope * far - rise);
        else if (bank < 0.0) rise *= 1.0 + FluvialReader.BEND_SLIP * bank;
        if (out.softBankSupport && !entrenched && (kindAt == null || kindAt[q] == ChannelVectors.KIND_ACTIVE)) {
            if (out.rockHard < 0.0) out.rockHard = RasterStencil.hardness(out.rockTile, out.rockRow, out.wu, out.wv);
            if (out.rockHard < 0.5) {
                double transition = Math.min(reach, Math.max(3.0, zone));
                double soft = 1.0 - Planform.smooth(Math.min(1.0, far / transition));
                rise += soft * (Math.min(rise, far / 3.0) - rise);
            }
        }
        double line = top + rise;
        double cut = 0.0;
        if (far < reach) {
            double share = far / reach;
            if (share < out.sideShare) out.sideShare = share;
            if (hgt > line) cut = sideCut(share, hgt - line);
        }
        if (hgt > line && (cut > 0.0 || far < rp.sideApron)) cut = cliff(rp, cut, far, hgt - line, out);
        boolean hardLayer = false;
        if ((entrenched || (rp.cliffBands > 0.0 && out.rockHard != 0.0)) && hgt > top && far < reach) {
            if (out.rockHard < 0.0) out.rockHard = RasterStencil.hardness(out.rockTile, out.rockRow, out.wu, out.wv);
            double hard = entrenched ? Math.max(0.5, out.rockHard) : out.rockHard;
            if (hard > 0.0) {
                double shoulder = entrenched ? v.shoulder[q] + t * ((double) v.shoulder[q + 1] - v.shoulder[q]) : hgt;
                double upper = Math.min(hgt, Math.max(top, shoulder));
                double phase = CliffBands.phase(rp, x, z);
                double profile = CliffBands.line(rp, top, upper, far, reach, hard, phase, entrenched, bank);
                double fade = entrenched ? Planform.smooth((reach - far) / Math.max(1.0, 0.2 * reach)) : 1.0 - far / reach;
                double profileCut = Math.max(0.0, hgt - profile) * fade;
                double amount = entrenched ? Planform.smooth((shoulder - top) / 8.0) : rp.cliffBands * Planform.smooth(hard / 0.25);
                cut += amount * (profileCut - cut);
                hardLayer = (entrenched || rp.cliffBands > 0.0) && far > rp.sideApron
                    && CliffBands.hard(hgt - cut, phase, rp.layerThickness, hard);
            }
        }
        if (rp.c4Hydraulics && !entrenched && (kindAt == null || kindAt[q] == ChannelVectors.KIND_ACTIVE)) {
            int start = v.start[streamAt[q]];
            // The tapered first depth is below the ordinary C4 minimum only at genuine natural heads.
            if (v.depth[start] < 1.5f) {
                double along = arcAt[q] - arcAt[start] + t * (arcAt[q + 1] - arcAt[q]);
                double length = Math.min(16.0, 2.0 * v.width[start] / 0.6);
                if (length > 0.0 && along < length) {
                    cut *= Planform.smooth(Math.clamp(along / length, 0.0, 1.0));
                    hardLayer = false;
                }
            }
        }
        if (rp.cut(v) == DryBankCut.BOUNDED) {
            cut = DryBankCut.bounded(cut, e, rp.sideRadius, rp.sideReach);
        }
        if (cut > out.sideMost) {
            out.sideMost = cut;
            out.sideWide = reach;
            out.entrenched = entrenched ? streamAt[q] : -1;
            out.cliffBand = hardLayer;
        }
    }

    /** Rock: where the side stands as a cliff, the ground goes down to the line over the talus apron and stays beyond. The
     * rock value is read only here, for a block a side would lower ({@code above} the line). */
    private static double cliff(ReadParameters rp, double cut, double far, double above, BlockSample out) {
        if (out.rockHard < 0.0) out.rockHard = RasterStencil.hardness(out.rockTile, out.rockRow, out.wu, out.wv);
        return out.rockHard > 0.0 ? cut + out.rockHard * ((far < rp.sideApron ? above : 0.0) - cut) : cut;
    }

    // Stream/width and point geometry describe the hydraulic edge. Wall material
    // belongs to the constraint controlling the applied terrain, never a third side.
    static void sectionMaterial(FluvialReader r, double surface, double ringTop, int x, int z, BlockSample out) {
        ChannelVectors v = r.v;
        double[] bendAt = r.bendAt;
        boolean reverse = out.lowBound > out.highBound && out.lowBound == DryBankCut.lower(out, ringTop);
        int q = reverse ? out.lowSegment : out.highSegment;
        double t = reverse ? out.lowT : out.highT;
        double edge = reverse ? out.lowEdge : out.highEdge;
        double top = reverse ? out.lowTop : out.highTop;
        double w = RiverSection.width(v, q, t);
        segmentSide(r, q, t, edge, w, top, surface, bendAt == null ? 0 : r.bank(q, t, x, z), x, z, gorge(v, q), out);
    }

    /** Parameter in [0, 1] of the point of segment q nearest to block (x, z). */
    static double parameterOn(ChannelVectors v, int q, int x, int z) {
        double x0 = v.x[q];
        double z0 = v.z[q];
        double ex = v.x[q + 1] - x0;
        double ez = v.z[q + 1] - z0;
        double len2 = ex * ex + ez * ez;
        double tt = len2 > 0.0 ? ((x - x0) * ex + (z - z0) * ez) / len2 : 0.0;
        return Math.max(0.0, Math.min(1.0, tt));
    }

    /**
     * Water level of block (x, z) when a channel wets it, by the decision of {@link ColumnComposer#sample} (the segment
     * nearest relative to its half-width, within it; the level under the bend bound), else -infinity. {@code out.candidates} holds every segment
     * whose band can reach the block, in index order; with {@code all} the block's own index cell is scanned instead.
     */
    static double channelWater(FluvialReader r, int x, int z, BlockSample out, boolean all) {
        if (r.rp.softWaters) {
            return RiverChoice.scan(r, x, z, out, all, RingProjections.at(r, out)).neighbor(r, x, z, out, all);
        }
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        boolean[] dryAt = r.dryAt;
        int bestQ = -1;
        double bestNd = Double.POSITIVE_INFINITY;
        double bestT = 0.0;
        double distance = 3;
        int bank = -1;
        double at = 0, width = 0;
        int count = out.candidateCount;
        int from = 0;
        if (all) {
            int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
            int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
            if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return Double.NEGATIVE_INFINITY;
            int c = cz * v.cellsX + cx;
            from = v.cellStart[c];
            count = v.cellStart[c + 1];
        }
        for (int k = from; k < count; k++) {
            int q = all ? v.cellSegment[k] : out.candidates[k];
            if (dryAt != null && dryAt[q]) continue;
            double x0 = v.x[q];
            double z0 = v.z[q];
            double ex = v.x[q + 1] - x0;
            double ez = v.z[q + 1] - z0;
            double len2 = ex * ex + ez * ez;
            double tt = len2 > 0.0 ? ((x - x0) * ex + (z - z0) * ez) / len2 : 0.0;
            tt = Math.max(0.0, Math.min(1.0, tt));
            double px = x0 + tt * ex - x;
            double pz = z0 + tt * ez - z;
            double d = Math.sqrt(px * px + pz * pz);
            double w = RiverSection.width(v, q, tt);
            double half = RiverSection.halfWidth(w, rp.minHalfWidth);
            double nd = d / half;
            if (v.table != null && bestNd >= 1 && d - half < distance) {
                bank = q;
                at = tt;
                width = w;
                distance = d - half;
            }
            if (nd < bestNd) {
                bestNd = nd;
                bestQ = q;
                bestT = tt;
            }
        }
        // A nominal wet winner always owns its section. Otherwise the nearest bank owns the recess.
        if (bestNd >= 1) {
            if (bank < 0 || distance >= RiverSection.recess(r, bank, at, x, z, width)) return Double.NEGATIVE_INFINITY;
            bestQ = bank;
            bestT = at;
        } else if (RiverSection.landAt(r, bestQ, bestT, x, z, true, all ? out.bars : null, bestNd, out)) {
            // A partial ring search can choose a different segment from the one that owns a shared answer.
            return Double.NEGATIVE_INFINITY;
        }
        out.waterSegment = bestQ;
        out.waterParameter = bestT;
        return r.effectiveLevel(bestQ, bestT);
    }
}
