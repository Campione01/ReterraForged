package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;
import java.util.function.LongBinaryOperator;
import java.util.function.LongUnaryOperator;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.MaterialWitness;

/** Shared lower envelope followed by canonical, budgeted changes to actual block columns. */
final class JointBlockComposition {
    private JointBlockComposition() {}

    interface Ground {
        double at(long column);
        boolean writeAllowed(long column);
        default Lease lease() { return Lease.none(); }
    }

    @FunctionalInterface
    interface Gate {
        /** Validate water, mask, outlet and full-footprint spill against the matched reference. */
        void verify(Plan candidate);
    }

    enum Phase { SAFETY, DEPOSIT, TERRACE }

    record Cut(long column, double target, boolean activeBed) {}
    record Lift(long column, long allowance, double target) {}
    record Allowance(long id, double available) {}
    record Group(Phase phase, long id, List<Lift> lifts) {}
    record Debit(long allowance, double spent, double returned) {}
    record Shortfall(Phase phase, long group, long column, long allowance, double required, double remaining,
                     double missing) {}

    static final class Underfunded extends IllegalStateException {
        final Shortfall shortfall;

        Underfunded(Shortfall shortfall) {
            super("Missing " + shortfall.missing() + " cubic blocks for " + shortfall.phase()
                + " group " + shortfall.group());
            this.shortfall = shortfall;
        }
    }

    private static final String CUTS = "JOINT_CUTS", PLAN = "JOINT_PLAN", WORK = "JOINT_WORK";

    private static long wide(int count) { return Lease.array(Math.multiplyExact(8L, count)); }

    /** Replayed on a safety retry. Growing the directory never copies a cut or retires a live page. */
    static final class Cuts extends AbstractList<Cut> implements RandomAccess, AutoCloseable {
        private static final int SHIFT = 14, PAGE = 1 << SHIFT, MASK = PAGE - 1;
        private static final long FIXED = 80;
        private final Lease lease;
        private Page[] pages;
        private int size;
        private long bytes;

        private static final class Page {
            final long[] column = new long[PAGE];
            final double[] target = new double[PAGE];
            final byte[] active = new byte[PAGE];

            static long bytes() {
                return Math.addExact(64L, Math.addExact(Math.multiplyExact(2L, wide(PAGE)), Lease.array(PAGE)));
            }
        }

        Cuts(Lease lease) {
            this.lease = lease;
            lease.reserveRequired(CUTS, FIXED);
            bytes = FIXED;
            lease.allocated(CUTS, bytes);
        }

        long bytes() { return bytes; }

        @Override public int size() {
            if (bytes == 0) throw new IllegalStateException("Joint cuts closed");
            return size;
        }

        @Override public Cut get(int index) {
            Objects.checkIndex(index, size());
            Page page = pages[index >>> SHIFT];
            int at = index & MASK;
            return new Cut(page.column[at], page.target[at], page.active[at] != 0);
        }

        @Override public boolean add(Cut cut) {
            Objects.requireNonNull(cut);
            int next = Math.incrementExact(size());
            int page = size >>> SHIFT, at = size & MASK;
            if (at == 0) appendPage(page);
            Page tail = pages[page];
            tail.column[at] = cut.column;
            tail.target[at] = cut.target;
            tail.active[at] = (byte) (cut.activeBed ? 1 : 0);
            size = next;
            modCount++;
            return true;
        }

        private void appendPage(int page) {
            boolean grow = pages == null || page == pages.length;
            int capacity = pages == null ? 1 : grow ? Math.multiplyExact(2, page) : pages.length;
            long old = grow && pages != null ? wide(pages.length) : 0;
            long added = Math.addExact(Page.bytes(), grow ? wide(capacity) : 0);
            lease.reserveRequired(CUTS, added);
            Page[] next = pages == null ? new Page[capacity] : grow ? Arrays.copyOf(pages, capacity) : pages;
            next[page] = new Page();
            pages = next;
            bytes = Math.addExact(bytes, added - old);
            lease.allocated(CUTS, added);
            if (old != 0) lease.retire(CUTS, old);
        }

