package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.MaterialWitness;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Reservation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** A small local lattice with the first two P5 witness positions. The local
 * source ids are deliberately different from the historical island ids. */
class FoundationMaterialSettlementTest {
    private static final int X = 19264, Z = 11528;
    private static final int UNFUNDED = 68, PAID = 132, DRAIN = 136, WIDTH = 16;

    private record Tread(long source, int x, int z, int before, int target, String decision) {}
    private record Trial(long source, int x, int z, long parcel, double amount) {}
    private record Money(double spent, double returned) {}
    private record Application(int x, int z, int before, int after, double charged) {}

    private static String bits(double value) { return Long.toHexString(Double.doubleToRawLongBits(value)); }
    private static String bits(float value) { return Integer.toHexString(Float.floatToRawIntBits(value)); }

    private static void log(String stage, Object... values) {
        var line = new StringBuilder("N1\t").append(stage);
        for (var value : values) line.append('\t').append(value);
        System.out.println(line);
    }

    private static final class Journal implements MaterialWitness {
        final List<Tread> candidates = new ArrayList<>();
        final List<Trial> lifts = new ArrayList<>();
        final Map<Long, Boolean> groups = new HashMap<>();
        final Map<Long, Money> debits = new HashMap<>();
        final List<Reservation> paid = new ArrayList<>();
        final List<BlockFacts.Column> materials = new ArrayList<>();
        int pass, selected, closed;

        @Override public void tread(long source, int piece, int x, int z, double ground, int solid, int target, String decision) {
            candidates.add(new Tread(source, x, z, solid, target, decision));
            log("TREAD", source, piece, x, z, bits(ground), solid, target, decision);
        }

        @Override public void source(int x, int z, long parcel, double available) {
            log("SOURCE", x, z, parcel, bits(available));
        }

        @Override public void plan(boolean guarded, int cuts, int parcels, int count) {
            lifts.clear();
            groups.clear();
            debits.clear();
            log("PLAN", ++pass, guarded, cuts, parcels, count);
        }

        @Override public void reserve(long parcel, double available) { log("RESERVE", pass, parcel, bits(available)); }

        @Override public void lift(String phase, long group, int order, int input, int x, int z, long parcel,
                                   double current, double before, double target, double required, double room) {
            lifts.add(new Trial(group, x, z, parcel, required));
            log("LIFT", pass, phase, group, order, input, x, z, parcel,
                bits(current), bits(before), bits(target), bits(required), bits(room));
        }

        @Override public void group(String phase, long group, int count, boolean accepted, double missing) {
            groups.put(group, accepted);
            log("GROUP", pass, phase, group, count, accepted, bits(missing));
        }

        @Override public void debit(long parcel, double spent, double returned) {
            assertNull(debits.put(parcel, new Money(spent, returned)));
            log("DEBIT", pass, parcel, bits(spent), bits(returned));
        }

        @Override public void drainage(long group, int x, int z, boolean allowed) {
            log("DRAIN", pass, group, x, z, allowed);
        }

        @Override public void selected() { selected = pass; log("SELECTED", pass); }

        @Override public void material(BlockFacts.Column col, double base, int solid, int water) {
            materials.add(col);
            log("MATERIAL", col.x(), col.z(), bits(base), solid, water, col.solidTopY(), col.waterTopY(),
                col.wet(), col.geometrySource(), col.material(), col.materialSource());
        }

        @Override public void settled(Reservation debit, double area, float after) {
            paid.add(debit);
            log("SETTLED", selected, debit.node(), bits(debit.originalThickness()), bits(after),
                bits(area), bits(debit.spent()), bits(debit.returned()));
        }

        @Override public void closed(double rounding) { closed++; log("CLOSED", selected, bits(rounding)); }

        double charged(Tread t) {
            return lifts.stream().filter(l -> l.source == t.source && l.x == t.x && l.z == t.z
                    && groups.get(l.source) && l.amount > 0)
                .mapToDouble(Trial::amount).sum();
        }
    }

    private static PointMembershipIndex.Entry cell(int id, int piece, int dx, int dz) {
        return new PointMembershipIndex.Entry(Round6Contracts.Membership.TERRACE, id, piece,
            new PointMembershipIndex.Rectangle(X + dx, Z + dz, X + dx, Z + dz));
    }

