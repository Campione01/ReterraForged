package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Runs the same planform over the old relief. The alluvial pass keeps these windows pinned. */
final class EntrenchedPlanform {
    private static final double MIN_DEPTH = 8.0;
    private static final double MIN_WIDTH = 8.0;
    Planform.Run oldRun;
    final Window[][] windows;
    final float[] original;
    final double originX, originZ, spacing;
    final int width, height;

    record Window(double start, double end, double refWidth, double axisLength) {}

    private EntrenchedPlanform(Planform.Run run, ErosionState state, double ox, double oz) {
        oldRun = run;
        windows = new Window[run.results.length][];
        original = state.z0;
        width = state.lattice.width;
        height = state.lattice.height;
        spacing = state.lattice.spacing;
        originX = ox;
        originZ = oz;
    }

    static EntrenchedPlanform start(ErosionState st, Planform.Run active, int[][] paths, double[][] levels, float[] area,
                                   ChannelNetwork.Parameters params) {
        Planform.Parameters old = active.p.copy();
        old.roomLow /= params.oldReliefShare;
        old.roomSoft /= params.oldReliefShare;
        double[][] water = new double[paths.length][];
        byte[][] eligible = new byte[paths.length][];
        int count = 0;
        for (int k = 0; k < paths.length; k++) {
            water[k] = new double[paths[k].length];
            eligible[k] = new byte[paths[k].length];
            double previous = Double.POSITIVE_INFINITY;
            for (int q = 0; q < paths[k].length; q++) {
                int i = paths[k][q];
                previous = Math.min(previous, st.z0[i] - params.freeboard);
                water[k][q] = previous;
                double w = active.baseWidth(area[i]);
                if (w >= MIN_WIDTH && st.z0[i] - levels[k][q] >= MIN_DEPTH
                    && (st.flags[i] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) == 0) {
                    eligible[k][q] = 1;
                    count++;
                }
            }
        }
        if (count == 0) return null;
        Lattice grid = st.lattice;
        Planform.Field field = Planform.field(paths, water, grid.width, grid.height, grid.spacing, area, st.z0, st.flags, old, params);
        Planform.Run run = new Planform.Run(old, params, grid.width, grid.height, grid.spacing,
            active.gridX, active.gridZ, active.terrain, st.flags, st.kRock, st.rain, field, active.junctions, false);
        run.oldSurface = true;
        run.eligible = eligible;
        active.pinnedVertices = new boolean[paths.length][];
        return new EntrenchedPlanform(run, st, active.gridX, active.gridZ);
    }

    double[][] handOn(int river, int seedNode, double[][] axis, double[][] drawn, Planform.Run active) {
        double[][] shaped = oldRun.evolve(river, seedNode, axis, drawn);
        if (shaped == drawn) return active.evolve(river, seedNode, axis, drawn);
        Planform.StreamResult track = oldRun.results[river];
        boolean[] pin = new boolean[shaped[0].length];
        Window[] sections = new Window[track.windowInfo.size()];
        for (int k = 0; k < sections.length; k++) {
            double[] span = track.windowInfo.get(k);
            int lo = Math.max(0, (int) span[2] - 1), hi = Math.min(shaped[0].length - 1, (int) span[3] + 1);
            Arrays.fill(pin, lo, hi + 1, true);
            sections[k] = new Window(shaped[5][lo], shaped[5][hi], span[4], span[5]);
        }
        windows[river] = sections;
        active.pinnedVertices[river] = pin;
        double[][] axisAtNew = new double[axis.length][shaped[0].length];
        for (int q = 0; q < shaped[0].length; q++) {
            for (int a = 0; a < axis.length; a++) axisAtNew[a][q] = Planform.lerp(axis[a], track.oldVertex[q]);
        }
        track.oldVertex = null;
        return active.evolve(river, seedNode, axisAtNew, shaped);
    }

    void shoulders(int river, ChannelNetwork.Stream stream, double freeboard) {
        if (windows[river] == null) return;
        float[] levels = new float[stream.x.length];
        Arrays.fill(levels, Float.NaN);
        for (int q = 0; q < levels.length; q++) {
            double weight = taper(river, stream.param[q]);
            if (!(weight > 0.0)) continue;
            double bank = stream.water[q] + freeboard;
            double roof = terrain(stream.x[q], stream.z[q]);
            levels[q] = (float) (bank + weight * Math.max(0.0, roof - bank));
        }
        stream.shoulder = levels;
    }