        @Override public void close() {
            if (bytes == 0) return;
            long retired = bytes;
            pages = null;
            bytes = 0;
            lease.retire(CUTS, retired);
        }
    }

    /** Only the logical prefixes are exposed. Compaction never allocates a second set of columns. */
    private static final class Table {
        final long[] columns, ids;
        final double[] tops, spent, returned;
        long[] extraColumns, group, column, allowance;
        double[] extraTops, required, room, missing;
        byte[] terrace;
        int edits, extraEdits, failures;

        Table(int capacity, int parcels, int optional) {
            columns = new long[capacity];
            tops = new double[capacity];
            ids = new long[parcels];
            spent = new double[parcels];
            returned = new double[parcels];
            if (optional != 0) withdrawals(optional);
        }

        private void withdrawals(int optional) {
            group = new long[optional];
            column = new long[optional];
            allowance = new long[optional];
            required = new double[optional];
            room = new double[optional];
            missing = new double[optional];
            terrace = new byte[optional];
        }

        void withdraw(Shortfall failure) {
            int i = failures++;
            terrace[i] = (byte) (failure.phase == Phase.TERRACE ? 1 : 0);
            group[i] = failure.group;
            column[i] = failure.column;
            allowance[i] = failure.allowance;
            required[i] = failure.required;
            room[i] = failure.remaining;
            missing[i] = failure.missing;
        }

        Shortfall withdrawal(int i) {
            Objects.checkIndex(i, failures);
            return new Shortfall(terrace[i] == 0 ? Phase.DEPOSIT : Phase.TERRACE, group[i], column[i],
                allowance[i], required[i], room[i], missing[i]);
        }

        // Both runs are disjoint. Optional proposals on an existing column keep using its
        // original slot, including the active-bed flag and any safety raise already accepted.
        int index(long key) {
            if (extraEdits != 0) {
                int i = Arrays.binarySearch(extraColumns, 0, extraEdits, key);
                if (i >= 0) return edits + i;
            }
            return Arrays.binarySearch(columns, 0, edits, key);
        }

        double top(int i) { return i < edits ? tops[i] : extraTops[i - edits]; }
        void set(int i, double target) {
            if (i < edits) tops[i] = target;
            else extraTops[i - edits] = target;
        }
        int size() { return edits + extraEdits; }

        private static int compact(long[] columns, double[] tops, int edits) {
            int count = 0;
            for (int i = 0; i < edits; i++) {
                if (Double.isNaN(tops[i])) continue;
                columns[count] = columns[i];
                tops[count++] = tops[i];
            }
            return count;
        }

        void finish(MaterialWitness witness) {
            edits = compact(columns, tops, edits);
            if (extraEdits != 0) extraEdits = compact(extraColumns, extraTops, extraEdits);
            for (int i = 0; i < ids.length; i++) {
                spent[i] -= returned[i];
                if (witness != null) witness.debit(ids[i], spent[i], returned[i]);
            }
        }
    }

    static final class Plan implements AutoCloseable {
        // Plan, Table and immutable map/list views, including lazy key, value and entry wrappers.
        private static final long FIXED = 1024;
        private final Lease lease;
        private long allocated;
        private Table table;

        private static long columns(int capacity, int optional) {
            long withdrawals = optional == 0 ? 0 : Math.addExact(Math.multiplyExact(6L, wide(optional)), Lease.array(optional));
            return Math.addExact(Math.multiplyExact(2L, wide(capacity)), withdrawals);
        }

        private static long bytes(int capacity, int parcels, int optional) {
            return Math.addExact(FIXED + Math.multiplyExact(3L, wide(parcels)), columns(capacity, optional));
        }

