package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.menger;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.segmentsCross;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Grid;

/** How river lines move and cut themselves off inside the epochs of the erosion (see {@link EpochPlanform}). */
final class EpochPlanformMotion {
    private EpochPlanformMotion() {}

    static Planform.EpochMigration migrateEpoch(Round6Contracts.EpochKey key, Planform.EpochReach reach,
            Planform.Parameters p, double activity, int iterations, Planform.EpochCorridor corridor) {
        int n = reach.size();
        if (iterations <= 0 || p.rate == 0 || p.migration == 0 || n < 3) {
            return new Planform.EpochMigration(key, reach, reach, 0, 0, 0, false);
        }
        double[] x = new double[n], z = new double[n], nx = new double[n], nz = new double[n];
        double[] cap = new double[n], spent = new double[n], curvature = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = reach.x(i);
            z[i] = reach.z(i);
            if (i > 0 && i + 1 < n && reach.anchor(i) == Round6Contracts.NO_KEY) {
                cap[i] = Math.min(0.08 * reach.fullWidth(i),
                    0.25 * Math.min(reach.segmentLength(i - 1), reach.segmentLength(i)));
            }
        }
        for (int it = 0; it < iterations; it++) {
            for (int i = 1; i + 1 < n; i++) {
                curvature[i] = menger(x[i - 1], z[i - 1], x[i], z[i], x[i + 1], z[i + 1]) * reach.fullWidth(i);
            }
            double memory = 0.0;
            boolean moved = false;
            System.arraycopy(x, 0, nx, 0, n);
            System.arraycopy(z, 0, nz, 0, n);
            for (int i = 1; i + 1 < n; i++) {
                double width = reach.fullWidth(i);
                double local = 0.25 * curvature[i - 1] + 0.5 * curvature[i] + 0.25 * curvature[i + 1];
                double a = Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]) / (p.lagWidths * width);
                memory = (memory + a * epochBend(local, p.sharpBend)) / (1.0 + a);
                if (spent[i] >= cap[i] || reach.looseCover(i) <= 0 || reach.bankResistance(i) >= 0.85) continue;
                double tx = x[i + 1] - x[i - 1], tz = z[i + 1] - z[i - 1], tangent = Math.hypot(tx, tz);
                if (!(tangent > 0)) continue;
                double excess = local - Math.clamp(local, -p.tightBend, p.tightBend);
                double straighten = -p.zigzag * (curvature[i] - local) - p.tightPenalty * excess;
                double bank = (1.0 - reach.bankResistance(i)) * Math.min(1.0, reach.looseCover(i));
                double move = p.rate * p.migration * activity * width * bank *
                    (straighten + p.local * epochBend(local, p.sharpBend) + p.lagged * memory);
                double room = cap[i] - spent[i];
                double roundingRoom = Math.max(0.0, room - 2 * Math.max(Math.ulp(x[i]), Math.ulp(z[i])));
                move = Math.clamp(move, -roundingRoom, roundingRoom);
                if (move == 0.0) continue;
                double dx = move * tz / tangent, dz = -move * tx / tangent;
                double fraction = corridor.permittedMove(reach.reach, i, x[i], z[i], dx, dz);
                if (!(fraction >= 0 && fraction <= 1)) throw new IllegalArgumentException("Invalid corridor move fraction");
                nx[i] = x[i] + fraction * dx;
                nz[i] = z[i] + fraction * dz;
                double actual = Math.hypot(nx[i] - x[i], nz[i] - z[i]);
                if (actual > room) {
                    nx[i] = x[i];
                    nz[i] = z[i];
                    continue;
                }
                spent[i] += actual;
                moved |= actual > 0;
            }
            if (!moved) break;
            double[] xs = x, zs = z;
            x = nx; z = nz; nx = xs; nz = zs;
        }
        int count = 0;
        double max = 0.0, ratio = 0.0;
        for (int i = 1; i + 1 < n; i++) {
            double displacement = Math.hypot(x[i] - reach.x(i), z[i] - reach.z(i));
            if (displacement == 0.0) continue;
            count++;
            max = Math.max(max, spent[i]);
            ratio = Math.max(ratio, spent[i] / cap[i]);
        }
        if (count == 0) return new Planform.EpochMigration(key, reach, reach, 0, 0, 0, false);
        if (!legalEpochLine(reach, corridor, x, z)) {
            return new Planform.EpochMigration(key, reach, reach, 0, 0, 0, true);
        }
        return new Planform.EpochMigration(key, reach, reach.moved(x, z), count, max, ratio, false);
    }

    private static double epochBend(double c, double sharp) {
        double r = c / sharp;
        return c / (1.0 + r * r);
    }

    static boolean legalEpochLine(Planform.EpochReach reach, Planform.EpochCorridor corridor) {
        double[] x = new double[reach.size()], z = new double[reach.size()];
        for (int i = 0; i < reach.size(); i++) {
            x[i] = reach.x(i);
            z[i] = reach.z(i);
        }
        return legalEpochLine(reach, corridor, x, z);
    }

    private static boolean legalEpochLine(Planform.EpochReach reach, Planform.EpochCorridor corridor,
            double[] x, double[] z) {
        double cell = 8.0;
        for (int i = 0; i + 1 < x.length; i++) {
            cell = Math.max(cell, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
        }
        Grid lines = new Grid(cell, x.length);
        for (int i = 0; i + 1 < x.length; i++) {
            double ax = x[i], az = z[i], bx = x[i + 1], bz = z[i + 1];
            if ((ax == bx && az == bz) || !corridor.permitsSegment(reach, i, i + 1, ax, az, bx, bz)) return false;
            for (int cz = lines.cellOf(Math.min(az, bz)); cz <= lines.cellOf(Math.max(az, bz)); cz++) {
                for (int cx = lines.cellOf(Math.min(ax, bx)); cx <= lines.cellOf(Math.max(ax, bx)); cx++) {
                    for (int e = lines.first(cx, cz); e >= 0; e = lines.next[e]) {
                        if (lines.cx[e] != cx || lines.cz[e] != cz) continue;
                        int j = lines.index[e];
                        if (j + 1 == i) {
                            if (onLine(ax, az, bx, bz, x[j], z[j]) || onLine(x[j], z[j], ax, az, bx, bz)) return false;
                            continue;
                        }
                        if (epochIntersects(ax, az, bx, bz, x[j], z[j], x[j + 1], z[j + 1])) return false;
                    }
                }
            }
            lines.addSegment(ax, az, bx, bz, 0, i);
        }
        return true;
    }

    static boolean onLine(double ax, double az, double bx, double bz, double x, double z) {
        return (bx - ax) * (z - az) == (bz - az) * (x - ax)
            && x >= Math.min(ax, bx) && x <= Math.max(ax, bx) && z >= Math.min(az, bz) && z <= Math.max(az, bz);
    }

    static boolean epochIntersects(double ax, double az, double bx, double bz,
            double cx, double cz, double dx, double dz) {
        return segmentsCross(ax, az, bx, bz, cx, cz, dx, dz) ||
            onLine(ax, az, bx, bz, cx, cz) || onLine(ax, az, bx, bz, dx, dz) ||
            onLine(cx, cz, dx, dz, ax, az) || onLine(cx, cz, dx, dz, bx, bz);
    }

    @FunctionalInterface
    interface CutoffCommit {
        /** Store the proposal's archive and replacement together with its shared event receipt. */
        boolean accept(Planform.EpochReach shortened, Round6Contracts.Span former, int first, int last);
    }

    record CutoffReport(java.util.List<Planform.EpochReach> reaches, double eligibleBlocks, int attempted, int committed) {}

    static CutoffReport cutoffEpoch(java.util.List<Planform.EpochReach> eligible, Planform.Parameters p,
            Planform.EpochCorridor corridor, Round6Contracts.History history, CutoffCommit commit) {
        var reaches = Planform.orderedEligible(eligible);
        double eligibleBlocks = 0;
        for (var reach : reaches) eligibleBlocks += reach.length();
        int attempts = 0, committed = 0;
        for (int at = 0; at < reaches.size(); at++) {
            if (attempts >= 64 || history.committedCount() >= history.limits().shared()) break;
            var reach = reaches.get(at);
            if (reach.size() < 5) continue;
            var geometry = new NeckGeometry(reach, p);
            for (int i = 1; i + 3 < reach.size() && attempts < 64; i++) {
                if (history.committedCount() >= history.limits().shared()) break;
                int j = geometry.partner(reach, p, i);
                if (j < 0) continue;
                if (!history.recordAttempt(Round6Contracts.EventKind.CUTOFF)) {
                    return new CutoffReport(java.util.List.copyOf(reaches), eligibleBlocks, attempts, committed);
                }
                attempts++;
                if (!legalShortcut(reach, p, corridor, i, j)) continue;
                var shortened = reach.withoutBend(i, j);
                int before = history.committedCount();
                if (!commit.accept(shortened, reach.formerBend(i, j), i, j)) {
                    if (history.committedCount() != before) throw new IllegalStateException("Refused cutoff consumed event budget");
                    continue;
                }
                if (history.committedCount() != before + 1 ||
                    history.event(before).kind() != Round6Contracts.EventKind.CUTOFF) {
                    throw new IllegalStateException("Accepted cutoff has no shared event receipt");
                }
                reaches.set(at, shortened);
                reach = shortened;
                geometry = new NeckGeometry(reach, p);
                committed++;
            }
        }
        return new CutoffReport(java.util.List.copyOf(reaches), eligibleBlocks, attempts, committed);
    }

    private static final class NeckGeometry {
        final double[] arc;
        final int[] anchorCount;
        final Grid positions;

        NeckGeometry(Planform.EpochReach reach, Planform.Parameters p) {
            arc = new double[reach.size()];
            anchorCount = new int[reach.size() + 1];
            double widest = 0;
            for (int i = 0; i < reach.size(); i++) {
                if (i > 0) arc[i] = arc[i - 1] + reach.segmentLength(i - 1);
                anchorCount[i + 1] = anchorCount[i] + (reach.anchor(i) >= 0 ? 1 : 0);
                widest = Math.max(widest, reach.fullWidth(i));
            }
            positions = new Grid(Math.max(1.0, neckLimit(p, widest)), reach.size());
            for (int i = 1; i + 1 < reach.size(); i++) positions.add(reach.x(i), reach.z(i), 0, i);
        }

        int partner(Planform.EpochReach reach, Planform.Parameters p, int i) {
            int cx = positions.cellOf(reach.x(i)), cz = positions.cellOf(reach.z(i)), partner = -1;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int e = positions.first(cx + dx, cz + dz); e >= 0; e = positions.next[e]) {
                        if (positions.cx[e] != cx + dx || positions.cz[e] != cz + dz) continue;
                        int j = positions.index[e];
                        if (j <= i + 1 || j <= partner || anchorCount[j] != anchorCount[i + 1]) continue;
                        double width = 0.5 * (reach.fullWidth(i) + reach.fullWidth(j));
                        double neck = Math.hypot(reach.x(j) - reach.x(i), reach.z(j) - reach.z(i));
                        double length = arc[j] - arc[i];
                        if (neck > 0 && neck < neckLimit(p, width) && length - neck >= width &&
                            length >= p.neckArcRatio * neck && length >= p.neckArcWidths * width) partner = j;
                    }
                }
            }
            return partner;
        }
    }

    private static double neckLimit(Planform.Parameters p, double width) {
        return Math.max(p.neckWidths * width, width + p.neckGap);
    }

    private static boolean legalShortcut(Planform.EpochReach reach, Planform.Parameters p,
            Planform.EpochCorridor corridor, int first, int last) {
        double ax = reach.x(first), az = reach.z(first), bx = reach.x(last), bz = reach.z(last);
        double drop = reach.water(first) - reach.water(last);
        if (reach.looseCover(first) < 0.25 || reach.looseCover(last) < 0.25 || reach.bankResistance(first) >= 0.85 ||
            reach.bankResistance(last) >= 0.85 || drop < 0 || drop > p.cutoffMaxDrop ||
            drop > 0.10 * Math.hypot(bx - ax, bz - az) ||
            !corridor.permitsSegment(reach, first, last, ax, az, bx, bz)) return false;
        for (int j = 0; j + 1 < reach.size(); j++) {
            if (j >= first && j < last) continue;
            if (j == first - 1 || j == last) {
                int away = j < first ? j : j + 1;
                int shared = j < first ? first : last;
                int opposite = j < first ? last : first;
                if (onLine(ax, az, bx, bz, reach.x(away), reach.z(away)) ||
                    onLine(reach.x(shared), reach.z(shared), reach.x(away), reach.z(away),
                        reach.x(opposite), reach.z(opposite))) return false;
            } else if (epochIntersects(ax, az, bx, bz, reach.x(j), reach.z(j), reach.x(j + 1), reach.z(j + 1))) return false;
        }
        return true;
    }
}
