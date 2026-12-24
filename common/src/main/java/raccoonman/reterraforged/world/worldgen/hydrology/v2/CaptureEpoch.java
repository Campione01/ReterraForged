package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Deterministically ranks the exact epoch saddles and opens only the first bounded trials. */
final class CaptureEpoch {
    private static final int VALIDATION_LIMIT = 8;

    private record Endpoint(int node, int hops) {}

    private record Candidate(CaptureTerrainTrial.Grade grade, int passVictim, int passAggressor, float saddle,
                             double score, double drop, double victimPower, double aggressorPower,
                             double threshold, boolean floorVictim) {}

    private static final Comparator<Candidate> ORDER = Comparator.comparingDouble(Candidate::score).reversed()
        .thenComparingDouble(Candidate::saddle)
        .thenComparingInt(c -> Math.min(c.passVictim(), c.passAggressor()))
        .thenComparingInt(c -> Math.max(c.passVictim(), c.passAggressor()))
        .thenComparingInt(c -> c.grade().victim()).thenComparingInt(c -> c.grade().head());

    private final ErosionState state;
    private final FlowRouting routing;
    private final EpochDrainage topology;
    private final ErosionParameters parameters;
    private final SolveControl control;
    private final RiverCapture.StepCount count;
    private final int maxLength;
    private final double minimumDrop;
    private PriorityQueue<Candidate> ranked;

    private CaptureEpoch(ErosionState state, FlowRouting routing, EpochDrainage topology, ErosionParameters parameters,
                         double scale, SolveControl control) {
        this.state = state;
        this.routing = routing;
        this.topology = topology;
        this.parameters = parameters;
        this.control = control;
        maxLength = (int) Math.min(254.0, Math.floor(parameters.captureMaxLength / state.lattice.spacing));
        minimumDrop = parameters.captureMinDrop * scale;
        count = new RiverCapture.StepCount();
        count.step = topology.key().epoch() - 1;
        count.dividePairs = topology.divideEdges();
        count.catchmentPairs = topology.saddleCount();
        count.epochTransaction = true;
        count.cutCap = Math.min(parameters.captureMaxCut, Math.min(6.0, 0.5 * state.lattice.spacing));
    }

    static RiverCapture.EpochResult apply(ErosionState state, FlowRouting routing, EpochDrainage topology,
                                          ErosionParameters parameters, double scale, boolean[] touched,
                                          RowParallel workers, SolveControl control, StageTimer timer,
                                          BooleanSupplier recordAttempt, Predicate<CaptureTerrainTrial.Receipt> reserveEvent) {
        long start = System.nanoTime();
        var epoch = new CaptureEpoch(state, routing, topology, parameters, scale, control);
        try {
            timer.start("captureSaddles");
            return epoch.run(scale, touched, workers, timer, recordAttempt, reserveEvent);
        } finally {
            epoch.count.seconds = (System.nanoTime() - start) / 1e9;
            timer.stop();
        }
    }

    private RiverCapture.EpochResult run(double scale, boolean[] touched, RowParallel workers, StageTimer timer,
                                         BooleanSupplier recordAttempt, Predicate<CaptureTerrainTrial.Receipt> reserveEvent) {
        if (parameters.captureBudget == 0 || state.supply == null || maxLength == 0 || topology.saddleCount() == 0) {
            return new RiverCapture.EpochResult(count, null, null);
        }
        int limit = Math.min(VALIDATION_LIMIT, parameters.captureCandidates);
        ranked = new PriorityQueue<>(limit, ORDER.reversed());
        int pages = workers.threads() > 1 ? topology.residentSaddlePages() : 0;
        if (pages > 1) rankPages(pages, limit, scale, workers);
        else topology.forEachSaddle(control, saddle -> rank(saddle, limit));
        CaptureEvidence.Baseline baseline = null;
        for (Candidate candidate : ranked.stream().sorted(ORDER).toList()) {
            control.check();
            if (!recordAttempt.getAsBoolean()) break;
            count.examined++;
            timer.start("captureTrial");
            if (baseline == null) baseline = new CaptureEvidence.Baseline(state, topology, control);
            var grade = candidate.grade();
            int oldReceiver = topology.receiver(grade.victim());
            var receipt = CaptureTerrainTrial.evaluate(state, topology, baseline, workers, control, timer, grade,
                touched, count, reserveEvent);
            if (receipt != null) {
                count.committed = 1;
                return new RiverCapture.EpochResult(count, event(candidate, receipt, oldReceiver, scale), receipt);
            }
        }
        return new RiverCapture.EpochResult(count, null, null);
    }