        private void extend(int capacity, int optional) {
            long added = columns(capacity, optional);
            lease.reserveRequired(PLAN, added);
            table.extraColumns = new long[capacity];
            table.extraTops = new double[capacity];
            table.withdrawals(optional);
            allocated = Math.addExact(allocated, added);
            lease.allocated(PLAN, added);
        }

        private Plan(Lease lease, long allocated, int capacity, int parcels, int optional) {
            this.lease = lease;
            this.allocated = allocated;
            this.table = new Table(capacity, parcels, optional);
        }

        private Table data() {
            if (table == null) throw new IllegalStateException("Joint plan closed");
            return table;
        }

        // Views must follow the owner's lifetime, even when a caller retains one across close().
        private final Map<Long, Double> changes = Collections.unmodifiableMap(new AbstractMap<>() {
            @Override public int size() { return data().size(); }
            @Override public Double get(Object key) {
                int i = key instanceof Long column ? data().index(column) : -1;
                return i < 0 ? null : data().top(i);
            }
            @Override public Set<Entry<Long, Double>> entrySet() {
                return new AbstractSet<>() {
                    @Override public int size() { return data().size(); }
                    @Override public Iterator<Entry<Long, Double>> iterator() {
                        return new Iterator<>() {
                            private int next, extra;
                            @Override public boolean hasNext() { return next + extra < data().size(); }
                            @Override public Entry<Long, Double> next() {
                                if (!hasNext()) throw new NoSuchElementException();
                                Table t = data();
                                if (extra < t.extraEdits && (next == t.edits || t.extraColumns[extra] < t.columns[next])) {
                                    return Map.entry(t.extraColumns[extra], t.extraTops[extra++]);
                                }
                                return Map.entry(t.columns[next], t.tops[next++]);
                            }
                        };
                    }
                };
            }
        });
        private final List<Debit> debits = Collections.unmodifiableList(new AbstractList<>() {
            @Override public int size() { return data().ids.length; }
            @Override public Debit get(int i) {
                Objects.checkIndex(i, size());
                return new Debit(data().ids[i], data().spent[i], data().returned[i]);
            }
        });
        private final List<Shortfall> withdrawals = Collections.unmodifiableList(new AbstractList<>() {
            @Override public int size() { return data().failures; }
            @Override public Shortfall get(int i) { return data().withdrawal(i); }
        });

        Map<Long, Double> changes() { return changes; }
        List<Debit> debits() { return debits; }
        List<Shortfall> withdrawals() { return withdrawals; }

        double at(long column, Ground ground) {
            int i = data().index(column);
            return i < 0 ? ground.at(column) : data().top(i);
        }

        long bytes() { return table == null ? 0 : allocated; }

        @Override public void close() {
            if (table == null) return;
            table = null;
            lease.retire(PLAN, allocated);
        }
    }

    private static final Comparator<Group> GROUP_ORDER = Comparator.comparing(Group::phase).thenComparingLong(Group::id);
    private static final Comparator<Lift> LIFT_ORDER =
        Comparator.comparingLong(Lift::column).thenComparingLong(Lift::allowance).thenComparingDouble(Lift::target);

    /** Imports the actual d-13 stitched repair demands without treating their targets as free material. */
    static Group stitchedSafety(long id, StitchedFillPlan.Plan repair, LongUnaryOperator parcelForColumn) {
        var lifts = new ArrayList<Lift>(repair.heights().size());
        repair.heights().forEach((key, target) -> {
            long column = BlockWindow.key((int) (long) key, (int) (key >> 32));
            lifts.add(new Lift(column, parcelForColumn.applyAsLong(column), target));
        });
        return new Group(Phase.SAFETY, id, lifts);
    }

    /**
     * Receives the one reserved volume for each stable parcel. Lattice volume already embodied in ground is
     * part of that underlay. The same parcel's remaining volume serves every incremental block-level claim.
     * No shared ledger changes occur here. The owning transaction settles the returned debits after validation.
     */
    static Plan compile(Ground base, List<Cut> cuts, List<Allowance> allowances, List<Group> groups,
                        Gate gate, SolveControl control) {
        return compile(base, cuts, allowances, groups, gate, control, null);
    }

