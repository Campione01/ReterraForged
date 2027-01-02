package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** A small stream cuts into the hillside from its water, with no independent crown on either bank. */
final class CreekSides implements RillPlan.IndexedVisitor {
    static final int REACH = 8;
    private static final int ROW = 32;

    // Slow variations in two directions keep the same slope across a bend or a change of segment.
    static double grade(int x, int z) {
        int a = Math.abs(((x + 2 * z) & 127) - 64);
        int b = Math.abs(((2 * x - z) & 255) - 128);
        return 1.125 + (2 * a + b) / 1024.0;
    }

    // Rills can lie outside the channel index. One range query supplies both the exact columns
    // and the dry sides of a row, including the water beyond either end and across chunk borders.
    // Exact row slots hold index + 1 (zero for absent). The apron needs only the indices of wet columns.
    private final int[] columns = new int[ROW];
    private int[] wet = new int[32];
    private int count;
    private RillPlan plan;
    private int first, row;
    private boolean empty = true;

    private CreekSides() {}

    boolean contains(RillPlan source, int x, int z) {
        return plan == source && row == z && first == (x & -ROW);
    }

    private int index(int x) {
        return empty ? -1 : columns[x - first] - 1;
    }

    RillPlan.Column at(int x) {
        int index = index(x);
        return index < 0 ? null : plan.columns().get(index);
    }

    static boolean wetAt(BlockSample out, RillPlan plan, int x, int z) {
        var banks = out.rillBanks;
        if (banks == null || !banks.contains(plan, x, z)) return plan.mayWet(x, z, x, z);
        int index = banks.index(x);
        return index >= 0 && plan.wetAt(index);
    }

    private void read(RillPlan source, int x, int z) {
        first = x & -ROW;
        row = z;
        plan = source;
        empty = true;
        count = 0;
        source.visitIndexed(bound((long) first - REACH), bound((long) z - REACH),
            bound((long) first + ROW - 1 + REACH), bound((long) z + REACH), this);
    }

    private static int bound(long value) {
        return Math.clamp(value, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override public void accept(RillPlan source, int index) {
        if (empty) {
            Arrays.fill(columns, 0);
            empty = false;
        }
        int center = source.xAt(index) - first;
        if (source.zAt(index) == row && center >= 0 && center < ROW) columns[center] = index + 1;
        if (!source.wetAt(index)) return;
        if (count == wet.length) wet = Arrays.copyOf(wet, count * 2);
        wet[count++] = index;
    }

    // A new creek may drop several blocks while the valley still follows its source.
    // Give the first twenty blocks the same short profile as an individual wet rill.
    static void spring(FluvialReader r, int q, double t, int x, int z, double edge, double ring,
                       double surface, BlockSample out) {
        double along = r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]);
        if (along >= 20 || edge >= REACH || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return;
        boolean contact = Double.isFinite(ring);
        double water = contact ? ring : r.sectionLevel(q, t);
        double distance = contact ? 1 : 1 + Math.max(0, edge);
        if (distance >= REACH) return;
        double top = bank(surface, Math.floor(water), distance, x, z);
        double extra = surface - top - out.sideWide;
        if (extra > 0) out.sideWide += Planform.smooth((20 - along) / 4) * extra;
    }

    private static double bank(double original, double water, double distance, int x, int z) {
        double room = REACH - distance;
        double toe = water + 1 + grade(x, z) * (distance - 1);
        double shoulder = original - (2 * room + 4 * Planform.smooth(room / 6));
        return Math.max(shoulder, toe);
    }

    static double besideRill(FluvialReader r, RillPlan plan, int x, int z, double surface, double support,
                             StoredForm.Tile tile, int nearest, double fx, double fz, BlockSample out) {
        if (out.rillBanks == null) out.rillBanks = new CreekSides();
        CreekSides banks = out.rillBanks;
        if (!banks.contains(plan, x, z)) banks.read(plan, x, z);
        if (banks.count == 0 || banks.index(x) >= 0) return surface;
        // Each water point has its own shoulder. Limit its cut before taking the lower
        // envelope, or a more distant point can abruptly remove the nearer one's slope.
        double top = surface;
        for (int i = 0; i < banks.count; i++) {
            int index = banks.wet[i], px = plan.xAt(index), pz = plan.zAt(index);
            int dx = x - px, dz = z - pz, squared = dx * dx + dz * dz;
            if (squared >= REACH * REACH) continue;
            int water = plan.waterAt(index);
            if (squared == 1) {
                int rim = water + (plan.usesSteps() && plan.roleAt(index) != RillPlan.Role.PLUNGE ? 0 : 1);
                out.bankFloor = Math.max(out.bankFloor, rim);
            }
            top = Math.min(top, bank(surface + out.sideCut, water, Math.sqrt(squared), px, pz));
        }
        top = Math.max(top, out.bankFloor);
        if (surface <= top || support <= 0 || out.entrenched >= 0) return surface;
        out.shape |= ColumnComposer.CREEK_SIDE;
        double cut = (surface - top) * support;
        if (r.rp.confinedTerrainWrites) cut = DryBankCut.supported(out, cut, tile, nearest, fx, fz, r.h.spacing);
        out.sideCut += cut;
        return surface - cut;
    }
}