    private void rank(Round6Contracts.Saddle saddle, int limit) {
        int first = Math.toIntExact(saddle.firstNode());
        int second = Math.toIntExact(saddle.secondNode());
        offer(limit, candidate(first, second, saddle.firstBasin(), saddle.secondBasin(), saddle.passHeight()));
        offer(limit, candidate(second, first, saddle.secondBasin(), saddle.firstBasin(), saddle.passHeight()));
    }

    // The order is strict: two saddles never share both pass nodes, and the two directions of one saddle have
    // victims in different basins. The best candidates and the counts are the same for any order of the pages.
    private void rankPages(int pages, int limit, double scale, RowParallel workers) {
        var poll = new RegularPoll(control);
        var probe = new SolveControl() {
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void check() { poll.check(); }
        };
        control.check();
        workers.forTasks(pages, page -> {
            var part = new CaptureEpoch(state, routing, topology, parameters, scale, probe);
            part.ranked = new PriorityQueue<>(limit, ORDER.reversed());
            topology.forEachSaddle(page, probe, saddle -> part.rank(saddle, limit));
            synchronized (this) {
                count.addRanking(part.count);
                for (var candidate : part.ranked) keep(limit, candidate);
            }
        });
        control.check();
    }

    private void offer(int limit, Candidate candidate) {
        if (candidate == null) return;
        count.feasible++;
        keep(limit, candidate);
    }

    private void keep(int limit, Candidate candidate) {
        if (ranked.size() == limit) {
            if (ORDER.compare(candidate, ranked.element()) >= 0) return;
            ranked.remove();
        }
        ranked.add(candidate);
    }

    private Candidate candidate(int passVictim, int passAggressor, long oldOutlet, long newOutlet, float saddle) {
        var victim = firstReach(passVictim, parameters.captureVictimArea, maxLength - 1);
        if (victim == null) return null;
        var head = firstReach(passAggressor, parameters.captureHeadArea, maxLength - victim.hops() - 1);
        if (head == null) return null;
        count.candidates++;
        int donor = victim.node();
        int aggressor = head.node();
        double drop = (double) state.z[donor] - state.z[aggressor];
        if (!(drop >= minimumDrop)) {
            count.rejectedDrop++;
            return null;
        }

        double victimSlope = RiverCapture.reachSlope(state, routing, donor, parameters.captureReach);
        double victimPower = victimSlope * Math.sqrt(routing.area[donor]);
        double aggressorPower = RiverCapture.reachSlope(state, routing, aggressor, parameters.captureReach)
            * Math.sqrt(routing.area[aggressor]);
        double threshold = RiverCapture.incisionThreshold(state, parameters, aggressor);
        boolean floorVictim = victimSlope <= Checks.FLOOR_SLOPE;
        if (floorVictim) count.floorVictims++;
        if (!(aggressorPower > threshold)) {
            count.rejectedIncision++;
            return null;
        }
        double victimPotential = state.kRock[donor] * Math.max(0, victimPower - RiverCapture.incisionThreshold(state, parameters, donor));
        double aggressorPotential = state.kRock[aggressor] * (aggressorPower - threshold);
        if (!(aggressorPotential > victimPotential)) {
            count.rejectedSteepness++;
            return null;
        }
        int oldMouth = CaptureEvidence.landMouth(state, topology, donor, oldOutlet, control);
        int newMouth = CaptureEvidence.landMouth(state, topology, passAggressor, newOutlet, control);
        if (oldMouth < 0 || newMouth < 0) {
            count.rejectedOutlet++;
            return null;
        }
        double mouthDrop = (double) state.groundAt(oldMouth) - state.groundAt(newMouth);
        if (!(mouthDrop > 0.0)) {
            count.rejectedMouth++;
            return null;
        }
        count.gatesPassed++;

        var grade = grade(victim, head, passVictim, passAggressor, oldOutlet, newOutlet);
        if (grade == null) return null;
        double chiVictim = chi(passVictim);
        double chiAggressor = chi(passAggressor);
        double chi = Math.max(0.0, chiVictim - chiAggressor) / Math.max(chiVictim, chiAggressor);
        double erosion = Math.min(1.0, (aggressorPotential - victimPotential) / aggressorPotential);
        double score = 0.55 * erosion + 0.30 * chi + 0.15 * Math.min(1.0, mouthDrop / (4.0 * minimumDrop));
        if (!Double.isFinite(score)) return null;
        return new Candidate(grade, passVictim, passAggressor, saddle, score, drop, victimPower, aggressorPower,
            threshold, floorVictim);
    }