    static Plan compile(Ground base, List<Cut> cuts, List<Allowance> allowances, List<Group> groups,
                        Gate gate, SolveControl control, MaterialWitness witness) {
        long total = cuts.size(), additional = 0;
        int widest = 0, safetyWidth = 0, safety = 0, safetyIndex = -1, ordinal = 0;
        boolean ordered = true;
        Group previous = null;
        for (Group group : groups) {
            int count = group.lifts.size();
            total = Math.addExact(total, count);
            widest = Math.max(widest, count);
            if (group.phase == Phase.SAFETY) {
                safety++;
                safetyIndex = ordinal;
                safetyWidth = Math.max(safetyWidth, count);
            } else {
                additional = Math.addExact(additional, count);
                if (group.phase == null || ordered && previous != null && GROUP_ORDER.compare(previous, group) > 0) {
                    ordered = false;
                }
                previous = group;
            }
            ordinal++;
        }
        int capacity = checkedLength(total);
        int parcels = checkedLength(allowances.size());
        int count = checkedLength(groups.size());
        int optional = count - safety;
        boolean split = safety != 0 && optional != 0;
        int initial = split ? capacity - (int) additional : capacity;
        int earlyOptional = split ? 0 : optional;
        // The native directory is already in terrace-id order, with the one safety group
        // appended (or prepended on guarded replay). No per-terrace permutation on retries.
        int order = split && safety == 1 && ordered ? 0 : count;
        long retained = Plan.bytes(initial, parcels, earlyOptional);
        long scratch = Work.bytes(initial, parcels, order, split ? safetyWidth : widest, safety > 1);
        Lease lease = base.lease();
        lease.reserveRequired(PLAN, retained);
        var plan = new Plan(lease, retained, initial, parcels, earlyOptional);
        lease.allocated(PLAN, retained);
        boolean accepted = false;
        try {
            lease.reserveRequired(WORK, scratch);
            var work = new Work(plan.table, base, control, order, split ? safetyWidth : widest, safety > 1, scratch);
            lease.allocated(WORK, scratch);
            try {
                work.prepare(cuts, allowances, groups, safetyIndex, split, witness);
                for (int i = 0; i < count; i++) {
                    control.check();
                    if (split && i == safety) {
                        work.resize(lease, widest);
                        plan.extend(capacity - initial, optional);
                        work.indexOptional(groups);
                    }
                    Group group = work.group(groups, i, safetyIndex);
                    Shortfall failed = work.apply(group, witness);
                    if (witness != null) witness.group(group.phase.name(), group.id, group.lifts.size(),
                        failed == null, failed == null ? 0 : failed.missing);
                    if (failed == null) continue;
                    if (group.phase == Phase.SAFETY) throw new Underfunded(failed);
                    plan.table.withdraw(failed);
                }
                plan.table.finish(witness);
            } finally {
                long retired = work.allocated;
                work = null;
                lease.retire(WORK, retired);
            }
            gate.verify(plan);
            control.check();
            accepted = true;
            return plan;
        } finally {
            if (!accepted) plan.close();
        }
    }

    /** Native has a single safety group, hence no additional lower-envelope copy. */
    static long nativeBytes(int cuts, int edits, int parcels, int groups, int optional, int widest) {
        int pages = Math.ceilDiv(cuts, Cuts.PAGE);
        long cutBytes = Cuts.FIXED + pages * Cuts.Page.bytes() + 2 * wide(2 * pages);
        long scratch = Work.bytes(edits, parcels, groups, widest, false);
        if (optional != 0 && groups > optional) {
            // A mixed native transaction has no permutation. Splitting each wide array
            // adds at most one 32-byte header and one 16-byte alignment unit.
            long split = Work.bytes(edits, parcels, 0, widest, false) + 2 * wide(1);
            scratch = Math.max(scratch, split);
        }
        return Math.addExact(cutBytes, Math.addExact(Plan.bytes(edits, parcels, optional), scratch));
    }

