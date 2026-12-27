package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;

/** Carries externally checked cutoff components and actual planation stamps through committed epochs. */
final class RelictTerraceAssembly {
    private static final int PROTECTED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;

    private RelictTerraceAssembly() {}

    /** Rebuild inspection geometry from the archive, including bends with no surviving physical clip. */
    static List<PointMembershipIndex.Entry> localEntries(EpochHistoryFacts history, LandformFacts facts) {
        if (history.events().isEmpty() && facts.relicts().isEmpty()) return List.of();
        var entries = new ArrayList<PointMembershipIndex.Entry>();
        // Archived spans carry a centreline only. Use the same half-block diagonal as a capture trace.
        double radius = Math.sqrt(0.5);
        for (var event : history.events()) {
            if (event.receipt().kind() != Round6Contracts.EventKind.CUTOFF) continue;
            var line = event.former();
            for (int i = 0; i + 1 < line.size(); i++) {
                if (line.x(i) == line.x(i + 1) && line.z(i) == line.z(i + 1)) continue;
                var band = new PointMembershipIndex.Band(line.x(i), line.z(i), line.x(i + 1), line.z(i + 1), radius, radius);
                entries.add(new PointMembershipIndex.Entry(Membership.FORMER_COURSE, event.receipt().id(), i, band));
            }
        }
        if (!facts.relicts().isEmpty()) {
            var types = new HashMap<Long, Membership>();
            for (var component : facts.relicts()) {
                types.put(component.id(), switch (component.kind()) {
                    case OPEN_BRANCH -> Membership.OPEN_BRANCH;
                    case OXBOW -> Membership.OXBOW;
                    case WETLAND -> Membership.WETLAND;
                    case DRY_PALEOCHANNEL -> Membership.DRY_PALEOCHANNEL;
                });
            }
            for (var piece : facts.entries()) {
                if (piece.kind() != Membership.RELICT) continue;
                var kind = types.get(piece.id());
                if (kind != null) entries.add(new PointMembershipIndex.Entry(kind, piece.id(), piece.piece(), piece.coverage()));
            }
        }
        return List.copyOf(entries);
    }

    record Result(List<Relict> components, TerraceFloors floors, Round6Contracts.EpochKey key,
                  Round6Contracts.Settings settings, Round6Contracts.ReliefHistory relief, double placedCubicBlocks) {}
    record Product(List<PointMembershipIndex.Entry> memberships, List<LandformFacts.Relict> relicts,
                   List<LandformFacts.Tread> treads, byte[] terraceLevels) {}
    private record Credit(double thickness, double cover) {}
    private record Relict(long id, long formerId, long basin, Round6Contracts.Span former, RelictCompiler.Clip clip,
                          double width, RelictCompiler.State state, Map<Integer, Credit> credits) {}
    private record Column(int x, int z, int slot, double ground) {}
    private record Footprint(List<Column> columns, Map<Long, Column> byPosition) {}
    private record Station(int reach, int station, double width, double bank) {}

    /** Source direction and basin are sampled before the epoch may capture or move a divide. */
    static TerraceFloors stamp(ErosionState state, Round6Contracts.Topology entry, Round6Contracts.EpochKey key,
                               float[] original, SolveControl control) {
        var record = state.floorRecord;
        if (record == null) return TerraceFloors.NONE;
        var result = new TerraceFloors.Builder();
        for (int from = 0; from < state.lattice.size; from += 4096) {
            control.check();
            int to = Math.min(state.lattice.size, from + 4096);
            for (int node = record.next(from, to); node < to; node = record.next(node + 1, to)) {
                if (record.step(node) != key.epoch() || !entry.owned(node)) continue;
                int source = record.source(node);
                if (source < 0 || source >= entry.nodeCount() || !entry.owned(source)) continue;
                int receiver = entry.receiver(source);
                long basin = entry.basinKey(source);
                if (receiver < 0 || basin < 0 || entry.basinKey(node) != basin) continue;
                double dx = entry.x(receiver) - entry.x(source), dz = entry.z(receiver) - entry.z(source);
                double bank = dx * (entry.z(node) - entry.z(source)) - dz * (entry.x(node) - entry.x(source));
                if (bank == 0) continue;
                result.add(node, source, receiver, key.epoch(), basin, bank > 0 ? 1 : -1,
                    original == null ? state.z0[node] : original[node]);
            }
        }
        return result.build();
    }

