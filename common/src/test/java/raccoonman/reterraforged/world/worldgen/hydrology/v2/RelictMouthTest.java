package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

public final class RelictMouthTest {
    private static final int LENGTH = 1152;
    private static final Round6Contracts.Quantizer BLOCKS = new Round6Contracts.Quantizer() {
        @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
        @Override public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    @Test
    void registeredMouthRebuildsAllSectionsOrRejectsTheEntireBranch() {
        for (boolean breach : new boolean[]{false, true}) {
            var form = branch(breach);
            var expected = originalRows(form);
            var account = new Account();
            var result = compose(form, account);
            assertTrue(account.measured, "the registered mouths reached the active stations");
            assertEquals(17 + (breach ? 0 : 5 * LENGTH), expected.size());
            assertIterableEquals(expected, result.facts().columns());
            assertTrue(account.assembled);
            assertTrue(account.pending.isEmpty(), account.pending::toString);
            assertEquals(Map.of("block-settlement", 80L + 4 * 32, "block-columns", result.facts().bytes()), account.live);
        }
    }

    @Test
    void refusalWhileCommittingTheFirstEditPageUnwindsTheAssembly() {
        var account = new Account();
        account.refuse = true;
        var failure = assertThrows(CancellationException.class, () -> compileOpenBranch(account));
        assertSame(account.refusal, failure);
        assertEquals(0, failure.getSuppressed().length);
        assertFalse(account.assembled);
        assertTrue(account.pending.isEmpty(), account.pending::toString);
        // Settlement belongs to the caller's survey until it closes. All scratch, including
        // the partially written edit log and active station links, must already be gone.
        assertEquals(Map.of("block-settlement", 80L + 4 * 32), account.live);
    }

    /** The native survey also exercises this branch at the next page boundary, with base height 96. */
    public static BlockCompositionAssembly.Result compileOpenBranch(AdaptiveLakeShore.OwnedBase base) {
        return compose(branch(false), base);
    }

    private static BlockCompositionAssembly.Result compose(StoredForm form, AdaptiveLakeShore.OwnedBase base) {
        var h = form.header;
        var lattice = new Lattice(h.width, h.height, h.spacing);
        var land = new byte[lattice.size];
        var heights = new float[lattice.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(heights, 96);
        var state = new ErosionState(lattice, heights, land, heights, heights, h.seaLevel);
        state.epochOriginX = h.originX;
        state.epochOriginZ = h.originZ;
        return BlockCompositionAssembly.compile(form, state, base, BLOCKS, SolveControl.NONE);
    }

    private static StoredForm branch(boolean breach) {
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        read.sideReach = 0;
        read.freeboard = 2;
        var header = new StoredForm.Header(StoredForm.VERSION, -64, -64, 10, 128, 128, 63, read);
        var flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        int[] index = new int[40 * 40 + 1];
        Arrays.setAll(index, i -> i);
        var vectors = ChannelVectors.of(new int[]{0, 2}, new float[]{-8, 8}, new float[2],
            new float[]{80, 80}, new float[]{4, 4}, new float[]{1, 1}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_JOIN}, new float[0], new int[0], -64, -64, 40, 40, index, new int[40 * 40]);
        var active = new LandformFacts.ActivePiece(1, 1, 1, 0, 0, 0, 1, 0, 16);
        var key = new Round6Contracts.EpochKey("branch", 15, 1);
        var event = new Round6Contracts.EventReceipt(key, 0, Round6Contracts.EventKind.CUTOFF, 1, 1, 1, 1, 1, 0, 1);
        var span = FineCorridor.Span.restore(1, 0, 1, 0,
            new double[]{0, LENGTH, 75, 80, 4, 0, 0, 1, 75, 80, 4, 1}, new double[]{1});
        var history = new EpochHistoryFacts(List.of(new EpochHistoryFacts.Event(event, span, span)));
        var relict = new LandformFacts.Relict(3, 0, 0, 0, 1, 1, 1, 0, RelictCompiler.Kind.OPEN_BRANCH, 80, 0);
        var entry = new PointMembershipIndex.Entry(Round6Contracts.Membership.RELICT, 3, 0,
            new PointMembershipIndex.Band(0, LENGTH, 0, 1, 2, 2));
        var terrain = LandformFacts.of(List.of(), List.of(), List.of(entry), List.of(active))
            .withHistoryFeatures(List.of(relict), List.of());
        // The profile survey reads the unedited channel. The final frontier sees the dry
        // trench and a different opposite bank, with a possible breach at the last station.
        var edits = new ArrayList<BlockFacts.Column>();
        for (int x = -2; x <= 2; x++) {
            edits.add(dry(x, -1, breach && x == 2 ? 80 : 90 + x));
            for (int z = 1; z <= LENGTH; z++) edits.add(dry(x, z, 75 + x));
        }
        return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors).withEpochHistory(history)
            .withLandformFacts(terrain).withBlockFacts(BlockFacts.of(edits));
    }

