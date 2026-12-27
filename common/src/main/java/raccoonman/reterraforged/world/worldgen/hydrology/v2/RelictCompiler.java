package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Present physical pieces of a real cutoff. The former geometry stays in the event's archive. */
final class RelictCompiler {
    private RelictCompiler() {}

    enum Kind {
        OPEN_BRANCH(1), OXBOW(2), WETLAND(3), DRY_PALEOCHANNEL(4);
        final int code;
        Kind(int code) { this.code = code; }
    }

    record Clip(int first, int last) {}
    record Cell(int slot, double highestSafeGround) {}
    record Component(int event, long formerSpan, Clip clip, long basin, int neckA, int neckB,
                     double plugGround, Cell[] cells) {}
    record Hydrology(boolean throughflow, boolean sealed, double standingLevel, double runoff,
                     double minimumStandingDepth, double retainedInfill) {}
    record Allocation(long allowance, int node, double unspentCubicBlocks) {}
    record State(int event, int component, int epoch, int plugs, Kind kind, double waterLevel,
                 double retainedInfill, double placedCubicBlocks, double returnedCubicBlocks) {}

    static List<Clip> physicalClips(Round6Contracts.History history, int eventId, boolean[] keep, boolean[] soft,
            double[] width, double spacing, double minimumWidths) {
        var event = cutoff(history, eventId);
        if (event == null) return List.of();
        var former = history.geometry(event.formerSpan());
        int n = former.size();
        if (keep.length != n || soft.length != n || width.length != n || !(spacing > 0) || minimumWidths < 0) {
            throw new IllegalArgumentException("Invalid physical cutoff clip");
        }
        double[] x = new double[n], z = new double[n], arc = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = former.x(i);
            z[i] = former.z(i);
            if (!(width[i] > 0) || !Double.isFinite(width[i])) throw new IllegalArgumentException("Invalid relict width");
            if (i > 0) arc[i] = arc[i - 1] + Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
        }
        keep = keep.clone();
        PlanformRelicts.shortClips(keep, soft.clone(), x, z, width, spacing);
        var clips = new ArrayList<Clip>();
        for (int i = 0; i < n; i++) {
            if (!keep[i]) continue;
            int start = i;
            while (i + 1 < n && keep[i + 1]) i++;
            if (i > start && arc[i] - arc[start] >= minimumWidths * 0.5 * (width[start] + width[i])) {
                clips.add(new Clip(start, i));
            }
        }
        return List.copyOf(clips);
    }

    /** Advance a checked retained component by one committed model epoch. Dry classification places no water. */
    static State advance(Round6Contracts.Proposal p, Round6Contracts.History history, Component part, State previous,
            Hydrology water, Allocation offer) {
        return advance(p, null, history, part, previous, water, offer, () -> {
            int plugs = (p.ground(part.neckA()) >= part.plugGround() ? 1 : 0) |
                (p.ground(part.neckB()) >= part.plugGround() ? 2 : 0);
            double depth = 0;
            for (Cell cell : part.cells()) depth = Math.max(depth, water.standingLevel() - p.ground(cell.slot()));
            return new WaterProof(plugs, depth);
        });
    }

    record WaterProof(int plugs, double depth) {}

    static State advance(Round6Contracts.Proposal p, Round6Contracts.Topology live, Round6Contracts.History history,
            Component part, State previous, Hydrology water, Allocation offer, Supplier<WaterProof> proof) {
        var event = cutoff(history, part.event());
        if (event == null) return null;
        int epoch = p.key().epoch();
        int start = part.clip().first(), end = part.clip().last();
        var former = history.geometry(event.formerSpan());
        if (p.stage() != Round6Contracts.Stage.FINE_HISTORY || !p.key().domain().equals(event.key().domain()) ||
            p.key().age() != event.key().age() || part.formerSpan() != event.formerSpan() || start < 0 || end <= start ||
            end >= former.size() || part.basin() < 0 || !Double.isFinite(part.plugGround()) ||
            epoch < event.key().epoch() || (epoch == event.key().epoch() && (offer != null || previous != null)) ||
            (previous == null ? epoch > event.key().epoch() + 1 :
                previous.event() != part.event() || previous.component() != start || previous.epoch() != epoch - 1) ||
            !(water.runoff() >= 0 && water.minimumStandingDepth() > 0 && water.retainedInfill() >= 0) ||
            !Double.isFinite(water.runoff() + water.minimumStandingDepth() + water.retainedInfill()) ||
            !Double.isFinite(water.standingLevel()) ||
            water.retainedInfill() > (previous == null ? 0 : previous.retainedInfill())) {
            throw new IllegalArgumentException("Invalid committed relict chronology");
        }
        double placed = 0;
        if (offer != null) placed = fill(p, live == null ? p.entryFlow() : live, part, offer, water, epoch - event.key().epoch());
        var checked = proof.get();
        int plugs = checked.plugs();
        Kind kind;
        double level = Double.NaN;
        if (water.throughflow() && plugs == 0) {
            kind = Kind.OPEN_BRANCH;
            level = water.standingLevel();
        } else if (water.sealed() && plugs == 3 && checked.depth() >= water.minimumStandingDepth()) {
            kind = Kind.OXBOW;
            level = water.standingLevel();
        } else {
            kind = water.runoff() >= 0.35 ? Kind.WETLAND : Kind.DRY_PALEOCHANNEL;
        }
        return new State(part.event(), start, epoch, plugs, kind, level, water.retainedInfill() + placed,
            placed, offer == null ? 0 : offer.unspentCubicBlocks() - placed);
    }

    private static double fill(Round6Contracts.Proposal p, Round6Contracts.Topology flow, Component part,
                               Allocation offer, Hydrology water, int age) {
        int source = offer.node();
        if (!flow.owned(source) || flow.basinKey(source) != part.basin() ||
            !(offer.unspentCubicBlocks() >= 0) || !Double.isFinite(offer.unspentCubicBlocks()) ||
            offer.unspentCubicBlocks() > p.mobileCubicBlocks(source)) throw new IllegalArgumentException("Invalid relict source");
        double available = offer.unspentCubicBlocks();
        double yield = p.drivers().sedimentSupply(source);
        double delivery = Math.min(1.0, water.runoff()) * Math.min(1.0, (age + 3.0) / 6.0);
        double use = available * Math.clamp(yield * delivery * p.settings().history(), 0.0, 1.0);
        var allowance = SourceLedger.Allowance.reserve(p, flow, offer.allowance(), source, use);
        if (allowance == null) return 0.0;
        Cell[] ordered = part.cells().clone();
        java.util.Arrays.sort(ordered, java.util.Comparator.comparingLong(cell -> flow.nodeKey(cell.slot())));
        int prior = -1;
        for (Cell cell : ordered) {
            p.checkCancelled();
            int slot = cell.slot();
            if (slot == prior || !Double.isFinite(cell.highestSafeGround())) {
                throw new IllegalArgumentException("Invalid relict fill support");
            }
            prior = slot;
            if (!p.writeAllowed(slot) || !flow.owned(slot) || flow.basinKey(slot) != part.basin() ||
                flow.terminal(slot) != Round6Contracts.Terminal.NONE) continue;
            double support = flow.ownedArea(slot);
            if (!(support > 0) || !Double.isFinite(support)) throw new IllegalArgumentException("Invalid support");
            float before = p.cover(slot), bed = p.bedrock(slot);
            float after = SourceLedger.payableCover(before, bed, support, allowance.remaining(), cell.highestSafeGround());
            double cubic = ((double) after - before) * support;
            if (cubic <= 0.0) continue;
            allowance.spend(Round6Contracts.MaterialTransfer.RELICT, slot, cubic);
            p.putLayers(slot, bed, after);
        }
        allowance.settle();
        return allowance.spent();
    }

    private static Round6Contracts.EventReceipt cutoff(Round6Contracts.History history, int id) {
        if (id < 0 || id >= history.committedCount()) return null;
        var event = history.event(id);
        if (event.id() != id || event.kind() != Round6Contracts.EventKind.CUTOFF) return null;
        return event;
    }
}