    static Result advance(ErosionState state, Round6Contracts.Topology live, Round6Contracts.Proposal proposal,
                          Round6Contracts.History history, Result previous, Planform.Parameters planform,
                          AdaptiveEpochInput adaptive, TerraceFloors stamps, SolveControl control) {
        var floors = previous == null ? TerraceFloors.NONE : previous.floors();
        if (stamps != null) floors = floors.with(stamps);
        var components = new ArrayList<Relict>();
        double placed = 0;
        if (adaptive != null && planform != null && planform.active()) {
            var survey = new Survey(state, live, adaptive, control);
            if (previous != null) {
                for (var old : previous.components()) {
                    var retained = compile(survey, proposal, history, old, old.state());
                    if (retained == null) continue;
                    components.add(retained);
                    placed += retained.state().placedCubicBlocks();
                }
            }
            for (int id = 0; id < history.committedCount(); id++) {
                var event = history.event(id);
                if (event.kind() != Round6Contracts.EventKind.CUTOFF || !event.key().equals(proposal.key())) continue;
                var former = history.geometry(event.formerSpan());
                if (!(history.geometry(event.currentSpan()) instanceof Planform.EpochReach current)) continue;
                double width = neckWidth(former, current);
                if (!(width > 0)) continue;
                var keep = new boolean[former.size()];
                var soft = new boolean[former.size()];
                var widths = new double[former.size()];
                Arrays.fill(widths, width);
                for (int i = 0; i < keep.length; i++) {
                    keep[i] = survey.available(former.x(i), former.z(i), event.oldBasin()) &&
                        distance(current, former.x(i), former.z(i)) >= (width + maximumWidth(current)) * 0.5 + 1;
                }
                for (var clip : RelictCompiler.physicalClips(history, id, keep, soft, widths, planform.outSpacing,
                         planform.relictMinWidths)) {
                    long componentId = ((long) id << 32) | Integer.toUnsignedLong(clip.first());
                    var seed = new Relict(componentId, event.formerSpan(), event.oldBasin(), former, clip, width, null, Map.of());
                    var checked = compile(survey, proposal, history, seed, null);
                    if (checked != null) components.add(checked);
                }
            }
        }
        return new Result(List.copyOf(components), floors, proposal.key(), proposal.settings(),
            proposal.drivers().baseLevelHistory(), placed);
    }

