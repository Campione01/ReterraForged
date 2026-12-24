package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Observes the ordinary solution of the same directed edge. No second rock
 * column, credit for bank clipping, sediment release or displacement.
 */
final class KnickpointTrial {
    enum Limit { NO_DROP, NO_ACCESS, THRESHOLD, TIME, COVER, DEPTH, ENERGY, THICKNESS, RATE }

    record SectionPair(double distance, double area, double contact, double bottom, double footprint) {}
    record IncisionReceipt(double kdt, double kFoot, double threshold, double depthFactor,
                           double timeLeft, double energyVolume) {}

    // This is a scenario at the ordinary rate. Without a compatible supply
    // of energy, the geometric/rate bound is not a physically payable volume.
    record KnickReceipt(double head, double accessible, double excess, double depth,
                        double trialVolume, Limit first) {
        double retreat() { return 0; }
        double paidVolume() { return 0; }
    }

    static KnickReceipt evaluate(CutReceipt.Face lip, CutReceipt.Face foot, SectionPair faces,
                                 IncisionReceipt budget) {
        double head = Math.max(0, lip.water() - foot.water());
        double accessible = Math.max(0, Math.min(lip.control(), faces.contact())
            - Math.max(foot.control(), faces.bottom()));
        if (!(foot.lowering() > 0 && head > 0 && faces.distance() > 0 && faces.area() > 0)) {
            return new KnickReceipt(head, accessible, 0, 0, 0, Limit.NO_DROP);
        }
        double excess = Math.max(0, Math.sqrt(faces.area()) * head / faces.distance() - budget.threshold());
        Limit stop = null;
        if (!(accessible > 0 && faces.footprint() > 0)) stop = Limit.NO_ACCESS;
        else if (!(excess > 0)) stop = Limit.THRESHOLD;
        else if (!(budget.timeLeft() > 0)) stop = Limit.TIME;
        else if (lip.cover() > 0 || foot.cover() > 0) stop = Limit.COVER;
        else if (!(budget.depthFactor() > 0)) stop = Limit.DEPTH;
        if (stop != null) return new KnickReceipt(head, accessible, excess, 0, 0, stop);
        double depth = budget.kdt() * budget.kFoot() * excess * budget.timeLeft() * budget.depthFactor();
        double volume = faces.footprint() * Math.min(accessible, depth);
        Limit first = accessible <= depth ? Limit.THICKNESS : Limit.RATE;
        if (Double.isFinite(budget.energyVolume()) && budget.energyVolume() <= volume) {
            volume = Math.max(0, budget.energyVolume());
            first = Limit.ENERGY;
        }
        return new KnickReceipt(head, accessible, excess, depth, volume, first);
    }

    private final String domain;
    private final Thread coordinator;
    private final Chunk[] chunks = new Chunk[FlowRouting.CHUNKS];
    private long overhead;

    private KnickpointTrial(String domain) {
        this.domain = domain;
        coordinator = Thread.currentThread();
    }

    static KnickpointTrial open(String domain) {
        return Boolean.getBoolean("rtf.fluvial.knickTrial") ? new KnickpointTrial(domain) : null;
    }

    void begin(int count) {
        long start = StreamPowerIncision.Geology.cpu();
        for (int i = 0; i < count; i++) chunks[i] = new Chunk();
        overhead = StreamPowerIncision.Geology.cpu() - start;
    }

    Chunk chunk(int c) {
        Chunk result = chunks[c];
        result.onCoordinator = Thread.currentThread() == coordinator;
        return result;
    }

    // Worker-local records are published only after the corresponding epoch commits.
    static final class Chunk {
        final CutReceipt scalar = new CutReceipt(false);
        final StringBuilder records = new StringBuilder();
        boolean onCoordinator;
        int active, paired, hard, weak, reached, stationary, events, segments, main;
        long cpu;
        double maxSpent, maxError;