    private static int checkedLength(long length) {
        if (length < 0 || length > Integer.MAX_VALUE - 8L) {
            throw new IllegalArgumentException("Joint transaction exceeds array capacity");
        }
        return (int) length;
    }

    /** One reusable workspace for every proposal, including groups withdrawn in their entirety. */
    private static final class Work {
        private final Table table;
        private final Ground base;
        private final SolveControl control;
        private final byte[] active;
        private final double[] lower, local;
        private final long[] groupOrder;
        private long[] liftOrder, touched;
        private long allocated;

        static long bytes(int capacity, int parcels, int groups, int widest, boolean snapshot) {
            long beds = Math.addExact(Lease.array(capacity), snapshot ? wide(capacity) : 0);
            long order = Math.addExact(wide(groups), wide(widest));
            long staging = Math.addExact(wide(parcels), wide(Math.min(parcels, widest)));
            return Math.addExact(Math.addExact(112L, beds), Math.addExact(order, staging));
        }

        Work(Table table, Ground base, SolveControl control, int groups, int widest, boolean snapshot, long allocated) {
            this.allocated = allocated;
            this.table = table;
            this.base = base;
            this.control = control;
            active = new byte[table.columns.length];
            // A single safety group always runs first and cannot change the floor until it commits.
            lower = snapshot ? new double[table.columns.length] : table.tops;
            local = new double[table.ids.length];
            groupOrder = new long[groups];
            liftOrder = new long[widest];
            touched = new long[Math.min(table.ids.length, widest)];
        }

        private void resize(Lease lease, int widest) {
            if (widest <= liftOrder.length) return;
            // No group is in flight. Discard both scratch buffers before asking for the next pair.
            long retired = wide(liftOrder.length) + wide(touched.length);
            liftOrder = touched = null;
            allocated -= retired;
            lease.retire(WORK, retired);
            int parcels = Math.min(table.ids.length, widest);
            long added = wide(widest) + wide(parcels);
            lease.reserveRequired(WORK, added);
            liftOrder = new long[widest];
            touched = new long[parcels];
            allocated += added;
            lease.allocated(WORK, added);
        }

        private Group group(List<Group> groups, int i, int safetyIndex) {
            if (groupOrder.length != 0) return groups.get((int) groupOrder[i]);
            return groups.get(i == 0 ? safetyIndex : i <= safetyIndex ? i - 1 : i);
        }

        private void prepare(List<Cut> cuts, List<Allowance> allowances, List<Group> groups, int safetyIndex,
                             boolean split, MaterialWitness witness) {
            // Validation and ground reads still happen in input order. Only the group
            // headers must be validated before safety, even if it is underfunded.
            int n = 0;
            for (Cut cut : cuts) table.columns[n++] = cut.column;
            for (Group group : groups) {
                if (split && group.phase != Phase.SAFETY) continue;
                for (Lift lift : group.lifts) table.columns[n++] = lift.column;
            }
            sort(table.columns, n, Long::compare);
            for (int i = 0; i < n; i++) {
                if (i == 0 || table.columns[i - 1] != table.columns[i]) {
                    table.columns[table.edits++] = table.columns[i];
                }
            }
            envelope(cuts, witness);
            reserveParcels(allowances, witness);
            if (groupOrder.length != 0) order(groups, groupOrder, GROUP_ORDER);
            Group previous = null;
            for (int i = 0; i < groups.size(); i++) {
                Group group = group(groups, i, safetyIndex);
                if (group.id < 0 || (previous != null && GROUP_ORDER.compare(previous, group) == 0)) {
                    throw new IllegalArgumentException("Invalid or duplicate block proposal");
                }
                previous = group;
            }
        }