    private static Relict compile(Survey survey, Round6Contracts.Proposal proposal, Round6Contracts.History history,
                                  Relict relict, RelictCompiler.State previous) {
        var event = history.event((int) (relict.id() >>> 32));
        var former = relict.former();
        var current = history.geometry(event.currentSpan());
        var clip = relict.clip();
        int last = clip.last();
        double radius = relict.width() * 0.5;
        if (!survey.openGroove(former, clip, relict.basin(), radius)) return null;
        var footprint = survey.footprint(former, clip, relict.basin(), radius, current, maximumWidth(current) * 0.5);
        if (footprint == null) return null;
        int neckA = survey.slot(former.x(0), former.z(0)), tail = former.size() - 1;
        int neckB = survey.slot(former.x(tail), former.z(tail));
        if (neckA < 0 || neckB < 0) return null;
        double level = former.water(last);
        int lake = survey.lake(footprint);
        boolean sealed = false;
        if (lake >= 0) {
            double lakeLevel = survey.state.lakeLevel[lake];
            sealed = lakeLevel <= level && survey.closed(footprint, lakeLevel, relict.basin());
            if (sealed) level = lakeLevel;
        }
        boolean through = survey.follows(former, relict.basin()) && survey.wetCentre(former, clip, relict.basin(), level);
        var slots = new TreeMap<Integer, RelictCompiler.Cell>();
        var credits = new TreeMap<Integer, Credit>();
        double retained = 0, runoff = 0;
        for (var point : footprint.columns()) {
            runoff += proposal.drivers().runoff(point.slot());
            if (slots.containsKey(point.slot()) || !survey.fullCell(point.slot(), footprint) ||
                !proposal.writeAllowed(point.slot())) continue;
            double clearance = survey.fillCeiling(point.slot(), level);
            if (!Double.isFinite(clearance)) continue;
            int node = point.slot();
            slots.put(node, new RelictCompiler.Cell(node, clearance));
            var before = relict.credits().get(node);
            if (before == null) continue;
            double cover = proposal.cover(node);
            double removed = Math.max(survey.state.lastDrop.get(node), before.cover() - cover);
            double remaining = Math.min(cover, Math.max(0, before.thickness() - removed));
            if (remaining > 0) {
                credits.put(node, new Credit(remaining, cover));
                retained += remaining * survey.live.ownedArea(node);
            }
        }
        if (previous != null) retained = Math.min(retained, previous.retainedInfill());
        runoff /= footprint.columns().size();
        int source = previous == null || sealed || through ? -1 : survey.source(slots, proposal, relict.basin());
        var cells = slots.values().toArray(RelictCompiler.Cell[]::new);
        double[] oldCover = new double[cells.length];
        for (int i = 0; i < cells.length; i++) oldCover[i] = proposal.cover(cells[i].slot());
        var component = new RelictCompiler.Component((int) event.id(), event.formerSpan(), clip, relict.basin(),
            neckA, neckB, level, cells);
        var water = new RelictCompiler.Hydrology(through, sealed, level, runoff, 1, retained);
        var offer = source < 0 ? null : new RelictCompiler.Allocation(relict.id(), source, proposal.mobileCubicBlocks(source));
        double standing = level;
        var state = RelictCompiler.advance(proposal, survey.live, history, component, previous, water, offer,
            () -> survey.waterProof(former, tail, footprint, standing, relict.basin()));
        for (int i = 0; i < cells.length; i++) {
            int node = cells[i].slot();
            double cover = proposal.cover(node);
            double added = cover - oldCover[i];
            if (added <= 0) continue;
            var existing = credits.get(node);
            credits.put(node, new Credit(added + (existing == null ? 0 : existing.thickness()), cover));
        }
        return new Relict(relict.id(), relict.formerId(), relict.basin(), former, clip, relict.width(), state, Map.copyOf(credits));
    }

    private static double neckWidth(Round6Contracts.Span former, Planform.EpochReach current) {
        double width = Double.POSITIVE_INFINITY;
        for (int end : new int[]{0, former.size() - 1}) {
            int match = -1;
            for (int i = 0; i < current.size(); i++) {
                if (former.x(end) == current.x(i) && former.z(end) == current.z(i)) { match = i; break; }
            }
            if (match < 0) return Double.NaN;
            width = Math.min(width, current.fullWidth(match));
        }
        return width;
    }

    private static double maximumWidth(Round6Contracts.Span line) {
        double width = 0;
        if (line instanceof Planform.EpochReach reach) {
            for (int i = 0; i < line.size(); i++) width = Math.max(width, reach.fullWidth(i));
        }
        return width;
    }