        void visit(ErosionState st, FlowRouting flow, ErosionParameters p, int i, int r, double d,
                   double ordinary, double kdt, StreamPowerIncision.Profile rock, CutReceipt receipt) {
            active++;
            segments += receipt.segments;
            maxSpent = Math.max(maxSpent, receipt.spent);
            maxError = Math.max(maxError, Math.abs(1 - (receipt.spent + receipt.remaining)));
            if (NodeFlags.fixed(st.flags[r]) || !st.epochLandAllowed(r) || !(ordinary > st.z[r])) return;
            paired++;
            double base = st.z0[i];
            // re-query the same scratch column on the receiving side of an exact contact
            rock.at(base - ordinary);
            if (!rock.hard) return;
            hard++;
            double contact = base - rock.bottom;
            if (!(contact > st.z[r])) return;
            rock.at(rock.bottom);
            if (rock.hard || rock.factor <= StreamPowerIncision.Geology.HARD_RATE) return;
            weak++;
            if (contact <= Math.max(st.z[r], base - rock.bottom)) return;
            reached++;
            // A stationary downstream bed is a separate comparison, not a claim
            // that waterfalls over a fixed base level cannot erode.
            if (!(st.lastDrop.get(r) > 0)) {
                stationary++;
                return;
            }
            events++;
            double area = flow.area[i];
            if (area >= p.areaChannel) main++;
            var channels = st.placedChannelParameters;
            double width = channels == null ? p.channelWidth(area) : channels.baseWidth(area);
            double freeboard = channels == null ? 0 : channels.freeboard;
            double footprint = Math.min(st.lattice.cellArea(), width * Math.min(width, d));
            double depthFactor = p.softIncisionCap && Double.isFinite(p.maxIncision)
                ? Math.max(0, 1 - (base - contact) / p.maxIncision) : 1;
            double k = st.kRock[i] * rock.factor;
            double threshold = p.streamPowerThreshold;
            if (p.thresholdRockExponent != 0) threshold /= p.thresholdRockExponent == 1 ? k : Math.sqrt(k);
            double cover = st.alluvium == null ? 0 : Math.max(0, st.alluvium[i] - (st.z[i] - ordinary));
            var lip = new CutReceipt.Face(ordinary, ordinary - freeboard, st.z[i] - ordinary, cover);
            var foot = new CutReceipt.Face(st.z[r], st.z[r] - freeboard, st.lastDrop.get(r),
                st.alluvium == null ? 0 : st.alluvium[r]);
            var faces = new SectionPair(d, area, contact, base - rock.bottom, footprint);
            var budget = new IncisionReceipt(kdt, k, threshold, depthFactor, receipt.remaining, Double.NaN);
            KnickReceipt result = evaluate(lip, foot, faces, budget);
            int rr = flow.receiver[r];
            double next = rr < 0 || flow.direction[r] < 0 ? Double.NaN
                : ((double) st.z[r] - st.z[rr]) / st.lattice.distance[flow.direction[r]];
            var grid = st.lattice;
            records.append("KNICK_EDGE\t").append(Math.round(st.epochOriginX + i % grid.width * grid.spacing))
                .append('\t').append(Math.round(st.epochOriginZ + i / grid.width * grid.spacing))
                .append('\t').append(Math.round(st.epochOriginX + r % grid.width * grid.spacing))
                .append('\t').append(Math.round(st.epochOriginZ + r / grid.width * grid.spacing))
                .append('\t').append(d).append('\t').append(area).append('\t').append(area >= p.areaChannel)
                .append('\t').append(lip.control()).append('\t').append(foot.control()).append('\t').append(foot.lowering())
                .append('\t').append(lip.water()).append('\t').append(foot.water()).append('\t').append(next)
                .append('\t').append(rock.material).append('\t').append(contact).append('\t').append(faces.bottom())
                .append('\t').append(footprint).append('\t').append(lip.cover()).append('\t').append(foot.cover())
                .append('\t').append(kdt).append('\t').append(k).append('\t').append(threshold).append('\t')
                .append(depthFactor).append('\t').append(receipt.remaining).append('\t').append(result.head())
                .append('\t').append(result.accessible()).append('\t').append(result.excess()).append('\t')
                .append(result.depth()).append('\t').append(result.trialVolume()).append('\t').append(result.first())
                .append('\t').append(result.paidVolume()).append('\t').append(result.retreat()).append('\n');
        }
    }

    void publish(int epoch) {
        long start = StreamPowerIncision.Geology.cpu();
        var total = new Chunk();
        long workers = 0;
        System.err.println("KNICK_BEGIN\t" + epoch + "\t" + domain);
        for (int i = 0; i < chunks.length && chunks[i] != null; i++) {
            Chunk c = chunks[i];
            chunks[i] = null;
            if (!c.records.isEmpty()) System.err.print(c.records);
            if (c.onCoordinator) overhead += c.cpu;
            else workers += c.cpu;
            total.active += c.active;
            total.paired += c.paired;
            total.hard += c.hard;
            total.weak += c.weak;
            total.reached += c.reached;
            total.stationary += c.stationary;
            total.events += c.events;
            total.segments += c.segments;
            total.main += c.main;
            total.maxSpent = Math.max(total.maxSpent, c.maxSpent);
            total.maxError = Math.max(total.maxError, c.maxError);
        }
        overhead += StreamPowerIncision.Geology.cpu() - start;
        System.err.println("KNICK_TOTAL\t" + epoch + "\t" + total.active + "\t" + total.paired + "\t" + total.hard
            + "\t" + total.weak + "\t" + total.reached + "\t" + total.stationary + "\t" + total.events
            + "\t" + total.main + "\t" + total.segments + "\t" + total.maxSpent + "\t" + total.maxError
            + "\t" + workers + "\t" + overhead);
    }
}