    double taper(int river, double at) {
        if (windows[river] == null) return 0.0;
        double best = 0.0;
        for (Window window : windows[river]) {
            double ends = Math.min(at - window.start, window.end - at);
            best = Math.max(best, Planform.smooth(ends / Math.max(2.0, 6.0 * window.refWidth / spacing)));
        }
        return best;
    }

    double terrain(double x, double z) {
        double u = Math.max(0, Math.min(width - 1.0, (x - originX) / spacing));
        double v = Math.max(0, Math.min(height - 1.0, (z - originZ) / spacing));
        int i = Math.min(width - 2, (int) u), j = Math.min(height - 2, (int) v);
        double a = u - i, b = v - j;
        int q = j * width + i;
        double top = original[q] + a * ((double) original[q + 1] - original[q]);
        double bottom = original[q + width] + a * ((double) original[q + width + 1] - original[q + width]);
        return top + b * (bottom - top);
    }

    record EarlierBend(Round6Contracts.EpochKey key, Planform.EpochReach geometry, double grade) {}
    record IncisedLineage(EarlierBend earlier, Round6Contracts.EpochKey laterKey, Planform.EpochReach later,
                          double laterGrade, double meanCutBlocks, double debitedCubicBlocks) {}

    /** The epoch owner calls this on an accepted low-gradient migration receipt. */
    static EarlierBend earlierBend(Planform.EpochMigration move, double maximumGrade) {
        var reach = move.reach();
        double grade = grade(reach);
        if (move.rejected() || move.movedStations() == 0 || !(grade <= maximumGrade)) return null;
        for (int i = 1; i + 1 < reach.size(); i++) {
            if (reach.fullWidth(i) >= MIN_WIDTH &&
                (reach.x(i) != move.entry().x(i) || reach.z(i) != move.entry().z(i))) {
                return new EarlierBend(move.key(), reach, grade);
            }
        }
        return null;
    }

    /** Reuse the earlier interior stations only when the current parent and live anchors still identify this route. */
    static Planform.EpochReach inheritedRoute(EarlierBend bend, Planform.EpochReach live) {
        if (bend == null || bend.geometry().reach != live.reach || bend.geometry().basin != live.basin ||
            bend.geometry().size() != live.size()) return null;
        var old = bend.geometry();
        for (int i = 0; i < old.size(); i++) {
            if (old.anchor(i) != live.anchor(i) || old.along(i) != live.along(i)) return null;
            if (i > 0 && i + 1 < old.size() && (old.x(i) != live.x(i) || old.z(i) != live.z(i))) return null;
        }
        // Live pinned endpoints may move with the checked current topology, but earlier interior geometry is exact.
        return live;
    }

    static IncisedLineage incised(EarlierBend bend, Round6Contracts.EpochKey laterKey, Planform.EpochReach live,
            Round6Contracts.ReliefHistory datum, double sea, double[] rawDatum, double[] ownedSectionArea,
            double[] actualCutDebit) {
        if (inheritedRoute(bend, live) == null || laterKey.epoch() <= bend.key().epoch() ||
            laterKey.age() != bend.key().age() || !laterKey.domain().equals(bend.key().domain())) return null;
        int n = live.size();
        if (rawDatum.length != n || ownedSectionArea.length != n || actualCutDebit.length != n) {
            throw new IllegalArgumentException("Incision sections do not match inherited stations");
        }
        var before = bend.geometry();
        double earlyScale = datum.scaleAt(bend.key().epoch());
        double laterScale = datum.scaleAt(laterKey.epoch());
        double volume = 0.0, area = 0.0, debited = 0.0;
        for (int i = 0; i < n; i++) {
            double support = ownedSectionArea[i];
            double debit = actualCutDebit[i];
            if (!(support >= 0 && debit >= 0) || !Double.isFinite(support + debit + rawDatum[i])) {
                throw new IllegalArgumentException("Invalid committed incision evidence");
            }
            if (live.fullWidth(i) < MIN_WIDTH || support == 0) continue;
            double datumRise = (laterScale - earlyScale) * Math.max(0, rawDatum[i] - sea);
            double cut = before.ground(i) + datumRise - live.ground(i);
            double required = Math.max(0, cut) * support;
            if (debit + Math.max(1e-6, 1e-6 * required) < required) return null;
            volume += required;
            area += support;
            debited += debit;
        }
        if (!(area > 0 && debited > 0) || volume / area < MIN_DEPTH) return null;
        return new IncisedLineage(bend, laterKey, live, grade(live), volume / area, debited);
    }

    static double grade(Planform.EpochReach reach) {
        return (reach.water(0) - reach.water(reach.size() - 1)) / reach.length();
    }
}