    private static BlockFacts.Column dry(int x, int z, int solid) {
        return new BlockFacts.Column(x, z, solid, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
    }

    // Map-based placement and station proposals from 4762d9fa, specialized to a straight
    // one-column channel. Its last two columns share a station. Every submerged dry edit
    // belongs to one sealed rectangle with the five mouths on its north edge.
    private static List<BlockFacts.Column> originalRows(StoredForm form) {
        var rows = new TreeMap<Long, BlockFacts.Column>();
        var reader = new FluvialReader(form);
        var sample = new BlockSample();
        for (int first = -8; first <= 7; first++) {
            int last = first == 7 ? 8 : first;
            int bank = Integer.MAX_VALUE;
            for (int x = first; x <= last; x++) {
                for (int side = 0; side < 4; side++) {
                    int nx = x + (side == 1 ? -1 : side == 2 ? 1 : 0);
                    int nz = side == 0 ? -1 : side == 3 ? 1 : 0;
                    reader.sampleWithoutBlockOverrides(nx, nz, 96, sample);
                    if (!Double.isFinite(sample.water)) bank = Math.min(bank, (int) Math.floor(sample.height));
                }
            }
            for (int x = first; x <= last; x++) {
                reader.sampleWithoutBlockOverrides(x, 0, 96, sample);
                int bed = (int) Math.floor(sample.height);
                rows.put(BlockWindow.key(x, 0), new BlockFacts.Column(x, 0, bed, (int) Math.floor(sample.water),
                    WetKind.RIVER, Material.BASE, 0, NO_KEY, false, 0, new BlockFacts.Section(bank, bed, 1, 1), List.of(), true));
            }
        }
        var placed = new TreeMap<Long, BlockFacts.Column>();
        var sections = new TreeMap<Long, BlockFacts.Section>();
        for (var dry : form.blockFacts().columns()) {
            if (dry.solidTopY() >= 80) continue;
            placed.put(BlockWindow.key(dry.x(), dry.z()), new BlockFacts.Column(dry.x(), dry.z(), dry.solidTopY(), 80,
                WetKind.OPEN_BRANCH, Material.BASE, 0, NO_KEY, false, 3, null, List.of()));
            if (dry.z() != 1) continue;
            long key = BlockWindow.key(dry.x(), 0);
            var river = rows.get(key);
            int bank = form.blockFacts().column(dry.x(), -1).solidTopY();
            if (river.waterTopY() != 80 || bank <= river.waterTopY()) return List.copyOf(rows.values());
            sections.put(key, new BlockFacts.Section(bank, river.solidTopY(), 1, 1));
        }
        rows.putAll(placed);
        sections.forEach((key, section) -> rows.put(key, rows.get(key).withSection(section)));
        return List.copyOf(rows.values());
    }

    private static final class Account implements AdaptiveLakeShore.OwnedBase, BlockCompositionAssembly.Lease {
        final Map<String, Long> pending = new HashMap<>(), live = new HashMap<>();
        final CancellationException refusal = new CancellationException("edit page");
        boolean refuse, measured, assembled;

        @Override public double height(int x, int z) { return 96; }

        @Override public void reserveRequired(String part, long bytes) {
            if (bytes < 0) {
                releaseReserved(part, -bytes);
                return;
            }
            if (refuse && part.equals("block-edits") && bytes == 96 + 32 + 262144) {
                // 174 complete 47-byte rows and 14 bytes of the next row fit on the small page.
                assertEquals(192L + 48 + 96 + 32 + 8192, live.get(part));
                assertTrue(live.get("row-addresses") > 96);
                assertTrue(live.get("relict-rows") > 96);
                assertTrue(live.get("new-mouths") > 96);
                assertTrue(live.get("mouths") > 96);
                assertTrue(measured);
                assertFalse(live.containsKey("mouth-stations"));
                throw refusal;
            }
            pending.merge(part, bytes, Math::addExact);
        }

        @Override public void allocated(String part, long bytes) {
            releaseReserved(part, bytes);
            long total = live.merge(part, bytes, Math::addExact);
            if (part.equals("mouth-stations") && total > 96) measured = true;
        }

        @Override public void releaseReserved(String part, long bytes) { subtract(pending, part, bytes); }
        @Override public void retire(String part, long bytes) { subtract(live, part, bytes); }
        @Override public void outputCounts(BlockCompositionAssembly.OutputCounts counts) {
            if (counts instanceof BlockCompositionAssembly.Assembled) assembled = true;
        }

        private static void subtract(Map<String, Long> balances, String part, long bytes) {
            long left = Math.subtractExact(balances.getOrDefault(part, 0L), bytes);
            assertTrue(left >= 0, part);
            if (left == 0) balances.remove(part);
            else balances.put(part, left);
        }
    }
}
