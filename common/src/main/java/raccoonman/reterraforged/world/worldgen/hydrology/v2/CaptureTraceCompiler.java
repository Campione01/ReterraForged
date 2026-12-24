package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** Historical memberships from the checked pre-cut and post-cut paths of an actual committed capture. */
final class CaptureTraceCompiler {
    private CaptureTraceCompiler() {}

    enum Kind {
        EVENT(1), ACCEPTED_PASS(2), ELBOW(3), WIND_GAP(4), BEHEADED(5), FORMER_DRAINAGE(6);
        final int code;
        Kind(int code) { this.code = code; }
    }

    record Trace(Kind kind, long spanKey, int first, int last) {}
    record Receipt(Round6Contracts.EventReceipt event, List<Trace> traces) {}
    record Range(int first, int last) {
        boolean within(int count) { return first >= 0 && last >= first && last < count; }
    }

    /** All indexes address the actual compact checked paths in the event receipt. */
    record Site(int formerDeparture, int liveDeparture, Range pass, Range formerBranch, Range possibleGap) {}

    record Archived(Round6Contracts.Span former, Round6Contracts.Span current, Site site) {}

    /** A capture trial starts both paths at station zero and gives the exact last station of the checked grade. */
    static Archived archive(Round6Contracts.Span former, Round6Contracts.Span current, int lastCut) {
        if (former.size() < 2 || lastCut <= 0 || (long) lastCut + 1 >= current.size()
            || !identicalPoint(former, 0, current, 0)) {
            throw new IllegalArgumentException("Invalid capture grade extent");
        }
        int lastFormerLand = former.size() - 2;
        var formerPins = new BitSet();
        formerPins.set(1);
        formerPins.set(lastFormerLand);
        boolean separate = !identicalPoint(former, 1, current, 1);
        if (separate && lastFormerLand >= 2) formerPins.set(2);
        var currentPins = new BitSet();
        currentPins.set(lastCut);
        var old = compactIndexed(former, formerPins);
        var live = compactIndexed(current, currentPins);
        var pass = new Range(0, live.station(lastCut));
        Range branch = lastFormerLand >= 2 ? new Range(old.station(1), old.station(lastFormerLand))
            : new Range(0, old.station(1));
        Range gap = separate && lastFormerLand >= 2 ? new Range(old.station(1), old.station(2)) : null;
        return new Archived(old.span(), live.span(), new Site(0, 0, pass, branch, gap));
    }

    @FunctionalInterface
    interface DrySection {
        boolean sealedAndDry(long formerSpan, int first, int last);
    }

    static Receipt compile(Round6Contracts.History committed, int ordinal, Site site, DrySection drySection) {
        if (ordinal < 0 || ordinal >= committed.committedCount()) return null;
        var event = committed.event(ordinal);
        if (event.kind() != Round6Contracts.EventKind.CAPTURE) return null;
        if (event.id() != ordinal) throw new IllegalArgumentException("Invalid capture commit ordinal");
        long formerKey = event.formerSpan(), liveKey = event.currentSpan();
        var former = committed.geometry(formerKey);
        var live = committed.geometry(liveKey);
        int oldDeparture = site.formerDeparture(), newDeparture = site.liveDeparture();
        if (former == null || live == null || formerKey == liveKey ||
            oldDeparture < 0 || oldDeparture + 1 >= former.size() || newDeparture < 0 || newDeparture + 1 >= live.size() ||
            !site.pass().within(live.size()) || site.pass().last() <= site.pass().first() ||
            newDeparture < site.pass().first() || newDeparture > site.pass().last() ||
            !site.formerBranch().within(former.size()) || site.formerBranch().first() < oldDeparture ||
            (site.formerBranch().first() == oldDeparture && site.formerBranch().last() != oldDeparture + 1) ||
            site.formerBranch().last() <= site.formerBranch().first() ||
            !identicalPoint(former, oldDeparture, live, newDeparture) ||
            identicalPoint(former, former.size() - 1, live, live.size() - 1)) {
            throw new IllegalArgumentException("Capture site disagrees with its committed paths");
        }

        var traces = new ArrayList<Trace>(6);
        traces.add(new Trace(Kind.EVENT, liveKey, newDeparture, newDeparture));
        traces.add(new Trace(Kind.ACCEPTED_PASS, liveKey, site.pass().first(), site.pass().last()));
        int elbow = findElbow(live, site.pass());
        if (elbow >= 0) traces.add(new Trace(Kind.ELBOW, liveKey, elbow - 1, elbow + 1));
        Range gap = site.possibleGap();
        if (gap != null && gap.within(former.size()) && gap.first() > oldDeparture &&
            gap.last() > gap.first() && gap.last() <= site.formerBranch().last() &&
            drySection.sealedAndDry(formerKey, gap.first(), gap.last())) {
            traces.add(new Trace(Kind.WIND_GAP, formerKey, gap.first(), gap.last()));
        }
        traces.add(new Trace(Kind.BEHEADED, formerKey, site.formerBranch().first(), site.formerBranch().last()));
        traces.add(new Trace(Kind.FORMER_DRAINAGE, formerKey, 0, former.size() - 1));
        return new Receipt(event, List.copyOf(traces));
    }

