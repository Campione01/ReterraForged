package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stages 2 and 3.1 in one downstream-first pass. Threshold stream power with n = 1,
 * {@code dz/dt = -K kRock max(0, sqrt(A) S - ks_i)}, solved implicitly against the already updated receiver, then the
 * threshold hillslope limit {@code z <= z_r + Slim d} along the same link, which also overrides lake floors. Every node stays
 * strictly above its receiver. Runs one stack chunk (a set of whole drainage basins) per task.
 * <p>
 * 5b: where a node carries alluvium, the cover is cut first at coverRatio times the rock's erodibility; when it is used up
 * within the step, the rock under it takes the rest of the step at its own rate (the same implicit form from z - H, with the
 * step shortened by the share the cover took). Every lowering of the pass is set loose as sediment at the node.
 */
public final class StreamPowerIncision {
    public static final class Report {
        public double maxDrop;
        public double incisedVolume;
        public int limitedNodes;
    }

    private StreamPowerIncision() {
    }

    public static Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel) {
        int chunks = routing.chunkCount;
        double[] maxDrop = new double[chunks];
        double[] volume = new double[chunks];
        int[] limited = new int[chunks];
        parallel.forTasks(chunks, c -> applyRange(st, routing, p, c, maxDrop, volume, limited));
        // Partial results combine in chunk order, so the report is the same for any thread count.
        double vol = 0.0;
        for (int c = 0; c < chunks; c++) {
            report.maxDrop = Math.max(report.maxDrop, maxDrop[c]);
            vol += volume[c];
            report.limitedNodes += limited[c];
        }
        report.incisedVolume += vol * st.lattice.cellArea();
        return report;
    }

    private static void applyRange(ErosionState st, FlowRouting routing, ErosionParameters p, int chunk,
                                   double[] maxDropOut, double[] volumeOut, int[] limitedOut) {
        float[] z = st.z;
        float[] z0 = st.z0;
        float[] kRock = st.kRock;
        float[] lastDrop = st.lastDrop;
        byte[] flags = st.flags;
        int[] recv = routing.receiver;
        byte[] dir = routing.direction;
        float[] area = routing.area;
        int[] stack = routing.stack;
        double[] dist = st.lattice.distance;
        double kdt = p.incisionPerStep();
        double ks = p.streamPowerThreshold;
        double rockExponent = p.thresholdRockExponent;
        double headArea = p.channelHeadArea;
        double maxIncision = p.maxIncision;
        boolean capped = maxIncision < Double.POSITIVE_INFINITY;
        boolean softCap = capped && p.softIncisionCap;
        float eps = p.epsilon;
        float[] alluvium = st.alluvium;
        float[] supply = st.supply;
        var drivers = st.epochWriteMask == null ? null : st.epochDrivers;
        double cover = p.coverRatio;
        double maxDrop = 0.0;
        double volume = 0.0;
        int limited = 0;

        for (int q = routing.chunkStart[chunk], e = routing.chunkStart[chunk + 1]; q < e; q++) {
            int i = stack[q];
            if ((flags[i] & NodeFlags.FIXED) != 0) continue;
            if (!st.epochLandAllowed(i)) {
                lastDrop[i] = 0f;
                continue;
            }
            int r = recv[i];
            double d = dist[dir[i]];
            double zr = z[r];
            double zi = z[i];
            double sqrtA = Math.sqrt(area[i]);
            // Resistant rock needs more stream power before it erodes: ks_i = ks / kRock^e (e = 1 by default, 0 = DESIGN).
            double ksi = rockExponent == 0.0 ? ks : (rockExponent == 1.0 ? ks / kRock[i] : ks / Math.sqrt(kRock[i]));
            double floor = zr + ksi * d / sqrtA;
            double zNew = zi;
            if (zi > floor && area[i] >= headArea) {
                double f = kdt * kRock[i] * sqrtA / d;
                // Soft cap: erosion fades as the cut nears maxIncision, so a reach does not grade flat and stop dead at the cap.
                if (softCap) f *= Math.max(0.0, 1.0 - (z0[i] - zi) / maxIncision);
                double h = alluvium == null ? 0.0 : alluvium[i];
                if (h > 0.0) {
                    // Supply controls detachment of the existing cover. The rock retains its own rate once exposed.
                    double relativeRate = drivers == null ? cover
                        : 1.0 + (cover - 1.0) * (0.5 + 0.5 * Math.clamp(drivers.sedimentSupply(i), 0f, 1f));
                    double fs = f * relativeRate;
                    double zs = (zi + fs * floor) / (1.0 + fs);
                    if (zi - zs <= h) {
                        zNew = zs;
                    } else {
                        double fr = f * (1.0 - h / (zi - zs));
                        zNew = (zi - h + fr * floor) / (1.0 + fr);
                    }
                } else {
                    zNew = (zi + f * floor) / (1.0 + f);
                }
            }
            if (capped) zNew = Math.max(zNew, Math.min(zi, z0[i] - maxIncision));
            float zf = st.floorAt(i, (float) zNew, (float) zi);
            // The slope limit comes after the lake floor: a sill undercut beyond its stable slope collapses and the lake
            // then drains through it at the next re-conditioning.
            double wall = zr + st.slopeLimit(i, r, d, p) * d;
            if (zf > wall) {
                zf = (float) wall;
                limited++;
            }
            if (zf <= zr) zf = (float) Math.min(zi, zr + eps);
            double drop = zi - zf;
            lastDrop[i] = (float) drop;
            if (drop > maxDrop) maxDrop = drop;
            volume += drop;
            z[i] = zf;
            if (supply != null && drop > 0.0) supply[i] += (float) drop;
            st.takeAlluvium(i, drop);
        }
        maxDropOut[chunk] = maxDrop;
        volumeOut[chunk] = volume;
        limitedOut[chunk] = limited;
    }
}