        private void indexOptional(List<Group> groups) {
            long[] keys = table.extraColumns;
            int n = 0;
            for (Group group : groups) {
                if (group.phase == Phase.SAFETY) continue;
                for (Lift lift : group.lifts) keys[n++] = lift.column;
            }
            sort(keys, n, Long::compare);
            int prior = 0;
            for (int i = 0; i < n; i++) {
                long key = keys[i];
                if (i > 0 && key == keys[i - 1]) continue;
                while (prior < table.edits && table.columns[prior] < key) prior++;
                if (prior == table.edits || table.columns[prior] != key) keys[table.extraEdits++] = key;
            }
            Arrays.fill(table.extraTops, 0, table.extraEdits, Double.NaN);
        }

        private void envelope(List<Cut> cuts, MaterialWitness witness) {
            // All legal heights are finite. NaN marks absence without consuming a signed-zero encoding.
            Arrays.fill(table.tops, Double.NaN);
            int n = 0;
            for (Cut cut : cuts) {
                if ((n++ & 8191) == 0) control.check();
                checkEdit(base, cut.column, cut.target);
                double raw = base.at(cut.column);
                if (!Double.isFinite(raw)) throw new IllegalArgumentException("Unknown lower envelope base");
                if (witness != null) witness.cut(BlockWindow.x(cut.column), BlockWindow.z(cut.column),
                    raw, cut.target, cut.activeBed);
                int at = table.index(cut.column);
                double prior = table.tops[at];
                if (cut.activeBed) {
                    double bed = Math.min(raw, cut.target);
                    table.tops[at] = active[at] == 0 ? bed : Math.min(prior, bed);
                    active[at] = 1;
                } else if (active[at] == 0 && cut.target < raw) {
                    table.tops[at] = Double.isNaN(prior) ? cut.target : Math.min(prior, cut.target);
                }
            }
            // Active beds replace even deeper historic cuts, including a bed that needs no edit.
            for (int i = 0; i < table.edits; i++) {
                if (active[i] != 0 && !(table.tops[i] < base.at(table.columns[i]))) table.tops[i] = Double.NaN;
            }
            if (lower != table.tops) System.arraycopy(table.tops, 0, lower, 0, table.edits);
        }

        private void reserveParcels(List<Allowance> allowances, MaterialWitness witness) {
            int n = 0;
            for (Allowance allowance : allowances) table.ids[n++] = allowance.id;
            sort(table.ids, n, Long::compare);
            Arrays.fill(table.returned, Double.NaN);
            Arrays.fill(local, Double.NaN);
            for (Allowance allowance : allowances) {
                int at = Arrays.binarySearch(table.ids, allowance.id);
                if (allowance.id < 0 || !Double.isFinite(allowance.available) || allowance.available < 0
                        || !Double.isNaN(table.returned[at])) {
                    throw new IllegalArgumentException("Invalid or duplicate parcel " + allowance.id);
                }
                table.spent[at] = table.returned[at] = allowance.available;
                if (witness != null) witness.reserve(allowance.id, allowance.available);
            }
        }