    private static double distance(Round6Contracts.Span line, double x, double z) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i + 1 < line.size(); i++) best = Math.min(best, distance(line, i, x, z));
        return best;
    }

    private static double distance(Round6Contracts.Span line, int at, double x, double z) {
        double ax = line.x(at), az = line.z(at);
        double dx = line.x(at + 1) - ax, dz = line.z(at + 1) - az;
        double t = Math.clamp(((x - ax) * dx + (z - az) * dz) / (dx * dx + dz * dz), 0, 1);
        return Math.hypot(x - ax - t * dx, z - az - t * dz);
    }

    private static final class Survey {
        private final ErosionState state;
        private final Round6Contracts.Topology live;
        private final AdaptiveEpochInput adaptive;
        private final SolveControl control;

        Survey(ErosionState state, Round6Contracts.Topology live, AdaptiveEpochInput adaptive, SolveControl control) {
            this.state = state;
            this.live = live;
            this.adaptive = adaptive;
            this.control = control;
        }

        int slot(double x, double z) {
            long c = Math.round((x - state.epochOriginX) / state.lattice.spacing);
            long r = Math.round((z - state.epochOriginZ) / state.lattice.spacing);
            return c >= 0 && c < state.lattice.width && r >= 0 && r < state.lattice.height
                ? (int) (r * state.lattice.width + c) : -1;
        }

        boolean available(double x, double z, long basin) {
            return column((int) Math.round(x), (int) Math.round(z), basin) != null;
        }

        Column column(int x, int z, long basin) {
            int node = slot(x, z);
            if (node < 0 || !live.owned(node) || live.basinKey(node) != basin ||
                live.terminal(node) != Round6Contracts.Terminal.NONE) return null;
            var site = adaptive.domain().source().exactSample(x, z);
            if (site == null || site.kind() != AdaptiveDrainage.Kind.OWNED || site.terminal() != Round6Contracts.Terminal.NONE) return null;
            double u = (x - state.epochOriginX) / state.lattice.spacing;
            double v = (z - state.epochOriginZ) / state.lattice.spacing;
            int left = (int) Math.floor(u), right = (int) Math.ceil(u);
            int top = (int) Math.floor(v), bottom = (int) Math.ceil(v);
            if (left < 0 || right >= state.lattice.width || top < 0 || bottom >= state.lattice.height) return null;
            double ground = ErosionSolver.baseAt(site.base().elevation(), state.seaLevel, state.adaptiveDatumScale);
            for (int row = top; row <= bottom; row++) {
                for (int col = left; col <= right; col++) {
                    int at = row * state.lattice.width + col;
                    if (!live.owned(at) || live.basinKey(at) != basin) return null;
                    double weight = (1 - Math.abs(u - col)) * (1 - Math.abs(v - row));
                    ground += weight * ((double) state.groundAt(at) - state.z0[at]);
                }
            }
            return Double.isFinite(ground) ? new Column(x, z, node, ground) : null;
        }

        boolean openGroove(Round6Contracts.Span line, RelictCompiler.Clip clip, long basin, double radius) {
            for (int i = clip.first(); i < clip.last(); i++) {
                double x = 0.5 * (line.x(i) + line.x(i + 1)), z = 0.5 * (line.z(i) + line.z(i + 1));
                double dx = line.x(i + 1) - line.x(i), dz = line.z(i + 1) - line.z(i), len = Math.hypot(dx, dz);
                double ox = dz * radius / len, oz = -dx * radius / len;
                var centre = column((int) Math.round(x), (int) Math.round(z), basin);
                var left = column((int) Math.round(x + ox), (int) Math.round(z + oz), basin);
                var right = column((int) Math.round(x - ox), (int) Math.round(z - oz), basin);
                if (centre == null || left == null || right == null ||
                    !(centre.ground() + 0.25 <= Math.min(left.ground(), right.ground()))) return false;
            }
            return true;
        }

        Footprint footprint(Round6Contracts.Span old, RelictCompiler.Clip clip, long basin, double radius,
                            Round6Contracts.Span active, double activeRadius) {
            var columns = new ArrayList<Column>();
            var byPosition = new HashMap<Long, Column>();
            for (int i = clip.first(); i < clip.last(); i++) {
                int x0 = (int) Math.ceil(Math.min(old.x(i), old.x(i + 1)) - radius);
                int x1 = (int) Math.floor(Math.max(old.x(i), old.x(i + 1)) + radius);
                int z0 = (int) Math.ceil(Math.min(old.z(i), old.z(i + 1)) - radius);
                int z1 = (int) Math.floor(Math.max(old.z(i), old.z(i + 1)) + radius);
                for (int z = z0; z <= z1; z++) {
                    control.check();
                    for (int x = x0; x <= x1; x++) {
                        if (distance(old, i, x, z) > radius) continue;
                        long key = BlockWindow.key(x, z);
                        if (byPosition.containsKey(key)) continue;
                        if (distance(active, x, z) <= activeRadius) return null;
                        var point = column(x, z, basin);
                        if (point == null) return null;
                        byPosition.put(key, point);
                        columns.add(point);
                    }
                }
            }
            return columns.isEmpty() ? null : new Footprint(columns, byPosition);
        }

        int lake(Footprint footprint) {
            int lake = -1;
            for (var column : footprint.columns()) {
                int id = state.lakeId.get(column.slot());
                if (id < 0) continue;
                if (lake >= 0 && id != lake) return -1;
                lake = id;
            }
            return lake;
        }

        boolean closed(Footprint footprint, double level, long basin) {
            int wet = 0;
            for (var column : footprint.columns()) {
                if (column.ground() >= level) continue;
                // A certified local sheet has no open or unresolved cardinal escape.
                if (state.lakeId.get(column.slot()) < 0) return false;
                wet++;
                for (int d = 0; d < 8; d += 2) {
                    int x = column.x() + Lattice.DX[d], z = column.z() + Lattice.DZ[d];
                    if (footprint.byPosition().containsKey(BlockWindow.key(x, z))) continue;
                    var rim = column(x, z, basin);
                    if (rim == null || rim.ground() < level) return false;
                }
            }
            return wet != 0;
        }

        boolean wetCentre(Round6Contracts.Span old, RelictCompiler.Clip clip, long basin, double level) {
            for (int i = clip.first(); i <= clip.last(); i++) {
                var point = column((int) Math.round(old.x(i)), (int) Math.round(old.z(i)), basin);
                if (point == null || !(point.ground() < level) || live.weightedArea(point.slot()) < adaptive.channelArea()) return false;
            }
            return true;
        }

        boolean follows(Round6Contracts.Span old, long basin) {
            int previous = -1;
            for (int i = 0; i < old.size(); i++) {
                int here = slot(old.x(i), old.z(i));
                if (here < 0 || !live.owned(here) || live.basinKey(here) != basin) return false;
                if (previous >= 0 && previous != here && live.receiver(previous) != here) return false;
                previous = here;
            }
            return slot(old.x(0), old.z(0)) != previous;
        }

        boolean fullCell(int node, Footprint footprint) {
            double half = state.lattice.spacing * 0.5;
            int x0 = (int) Math.ceil(live.x(node) - half), x1 = (int) Math.ceil(live.x(node) + half);
            int z0 = (int) Math.ceil(live.z(node) - half), z1 = (int) Math.ceil(live.z(node) + half);
            for (int z = z0; z < z1; z++) {
                for (int x = x0; x < x1; x++) {
                    if (!footprint.byPosition().containsKey(BlockWindow.key(x, z))) return false;
                }
            }
            return true;
        }

        double fillCeiling(int node, double level) {
            if (state.lakeId.get(node) >= 0 || (state.flags[node] & PROTECTED) != 0 ||
                state.floorRecord != null && state.floorRecord.step(node) != 0) return Double.NaN;
            double ceiling = level;
            for (int offset : state.lattice.offset) {
                int next = node + offset;
                if (state.lakeId.get(next) >= 0 || (state.flags[next] & PROTECTED) != 0) return Double.NaN;
                if (live.receiver(next) == node) ceiling = Math.min(ceiling, Math.nextDown(state.groundAt(next)));
            }
            return ceiling;
        }

        int source(Map<Integer, RelictCompiler.Cell> cells, Round6Contracts.Proposal proposal, long basin) {
            int source = -1;
            for (int node : cells.keySet()) {
                for (int offset : state.lattice.offset) {
                    int near = node + offset;
                    if (!live.owned(near) || live.basinKey(near) != basin || !proposal.writeAllowed(near) ||
                        (state.flags[near] & (PROTECTED | NodeFlags.FLOODPLAIN)) != NodeFlags.FLOODPLAIN ||
                        !(proposal.mobileCubicBlocks(near) > 0)) continue;
                    if (source < 0 || near < source) source = near;
                }
            }
            return source;
        }

        RelictCompiler.WaterProof waterProof(Round6Contracts.Span former, int tail, Footprint footprint,
                                             double level, long basin) {
            int plugs = 0;
            for (int endpoint : new int[]{0, tail}) {
                var neck = column((int) Math.round(former.x(endpoint)), (int) Math.round(former.z(endpoint)), basin);
                if (neck != null && neck.ground() >= level) plugs |= endpoint == 0 ? 1 : 2;
            }
            double depth = 0;
            for (var point : footprint.columns()) {
                var after = column(point.x(), point.z(), basin);
                if (after != null) depth = Math.max(depth, level - after.ground());
            }
            return new RelictCompiler.WaterProof(plugs, depth);
        }
    }

    static Product finish(Result result, ErosionState state, ChannelNetwork network, FlowRouting flow,
                          AdaptiveDrainage.Snapshot adaptiveFlow, HydrologyInput input, SolveControl control) {
        if (result == null) return new Product(List.of(), List.of(), List.of(), null);
        var memberships = new ArrayList<PointMembershipIndex.Entry>();
        var relicts = new ArrayList<LandformFacts.Relict>();
        for (var part : result.components()) {
            var compiled = part.state();
            var clip = part.clip();
            for (int i = clip.first(); i < clip.last(); i++) {
                var old = part.former();
                double radius = part.width() * 0.5;
                memberships.add(new PointMembershipIndex.Entry(Membership.RELICT, part.id(), i - clip.first(),
                    new PointMembershipIndex.Band(old.x(i), old.z(i), old.x(i + 1), old.z(i + 1), radius, radius)));
            }
            relicts.add(new LandformFacts.Relict(part.id(), compiled.event(), part.formerId(), clip.first(), clip.last(),
                part.basin(), compiled.epoch(), compiled.plugs(), compiled.kind(), compiled.waterLevel(), compiled.retainedInfill()));
        }
        var treads = input.erosion.terraces ? terraces(result, state, network, flow, input, control) : List.<TerraceCompiler.Tread>of();
        byte[] levels = treads.isEmpty() ? null : new byte[state.lattice.size];
        for (var tread : treads) {
            for (int i = 0; i < tread.size(); i++) {
                int node = tread.node(i);
                double x = input.originX + node % state.lattice.width * input.spacing;
                double z = input.originZ + node / state.lattice.width * input.spacing;
                double half = input.spacing * 0.5;
                var area = new PointMembershipIndex.Rectangle((int) Math.ceil(x - half), (int) Math.ceil(z - half),
                    (int) Math.ceil(x + half) - 1, (int) Math.ceil(z + half) - 1);
                memberships.add(new PointMembershipIndex.Entry(Membership.TERRACE, tread.surface, i, area));
                if (state.lakeId.get(node) < 0 && (state.flags[node] & PROTECTED) == 0 &&
                    Math.abs(state.groundAt(node) - tread.height(i)) <= 1) levels[node] = (byte) tread.level;
            }
        }
        return new Product(List.copyOf(memberships), List.copyOf(relicts), treads.stream().map(LandformFacts.Tread::of).toList(), levels);
    }

    private static List<TerraceCompiler.Tread> terraces(Result result, ErosionState state, ChannelNetwork network,
                                                        FlowRouting flow, HydrologyInput input, SolveControl control) {
        var record = state.floorRecord;
        if (record == null || result.floors().size() == 0) return List.of();
        var stamped = result.floors();
        var floors = stamped.only(i -> record.step(stamped.node(i)) == stamped.epoch(i)
            && record.source(stamped.node(i)) == stamped.source(i));
        if (floors.size() == 0) return List.of();
        int[] basin = basins(state, flow, input, control);
        var stations = new HashMap<Integer, Station>();
        var needed = new java.util.HashSet<Integer>();
        for (int i = 0; i < floors.size(); i++) needed.add(floors.source(i));
        boolean levees = RiverPieces.LEVEES.on();
        for (var stream : network.streams) {
            int start = 0;
            for (int reach : stream.reaches) {
                var nodes = network.reaches.get(reach).nodes;
                for (int j = 0; j < nodes.length; j++) {
                    if (!needed.contains(nodes[j])) continue;
                    if (levees && stream.kinds != null && stream.kinds.gorgeAt(start + j)) continue;
                    int at = Arrays.binarySearch(stream.param, 0, stream.mouthVertex + 1, start + j);
                    double bank = Planform.lerp(stream.water, at < 0 ? -at - 1 + fraction(stream.param, -at - 1, start + j) : at)
                        + network.params.freeboard;
                    stations.put(nodes[j], new Station(nodes[0], j, network.params.baseWidth(flow.area[nodes[j]]), bank));
                }
                start += nodes.length;
            }
        }
        var currentFloor = new HashMap<Integer, Double>();
        for (int i = 0; i < floors.size(); i++) {
            int node = floors.node(i);
            if (result.key().epoch() - floors.epoch(i) >= result.settings().terraceAbandonmentSteps() ||
                !sameRoute(floors, i, flow, basin, stations) || (state.flags[node] & NodeFlags.FLOODPLAIN) == 0 ||
                state.lakeId.get(node) >= 0) continue;
            currentFloor.merge(floors.source(i), (double) state.groundAt(node), Math::max);
        }
        return TerraceCompiler.compile(state.lattice, new TerraceCompiler.Floors() {
            @Override public int size() { return floors.size(); }
            @Override public int node(int i) { return floors.node(i); }
            @Override public int epoch(int i) { return floors.epoch(i); }
            @Override public long sourceBasin(int i) { return floors.basin(i); }
            @Override public long sourceReach(int i) { return floors.source(i); }
            @Override public int bank(int i) { return floors.bank(i); }
            @Override public double height(int i) { return record.height(node(i)); }
            @Override public double datum(int i) { return floors.raw(i); }
        }, new TerraceCompiler.Present() {
            @Override public boolean reached(int i) { return sameRoute(floors, i, flow, basin, stations); }
            @Override public long basin(int i) { return basin[floors.node(i)]; }
            @Override public long reach(int i) { return at(i).reach(); }
            @Override public int station(int i) { return at(i).station(); }
            @Override public double channelWidth(int i) { return at(i).width(); }
            @Override public double bankGround(int i) { return at(i).bank(); }
            @Override public double floodplainGround(int i) {
                return currentFloor.getOrDefault(floors.source(i), Double.POSITIVE_INFINITY);
            }
            @Override public boolean reconciles(long oldBasin, long oldReach, long liveBasin, long liveReach) {
                var station = stations.get((int) oldReach);
                return oldBasin == liveBasin && station != null && station.reach() == liveReach;
            }
            private Station at(int i) { return stations.get(floors.source(i)); }
        }, result.key(), result.settings(), result.relief(), state.seaLevel, true);
    }

    /** The terminal every node drains to, or -1. A tree of the stack lies in one chunk, each receiver before its donors. */
    static int[] basins(ErosionState state, FlowRouting flow, HydrologyInput input, SolveControl control) {
        int[] basin = new int[state.lattice.size];
        Arrays.fill(basin, -1);
        int chunks = flow.chunkCount, workers = Math.min(16, input.erosion.threads);
        if (workers > 1 && chunks > 1 && flow.chunkStart[0] == 0 && flow.chunkStart[chunks] == flow.stackSize) {
            try (var rows = new RowParallel(workers, input.threadFactory, control)) {
                rows.forTasks(chunks, c -> basins(state, flow, basin, flow.chunkStart[c], flow.chunkStart[c + 1]));
            }
            return basin;
        }
        for (int from = 0; from < flow.stackSize; from += 4096) {
            control.check();
            basins(state, flow, basin, from, Math.min(flow.stackSize, from + 4096));
        }
        return basin;
    }

    private static void basins(ErosionState state, FlowRouting flow, int[] basin, int from, int to) {
        for (int q = from; q < to; q++) {
            int node = flow.stack[q], receiver = flow.receiver[node];
            if (receiver >= 0) {
                basin[node] = state.active(receiver) ? basin[receiver] :
                    state.terminal(receiver) == Round6Contracts.Terminal.NONE ? -1 : receiver;
            }
        }
    }

    private static boolean sameRoute(TerraceFloors floors, int i, FlowRouting flow, int[] basin, Map<Integer, Station> stations) {
        int source = floors.source(i);
        return basin[floors.node(i)] == floors.basin(i) && basin[source] == floors.basin(i) &&
            flow.receiver[source] == floors.receiver(i) && stations.containsKey(source);
    }

    private static double fraction(double[] p, int right, double parameter) {
        if (right == 0) return 0;
        if (right == p.length) return -1;
        double length = p[right] - p[right - 1];
        return length > 0 ? (parameter - p[right]) / length : 0;
    }
}