    private static LandformFacts.Tread profile(int id, int... levels) {
        var stations = new ArrayList<LandformFacts.TreadStation>();
        for (int row = 0; row < 2; row++) {
            for (int i = 0; i < levels.length; i++) {
                stations.add(new LandformFacts.TreadStation(id + row * WIDTH + i, i, levels[i]));
            }
        }
        return new LandformFacts.Tread(id, 1, 1, 1, 2, 1, stations);
    }

    private static StoredForm form() {
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        var header = new StoredForm.Header(StoredForm.VERSION, X - 32, Z - 32, 8, WIDTH, WIDTH, 63, read);
        var flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var ranges = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0],
            new float[0], new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0],
            X - 32, Z - 32, 5, 5, new int[26], new int[0]);
        var facts = LandformFacts.of(List.of(), List.of(), List.of(cell(UNFUNDED, 0, 0, 0),
            cell(UNFUNDED, 1, 6, 0), cell(UNFUNDED, 2, 16, 0), cell(PAID, 0, 0, 32), cell(DRAIN, 0, 32, 32)));
        return new StoredForm(header, new StoredForm.Tile[]{tile}, ranges).withLandformFacts(
            facts.withHistoryFeatures(List.of(), List.of(profile(UNFUNDED, 105,107,106,106),
                profile(PAID, 107,107), profile(DRAIN, 106,106))));
    }

    private static ErosionState state() {
        var lattice = new Lattice(WIDTH, WIDTH, 8);
        float[] height = new float[lattice.size];
        Arrays.fill(height, 105);
        var land = new byte[lattice.size];
        Arrays.fill(land, (byte) 1);
        var state = new ErosionState(lattice, height, land, height, height, 63);
        state.epochOriginX = X - 32;
        state.epochOriginZ = Z - 32;
        state.supply = new SparseColumn(lattice.size, 0f);
        state.supply.set(70, 4f / 64);
        state.supply.set(PAID, 3.25f / 64);
        state.supply.set(DRAIN, 1f / 64);
        return state;
    }

    private record Outcome(BlockCompositionAssembly.Result proposal, BlockCompositionAssembly.FinalSurface surface,
                           float[] supply, double rounding) {}

    private static Outcome run(Journal journal) {
        var form = form();
        var state = state();
        var before = SparseColumns.plain(state.supply);
        // One funded proposal has no cardinal exit and forces the guarded pass.
        AdaptiveLakeShore.OwnedBase base = (x,z) ->
            Math.max(Math.abs(x - X - 32), Math.abs(z - Z - 32)) == 1 ? 108.25 : 105.25;
        var levels = new Round6Contracts.Quantizer() {
            public int solidTopY(double height) { return (int) height; }
            public int waterTopY(double height) { return (int) Math.floor(height); }
        };
        var proposal = journal == null
            ? BlockCompositionAssembly.compile(form, state, base, levels, SolveControl.NONE)
            : BlockCompositionAssembly.compile(form, state, base, levels, SolveControl.NONE, journal);
        var rows = proposal.facts().columns();
        var dressed = journal == null ? SurfaceMaterial.finish(form, state, rows, base, levels, SolveControl.NONE)
            : SurfaceMaterial.finish(form, state, rows, base, levels, SolveControl.NONE, journal);
        var facts = BlockFacts.of(dressed);
        var checked = form.withBlockFacts(facts);
        var surface = BlockCompositionAssembly.finalSurface(proposal, checked, facts);
        assertSame(checked, surface.form());
        assertSame(facts, surface.facts());
        assertSame(proposal.reservations(), surface.reservations());
        assertThrows(IllegalArgumentException.class, () -> BlockCompositionAssembly.finalSurface(proposal, form, facts));
        assertThrows(UnsupportedOperationException.class, () -> surface.reservations().clear());
        for (int i = 0; i < before.length; i++) assertEquals(bits(before[i]), bits(state.supply.get(i)));
        double rounding = journal == null ? BlockCompositionAssembly.settle(proposal, state)
            : BlockCompositionAssembly.settle(proposal, state, journal);
        return new Outcome(proposal, surface, SparseColumns.plain(state.supply), rounding);
    }

    private static void audit(List<Application> applications) {
        for (var a : applications) {
            double required = Math.max(0, a.after - a.before);
            if (Double.doubleToRawLongBits(required) != Double.doubleToRawLongBits(a.charged)) {
                throw new AssertionError("debit at " + a.x + "," + a.z + " expected " + required + " got " + a.charged);
            }
        }
    }

    @Test
    void settlementPreservesCanonicalRowsAndRejectsSameHeightPaidLift() {
        var plain = run(null);
        var journal = new Journal();
        var seen = run(journal);
        assertEquals(List.of(
            new Tread(68, X, Z, 105, 105, "SAME"),
            new Tread(68, X + 6, Z, 105, 106, "LIFT"),
            new Tread(68, X + 16, Z, 105, 106, "LIFT"),
            new Tread(PAID, X, Z + 32, 105, 107, "LIFT"),
            new Tread(DRAIN, X + 32, Z + 32, 105, 106, "LIFT")), journal.candidates);
        assertEquals(2, journal.selected);
        assertEquals(Map.of((long) PAID, true), journal.groups);
        assertEquals(List.of(new Trial(PAID, X, Z + 32, PAID, 2)), journal.lifts);
        assertEquals(2, seen.proposal.withdrawnTreads());
        assertEquals(List.of(new Reservation(70, 4f/64, 0, 4), new Reservation(PAID, 3.25f/64, 2, 1.25),
            new Reservation(DRAIN, 1f/64, 0, 1)), journal.paid);
        assertEquals(journal.paid, seen.surface.reservations());
        assertEquals(1, journal.closed);
        assertEquals(bits(0d), bits(seen.rounding));
        assertEquals(bits(plain.rounding), bits(seen.rounding));
        assertEquals(new Money(0, 0), journal.debits.get((long) seen.supply.length));
        for (var r : journal.paid) {
            assertEquals(new Money(r.spent(), r.returned()), journal.debits.get((long) r.node()));
            assertEquals(bits((double) r.originalThickness() * 64), bits(r.spent() + r.returned()));
            assertEquals(bits(r.returned()), bits((double) seen.supply[r.node()] * 64));
        }
        for (int i = 0; i < seen.supply.length; i++) assertEquals(bits(plain.supply[i]), bits(seen.supply[i]));
        assertEquals(plain.proposal.reservations(), seen.proposal.reservations());
        assertEquals(seen.proposal.facts().columns(), journal.materials);
        assertEquals(plain.surface.facts().columns(), seen.surface.facts().columns());
        assertEquals(2, seen.surface.facts().columns().size());
        var expected = plain.surface.form();
        var actual = seen.surface.form();
        assertArrayEquals(expected.adaptiveFacts().encode(), actual.adaptiveFacts().encode());
        assertEquals(ContentHash.of(expected), ContentHash.of(actual));
        var opened = new StoredForm(actual.header, actual.tiles, actual.vectors, actual.captures,
            AdaptiveFacts.decode(actual.adaptiveFacts().encode()));
        var applications = new ArrayList<Application>();
        try (var baseline = new FluvialReader(expected); var reader = new FluvialReader(opened)) {
            for (var t : journal.candidates) {
                var column = seen.surface.column(t.x, t.z);
                assertEquals(column, reader.exactColumn(t.x, t.z));
                var first = new BlockSample();
                var second = new BlockSample();
                baseline.sample(t.x, t.z, 105.25, first);
                reader.sample(t.x, t.z, 105.25, second);
                assertEquals(bits(first.height), bits(second.height));
                assertEquals(bits(first.water), bits(second.water));
                double charge = journal.charged(t);
                log("READ", t.x, t.z, bits(second.height), bits(second.water), bits(charge),
                    column == null ? "NONE" : column.material(), column == null ? -1 : column.materialSource(),
                    column == null ? -1 : column.layers().size(), column == null ? -1 : column.faces().size());
                if (column == null) {
                    assertEquals(bits(0d), bits(charge));
                    continue;
                }
                assertEquals(t.target, column.solidTopY());
                assertEquals(NO_Y, column.waterTopY());
                assertEquals(Material.TERRACE_GRAVEL, column.material());
                assertEquals(t.source, column.geometrySource());
                assertEquals(t.source, column.materialSource());
                assertEquals(1, column.materialDepth());
                assertEquals(1, column.layers().size());
                applications.add(new Application(t.x, t.z, t.before, column.solidTopY(), charge));
            }
        }
        assertEquals(List.of(new Application(X,Z,105,105,0), new Application(X,Z+32,105,107,2)), applications);
        audit(applications);

        // SAME_HEIGHT_PAID_LIFT changes only the observed charge. No second solve or settlement.
        var first = applications.getFirst();
        applications.set(0, new Application(first.x, first.z, first.before, first.after, 1));
        var failure = assertThrows(AssertionError.class, () -> audit(applications));
        assertEquals("debit at 19264,11528 expected 0.0 got 1.0", failure.getMessage());
        log("SAME_HEIGHT_PAID_LIFT", failure.getMessage());
    }
}