        private Shortfall apply(Group group, MaterialWitness witness) {
            List<Lift> lifts = group.lifts;
            order(lifts, liftOrder, LIFT_ORDER);
            Lift firstUnfunded = null;
            double firstNeed = 0, firstRoom = 0, stagedHeight = 0;
            int stagedColumn = -1, accepted = 0, used = 0;
            for (int i = 0; i < lifts.size(); i++) {
                if ((i & 8191) == 0) control.check();
                long ordinal = liftOrder[i];
                Lift lift = lifts.get((int) ordinal);
                checkEdit(base, lift.column, lift.target);
                int parcel = Arrays.binarySearch(table.ids, lift.allowance);
                if (parcel < 0) throw new IllegalArgumentException("Unreserved parcel " + lift.allowance);
                int at = table.index(lift.column);
                double top = table.top(at);
                double current = Double.isNaN(top) ? base.at(lift.column) : top;
                double before = stagedColumn == at ? stagedHeight : current;
                if (!Double.isFinite(before)) throw new IllegalArgumentException("Unknown lift base");
                double needed = lift.target - before;
                if (witness != null) {
                    double available = Double.isNaN(local[parcel]) ? table.returned[parcel] : local[parcel];
                    witness.lift(group.phase.name(), group.id, i, (int) ordinal, BlockWindow.x(lift.column),
                        BlockWindow.z(lift.column), lift.allowance, current, before, lift.target, needed, available);
                }
                if (needed <= 0) continue;
                if (at < table.edits && active[at] != 0) throw new IllegalArgumentException("Raise conflicts with active bed");
                if (group.phase == Phase.SAFETY && lift.target - height(lower, at, lift.column) > 4) {
                    throw new IllegalStateException("Stitched lift exceeds four blocks at column " + lift.column);
                }
                double room = local[parcel];
                if (Double.isNaN(room)) {
                    touched[used++] = parcel;
                    room = table.returned[parcel];
                }
                if (needed > room && firstUnfunded == null) {
                    firstUnfunded = lift;
                    firstNeed = needed;
                    firstRoom = room;
                }
                local[parcel] = room - needed;
                // Lifts on a column are contiguous. Reuse the consumed prefix for its final funded target.
                if (stagedColumn != at) accepted++;
                liftOrder[accepted - 1] = ordinal;
                stagedColumn = at;
                stagedHeight = lift.target;
            }
            if (firstUnfunded != null) {
                // Match the TreeMap's signed parcel order, including the exact summation of deficits.
                sort(touched, used, Long::compare);
                double missing = 0;
                for (int i = 0; i < used; i++) {
                    int at = (int) touched[i];
                    missing += Math.max(0, -local[at]);
                    local[at] = Double.NaN;
                }
                return new Shortfall(group.phase, group.id, firstUnfunded.column, firstUnfunded.allowance,
                    firstNeed, firstRoom, missing);
            }
            for (int i = 0; i < accepted; i++) {
                Lift lift = lifts.get((int) liftOrder[i]);
                table.set(table.index(lift.column), lift.target);
            }
            for (int i = 0; i < used; i++) {
                int at = (int) touched[i];
                table.returned[at] = local[at];
                local[at] = Double.NaN;
            }
            return null;
        }

        private double height(double[] values, int at, long column) {
            return Double.isNaN(values[at]) ? base.at(column) : values[at];
        }
    }

    private static <T> void order(List<T> source, long[] indices, Comparator<T> comparator) {
        int count = source.size();
        for (int i = 0; i < count; i++) indices[i] = i;
        sort(indices, count, (a, b) -> {
            int result = comparator.compare(source.get((int) a), source.get((int) b));
            return result != 0 ? result : Long.compare(a, b);
        });
    }

    /** Already ordered inputs need one scan. In-place heapsort has no uncharged merge buffer. */
    private static void sort(long[] values, int count, LongBinaryOperator compare) {
        int ordered = 1;
        while (ordered < count && compare.applyAsLong(values[ordered - 1], values[ordered]) <= 0) ordered++;
        if (ordered >= count) return;
        for (int i = (count >>> 1) - 1; i >= 0; i--) sift(values, i, count, compare);
        for (int end = count - 1; end > 0; end--) {
            long top = values[0];
            values[0] = values[end];
            values[end] = top;
            sift(values, 0, end, compare);
        }
    }

    private static void sift(long[] values, int root, int end, LongBinaryOperator compare) {
        long value = values[root];
        while (root < (end >>> 1)) {
            int child = 2 * root + 1;
            if (child + 1 < end && compare.applyAsLong(values[child], values[child + 1]) < 0) child++;
            if (compare.applyAsLong(value, values[child]) >= 0) break;
            values[root] = values[child];
            root = child;
        }
        values[root] = value;
    }

    private static void checkEdit(Ground base, long column, double target) {
        if (!Double.isFinite(target) || !base.writeAllowed(column)) {
            throw new IllegalArgumentException("Unowned or non-finite block edit");
        }
    }
}

