package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Span;

/** Compiles capture inspection facts against the final, independently composed block surface. */
final class CaptureTraceAssembly {
    private static final double TRACE_RADIUS = Math.sqrt(0.5);

    record Result(List<CaptureTraceCompiler.Receipt> captures, List<PointMembershipIndex.Entry> entries) {}

    /** Read the composed columns only after the placement pass has finished. */
    static StoredForm finish(EpochEventHistory history, StoredForm finalForm, TerraceDrainage.BlockBase blockBase,
                             SolveControl control) {
        var traces = compile(history, finalForm, blockBase, control);
        if (traces.captures().isEmpty()) return finalForm;
        var facts = finalForm.landformFacts();
        var entries = new ArrayList<>(facts.entries());
        entries.addAll(traces.entries());
        var merged = LandformFacts.of(traces.captures(), facts.valleys(), entries, facts.activePieces())
            .withHistoryFeatures(facts.relicts(), facts.treads());
        return finalForm.withLandformFacts(merged);
    }

    static Result compile(EpochEventHistory history, StoredForm finalForm, TerraceDrainage.BlockBase blockBase,
                          SolveControl control) {
        if (history == null || history.publishedCount() == 0 || history.committedCaptures() == 0) {
            return new Result(List.of(), List.of());
        }
        var captures = new ArrayList<CaptureTraceCompiler.Receipt>();
        var entries = new ArrayList<PointMembershipIndex.Entry>();
        var dry = blockBase == null ? null : new DryBlocks(new FluvialReader(finalForm), blockBase.source(), control);
        for (int i = 0; i < history.publishedCount(); i++) {
            control.check();
            var event = history.event(i);
            if (event.kind() != Round6Contracts.EventKind.CAPTURE) continue;
            var site = history.captureSite(event.id());
            if (site == null) throw new IllegalStateException("committed capture lacks its checked trace stations");
            var former = history.geometry(event.formerSpan());
            var current = history.geometry(event.currentSpan());
            var receipt = CaptureTraceCompiler.compile(history, i, site,
                (key, first, last) -> dry != null && key == event.formerSpan() && dry.check(former, first, last, current));
            captures.add(receipt);
            int capturePiece = 0;
            for (var trace : receipt.traces()) {
                switch (trace.kind()) {
                    case EVENT, ACCEPTED_PASS, ELBOW -> capturePiece = coverage(entries, Membership.CAPTURE, event.id(),
                        capturePiece, current, trace, control);
                    case FORMER_DRAINAGE -> coverage(entries, Membership.FORMER_COURSE, event.id(), 0, former, trace, control);
                    case WIND_GAP, BEHEADED -> { } // The reader derives local ranges from the stored traces.
                }
            }
        }
        return new Result(List.copyOf(captures), List.copyOf(entries));
    }

    /** The local index is reproducible from the archived paths and trace ranges, including after reload. */
    static List<PointMembershipIndex.Entry> localEntries(EpochHistoryFacts history, LandformFacts facts) {
        if (facts.captures().isEmpty()) return List.of();
        var entries = new ArrayList<PointMembershipIndex.Entry>();
        for (var receipt : facts.captures()) {
            var event = receipt.event();
            var archived = history.events().get(Math.toIntExact(event.id()));
            for (var trace : receipt.traces()) {
                Membership kind = switch (trace.kind()) {
                    case EVENT -> Membership.CAPTURE_EVENT;
                    case ACCEPTED_PASS -> Membership.ACCEPTED_PASS;
                    case ELBOW -> Membership.ELBOW;
                    case WIND_GAP -> Membership.WIND_GAP;
                    case BEHEADED -> Membership.BEHEADED;
                    case FORMER_DRAINAGE -> null; // Already indexed as FORMER_COURSE.
                };
                if (kind == null) continue;
                var span = trace.spanKey() == event.formerSpan() ? archived.former() : archived.current();
                coverage(entries, kind, event.id(), 0, span, trace, SolveControl.NONE);
            }
        }
        return entries;
    }