    private Endpoint firstReach(int node, double threshold, int maxHops) {
        for (int hops = 0; hops <= maxHops && node >= 0 && CaptureEvidence.dryOwned(state, node); hops++) {
            if (routing.area[node] >= threshold) return new Endpoint(node, hops);
            node = topology.receiver(node);
        }
        return null;
    }

    private CaptureTerrainTrial.Grade grade(Endpoint victim, Endpoint head, int passVictim, int passAggressor,
                                             long oldOutlet, long newOutlet) {
        int[] path = new int[maxLength + 1];
        int node = passVictim;
        for (int i = victim.hops() - 1; i >= 0; i--) {
            path[i] = node;
            node = topology.receiver(node);
        }
        int length = victim.hops();
        node = passAggressor;
        while (length < path.length && node >= 0 && CaptureEvidence.dryOwned(state, node)) {
            path[length++] = node;
            node = topology.receiver(node);
        }
        float start = state.z[victim.node()];
        float below = start - parameters.epsilon;
        int cut = 0;
        while (cut < length && state.z[path[cut]] >= below) {
            if (CaptureTerrainTrial.protectedCut(state, path[cut])) {
                count.rejectedPath++;
                return null;
            }
            cut++;
            below -= parameters.epsilon;
        }
        if (cut == 0 || cut >= length) {
            count.rejectedLength++;
            return null;
        }
        int continuation = path[cut];
        float end = state.z[continuation];
        if (!(start > end) || topology.basinKey(continuation) != newOutlet) {
            count.rejectedPath++;
            return null;
        }
        double step = ((double) start - end) / (cut + 1);
        float[] targets = new float[cut];
        for (int i = 0; i < cut; i++) {
            float ground = state.z[path[i]];
            targets[i] = Math.min(ground, (float) (start - (i + 1) * step));
            if ((double) ground - targets[i] > count.cutCap) {
                count.rejectedCut++;
                return null;
            }
        }
        return new CaptureTerrainTrial.Grade(victim.node(), head.node(), oldOutlet, newOutlet, Arrays.copyOf(path, cut),
            targets, continuation);
    }

    private double chi(int start) {
        double chi = 0.0;
        for (int node = start, next = topology.receiver(node); next >= 0; node = next, next = topology.receiver(node)) {
            double area = Math.max(1.0, routing.area[node]);
            chi += state.lattice.distance[routing.direction[node]] * Math.sqrt(RiverCapture.CHI_AREA / area);
        }
        return chi;
    }

    private RiverCapture.Event event(Candidate candidate, CaptureTerrainTrial.Receipt receipt, int oldReceiver, double scale) {
        var event = new RiverCapture.Event();
        var grade = candidate.grade();
        var drainage = receipt.drainage();
        event.step = count.step;
        event.scale = scale;
        event.capturePoint = grade.victim();
        event.head = grade.head();
        event.passVictim = candidate.passVictim();
        event.passAggressor = candidate.passAggressor();
        event.areaMoved = drainage.movedArea();
        event.oldOutlet = Math.toIntExact(drainage.oldOutlet());
        event.newOutlet = Math.toIntExact(drainage.newOutlet());
        event.deepestCut = receipt.largestCut();
        event.cutNodes = grade.path().length;
        event.score = candidate.score();
        event.drop = candidate.drop();
        event.ksnVictim = candidate.victimPower();
        event.ksnAggressor = candidate.aggressorPower();
        event.ksThreshold = candidate.threshold();
        event.floorVictim = candidate.floorVictim();
        event.oldReceiver = oldReceiver;
        event.corridor = grade.path();
        event.epochEvidence = new RiverCapture.EpochEvidence(drainage.oldMouthBed(), drainage.newMouthBed(),
            drainage.totalGeometric(), drainage.totalWeighted(), drainage.outletMovedGeometric(), drainage.outletMovedWeighted());
        return event;
    }
}