    private static boolean identicalPoint(Round6Contracts.Span a, int i, Round6Contracts.Span b, int j) {
        return a.x(i) == b.x(j) && a.z(i) == b.z(j);
    }

    private static int findElbow(Round6Contracts.Span line, Range pass) {
        int which = -1;
        double most = Math.sqrt(0.5);
        for (int i = Math.max(1, pass.first()); i <= Math.min(line.size() - 2, pass.last()); i++) {
            double ax = line.x(i) - line.x(i - 1), az = line.z(i) - line.z(i - 1);
            double bx = line.x(i + 1) - line.x(i), bz = line.z(i + 1) - line.z(i);
            double cosine = (ax * bx + az * bz) / (Math.hypot(ax, az) * Math.hypot(bx, bz));
            if (cosine >= most || !Double.isFinite(cosine)) continue;
            most = cosine;
            which = i;
        }
        return which;
    }

    /** Compact an archived path once; keep explicit sites and breaks in either physical profile. */
    static Round6Contracts.Span compact(Round6Contracts.Span input, BitSet pinned) {
        return compactIndexed(input, pinned).span();
    }

    private record Compact(Round6Contracts.Span span, int[] indexes, int count) {
        int station(int original) {
            int station = Arrays.binarySearch(indexes, 0, count, original);
            if (station < 0) throw new IllegalArgumentException("Unpinned capture station");
            return station;
        }
    }

    private static Compact compactIndexed(Round6Contracts.Span input, BitSet pinned) {
        if (input.size() < 2) throw new IllegalArgumentException("Capture path has no downstream link");
        int[] indexes = new int[input.size()];
        int count = 0;
        for (int i = 0; i < input.size(); i++) {
            while (count >= 2 && !pinned.get(indexes[count - 1]) &&
                linear(input, indexes[count - 2], indexes[count - 1], i)) count--;
            indexes[count++] = i;
        }
        double[] x = new double[count], z = new double[count], ground = new double[count], water = new double[count];
        for (int i = 0; i < count; i++) {
            int at = indexes[i];
            x[i] = input.x(at); z[i] = input.z(at);
            ground[i] = input.ground(at); water[i] = input.water(at);
        }
        var span = new Round6Contracts.Span() {
            @Override public int size() { return x.length; }
            @Override public double x(int i) { return x[i]; }
            @Override public double z(int i) { return z[i]; }
            @Override public double ground(int i) { return ground[i]; }
            @Override public double water(int i) { return water[i]; }
        };
        return new Compact(span, indexes, count);
    }

    private static boolean linear(Round6Contracts.Span path, int first, int middle, int last) {
        double ax = path.x(middle) - path.x(first), az = path.z(middle) - path.z(first);
        double bx = path.x(last) - path.x(first), bz = path.z(last) - path.z(first);
        if (ax * bz != az * bx || (bx == 0 && bz == 0)) return false;
        double t = Math.abs(bx) > Math.abs(bz) ? ax / bx : az / bz;
        return t > 0 && t < 1 && interpolate(path.ground(first), path.ground(last), t, path.ground(middle)) &&
            interpolate(path.water(first), path.water(last), t, path.water(middle));
    }

    private static boolean interpolate(double a, double b, double t, double mid) {
        if (Double.isNaN(a) && Double.isNaN(b)) return Double.isNaN(mid);
        return Double.isFinite(a) && Double.isFinite(b) && mid == a + (b - a) * t;
    }
}