    private static int coverage(List<PointMembershipIndex.Entry> entries, Membership kind, long event, int piece,
                                Span line, CaptureTraceCompiler.Trace trace, SolveControl control) {
        if (trace.first() == trace.last()) {
            int x = Math.toIntExact(Math.round(line.x(trace.first())));
            int z = Math.toIntExact(Math.round(line.z(trace.first())));
            entries.add(new PointMembershipIndex.Entry(kind, event, piece++, new PointMembershipIndex.Rectangle(x, z, x, z)));
        } else {
            for (int i = trace.first(); i < trace.last(); i++) {
                if ((i & 1023) == 0) control.check();
                entries.add(new PointMembershipIndex.Entry(kind, event, piece++, band(line, i)));
            }
        }
        return piece;
    }

    private static PointMembershipIndex.Band band(Span line, int i) {
        return new PointMembershipIndex.Band(line.x(i), line.z(i), line.x(i + 1), line.z(i + 1), TRACE_RADIUS, TRACE_RADIUS);
    }

    private static final class DryBlocks {
        private final FluvialReader reader;
        private final TerraceDrainage.HeightSource source;
        private final SolveControl control;
        private final BlockSample sample = new BlockSample();

        DryBlocks(FluvialReader reader, TerraceDrainage.HeightSource source, SolveControl control) {
            this.reader = reader;
            this.source = source;
            this.control = control;
        }

        boolean check(Span former, int first, int last, Span current) {
            for (int i = first; i < last; i++) {
                var segment = band(former, i);
                for (int j = 0; j < current.size() - 1; j++) {
                    if ((j & 1023) == 0) control.check();
                    if (intersects(segment, current.x(j), current.z(j), current.x(j + 1), current.z(j + 1))) return false;
                }
                if (!dryBand(segment)) return false;
            }
            return true;
        }

        private boolean dryBand(PointMembershipIndex.Band segment) {
            var bounds = segment.bounds();
            double dx = segment.x1() - segment.x0(), dz = segment.z1() - segment.z0();
            boolean byX = Math.abs(dx) >= Math.abs(dz);
            double start = byX ? segment.x0() : segment.z0(), across = byX ? segment.z0() : segment.x0();
            double along = byX ? dx : dz, lateral = byX ? dz : dx;
            int from = byX ? bounds.minX() : bounds.minZ(), to = byX ? bounds.maxX() : bounds.maxZ();
            int low = byX ? bounds.minZ() : bounds.minX(), high = byX ? bounds.maxZ() : bounds.maxX();
            boolean observed = false;
            for (long u = from; u <= to; u++) {
                if ((u & 255) == 0) control.check();
                double t = Math.clamp((u - start) / along, 0.0, 1.0);
                double center = across + lateral * t;
                // At slope at most one, the half-diagonal band can reach at most one transverse block from this line.
                int first = Math.max(low, (int) Math.floor(center - 1));
                int last = Math.min(high, (int) Math.ceil(center + 1));
                for (long v = first; v <= last; v++) {
                    int x = (int) (byX ? u : v), z = (int) (byX ? v : u);
                    if (Double.isNaN(segment.station(x, z))) continue;
                    float raw = source.height(x, z);
                    if (!Float.isFinite(raw)) return false;
                    reader.sample(x, z, raw, sample);
                    if (sample.exactColumn != null && sample.exactColumn.wet() != Round6Contracts.WetKind.DRY) return false;
                    if (!sample.owned || !Double.isFinite(sample.height) || !Double.isNaN(sample.water)
                        || !Double.isNaN(sample.bed) || sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE
                        || sample.landform == BlockSample.SEA || sample.landform == BlockSample.OPEN_BRANCH
                        || sample.landform == BlockSample.OXBOW) return false;
                    observed = true;
                }
            }
            return observed;
        }
    }

    private static boolean intersects(PointMembershipIndex.Band section, double x0, double z0, double x1, double z1) {
        double ax = section.x0(), az = section.z0(), bx = section.x1(), bz = section.z1();
        return overlaps(ax, bx, x0, x1) && overlaps(az, bz, z0, z1)
            && opposite(side(ax, az, bx, bz, x0, z0), side(ax, az, bx, bz, x1, z1))
            && opposite(side(x0, z0, x1, z1, ax, az), side(x0, z0, x1, z1, bx, bz));
    }

    private static boolean overlaps(double a, double b, double c, double d) {
        return Math.max(a, b) >= Math.min(c, d) && Math.max(c, d) >= Math.min(a, b);
    }

    private static double side(double ax, double az, double bx, double bz, double cx, double cz) {
        return (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
    }

    private static boolean opposite(double a, double b) { return (a <= 0 && b >= 0) || (b <= 0 && a >= 0); }
}
