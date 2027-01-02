package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;

import static org.junit.jupiter.api.Assertions.*;

class PublicationPointLeaseTest {
    private final Round6Contracts.Quantizer levels = new Round6Contracts.Quantizer() {
        @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
        @Override public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    @Test
    void firstStationRefusalRetiresAllFourProfileArrays() {
        var form = overlappingValleys();
        var lease = new Account("stations");
        var failure = assertThrows(IllegalStateException.class,
            () -> ExactProfileAssembly.compile(form, lease, levels, SolveControl.NONE));
        assertEquals(List.of(PointMembershipIndex.valleyPeak(form)), lease.valley.grants);
        assertEquals(List.of(valleyBytes()), lease.valley.held);
        assertTrue(lease.index.grants.isEmpty());
        assertTrue(lease.detail.grants.isEmpty());
        assertEquals("stations", failure.getMessage());
        assertEquals(192, lease.liveAtFirstStation);
        lease.assertDrained();
    }

    @Test
    void geometryCallbackFailureRetiresIndexBeforeFirstStation() {
        var lease = new Account("geometry");
        var failure = assertThrows(IllegalStateException.class,
            () -> ExactProfileAssembly.compile(river(), lease, levels, SolveControl.NONE));
        assertEquals("geometry", failure.getMessage());
        assertEquals(-1, lease.liveAtFirstStation);
        lease.assertDrained();
    }

    @Test
    void successfulSurveyRetiresTheIndexExactlyOnce() {
        var lease = new Account("");
        try (var active = ExactProfileAssembly.compile(river(), lease, levels, SolveControl.NONE).columns()) {
            assertEquals(192, lease.liveAtFirstStation);
            lease.assertDrained();
        }
        lease.assertDrained();
    }

    // Nine valley memberships and two other kinds share one index cell. The ninth
    // entry grows five Detail columns, then two PointFacts columns in a separate step.
    private static StoredForm overlappingValleys() {
        var form = river();
        var band = new PointMembershipIndex.Band(8, 8, 12, 8, 5, 5);
        var entries = new ArrayList<PointMembershipIndex.Entry>();
        var runs = new ArrayList<LandformFacts.ValleyRun>();
        entries.add(new PointMembershipIndex.Entry(Membership.BASIN, 0, 0, band));
        for (int id = 0; id < 9; id++) {
            entries.add(new PointMembershipIndex.Entry(Membership.VALLEY, id, 0, band));
            runs.add(new LandformFacts.ValleyRun(id, id, 0, 0, 4, Round6Contracts.Valley.CANYON));
        }
        entries.add(new PointMembershipIndex.Entry(Membership.FLOODPLAIN, 0, 0, band));
        return form.withLandformFacts(LandformFacts.of(List.of(), runs, entries, form.landformFacts().activePieces()));
    }

    private static ErosionState state() {
        var heights = new float[32 * 32];
        var land = new byte[heights.length];
        Arrays.fill(heights, 96);
        Arrays.fill(land, (byte) 1);
        var state = new ErosionState(new Lattice(32, 32, 1), heights, land, heights, heights, 63);
        state.alluvium = new float[land.length];
        Arrays.fill(state.alluvium, 2);
        var credit = new ErosionState.SlopeCover(Material.TALUS, 2, 96, 2);
        state.finalSlopeCover = Map.of(12 * 32 + 10, credit, 12 * 32 + 11, credit);
        return state;
    }

    // The fields of an object: a header of 16 and eight for each reference, double and long, rounded up to eight.
    private static long object(int wide, int ints, int bytes) {
        return (16 + 8L * wide + 4L * ints + bytes + 7) & ~7L;
    }

    // Each sample can keep a crest: its reader, flight and riffle, three doubles, five ints, one mark.
    private static final long SILL = object(3 + 3, 5, 1);
    // The rubble of one stretch of river: ten references and five ints, then six numbers, a core and two rows for twelve stones.
    private static final long RUBBLE = object(10, 5, 0) + 6 * AdaptiveLeaves.arrayBytes(12L * Double.BYTES) + AdaptiveLeaves.arrayBytes(12)
        + 2 * AdaptiveLeaves.arrayBytes(12L * Integer.BYTES);
    // The flight of a crest: six references, eight doubles and four ints, then six joints, five tips and lengths, the rubble of two stretches.
    private static final long FLIGHT = object(6 + 8, 4, 0) + AdaptiveLeaves.arrayBytes(6L * Double.BYTES)
        + 2 * AdaptiveLeaves.arrayBytes(5L * Double.BYTES) + 2 * RUBBLE;
    // The riffle beside it: a reader, nine doubles, eight ints and four marks.
    private static final long RIFFLE = object(1 + 9, 8, 4);
    // The unevenness of a bed: four fields of four corners.
    private static final long RELIEF = object(4, 0, 0) + 4 * object(4, 4, 0);
    // One tip of a river: three references and two ints, then 33 doubles for either bank.
    private static final long TIP = object(3, 2, 0) + 2 * AdaptiveLeaves.arrayBytes(33L * Double.BYTES);
    // The end of a pool: six references, a long, a double, five ints and two bytes, nine strengths, two fields of a wave, and a turn for
    // either bank with its reader, seven doubles and four numbers.
    private static final long POOL = object(6 + 2, 5, 2) + AdaptiveLeaves.arrayBytes(9L * Short.BYTES) + 2 * object(4, 4, 0) + 2 * object(1 + 7, 4, 0);
    // A section: ten references, 18 doubles, a long, three ints and a vote.
    private static final long BANKS = object(10 + 18 + 1, 3, 1);
    // A section with its two choices of a river, three references, nine doubles, two ints and three marks each, with what it makes for a
    // bed and two tips, and the two sections it lends out, each with two tips of its own.
    private static final long SECTION = BANKS + 2 * object(3 + 9, 2, 3) + RELIEF + 2 * TIP + POOL + 2 * (BANKS + 2 * TIP);
    // The squares of a choice: 144 for itself, 32 segments with four doubles each, four squares, and in each of them two lists of
    // segments, a number and three doubles for each of its 64 columns.
    private static final long INDEX = 144 + AdaptiveLeaves.arrayBytes(32L * Integer.BYTES) + AdaptiveLeaves.arrayBytes(4L * 32 * Double.BYTES)
        + AdaptiveLeaves.arrayBytes(4L * 8) + 4 * (128 + 2 * AdaptiveLeaves.arrayBytes(32L * Integer.BYTES)
        + AdaptiveLeaves.arrayBytes(64L * Integer.BYTES) + AdaptiveLeaves.arrayBytes(3L * 64 * Double.BYTES));
    // Two live sections and one index of choices. Each window starts with two index arrays, the square bound and seven chord plus three
    // projection doubles.
    private static final long WINDOWS = 2 * SECTION + INDEX + AdaptiveLeaves.arrayBytes(4L * 8) + 4 * (344
        + 2 * AdaptiveLeaves.arrayBytes(32L * Integer.BYTES) + AdaptiveLeaves.arrayBytes(32L * Float.BYTES)
        + AdaptiveLeaves.arrayBytes(32L * (7 + 3) * Double.BYTES));
    // The outline of a lake: nine references, twelve doubles, three ints and six marks, two pages of 32 by 32 squares with a key and a
    // share each, the weights of a column, and 16 squares with six references, a double, six ints, one mark and 512 numbers for their
    // lists.
    private static final long OUTLINE = object(9 + 12, 3, 6) + 4 * AdaptiveLeaves.arrayBytes(32L * 32 * Integer.BYTES)
        + 2 * AdaptiveLeaves.arrayBytes(4L * Double.BYTES) + AdaptiveLeaves.arrayBytes(16L * 8)
        + 16 * (object(6 + 1, 6, 1) + AdaptiveLeaves.arrayBytes(512L * Integer.BYTES));
    // Body, fan work, delta neighbours, cubic weights, segment buffer, windows, crest, point ring and the outline of a lake.
    static final long SAMPLE = object(28 + 44 + 2, 35, 12 + 2 + 2) + 1_152 + AdaptiveLeaves.arrayBytes(9L * Integer.BYTES)
        + 2 * AdaptiveLeaves.arrayBytes(4L * Double.BYTES) + AdaptiveLeaves.arrayBytes(32L * Integer.BYTES)
        + WINDOWS + SILL + FLIGHT + RIFFLE + 4_048 + OUTLINE;
    static final long INITIAL_POINT_BYTES = 144 + 2 * SAMPLE + 80 + 5 * AdaptiveLeaves.arrayBytes(8L * 8)
        + 128 + 2 * AdaptiveLeaves.arrayBytes(8L * 8);

    private static long valleyBytes() {
        return 32 + 80 + 5 * 96 + PointMembershipIndex.capacity(9, 1, 9, false);
    }

    @Test
    void theDryBatchNeedsNoIndexBesideTheRetiredProfileValley() throws IOException {
        var form = overlappingValleys();
        var lease = new Account("");
        var expected = BlockCompositionAssembly.compile(form, state(), (x, z) -> 96, levels, SolveControl.NONE);
        var actual = BlockCompositionAssembly.compile(form, state(), lease, levels, SolveControl.NONE);
        assertEquals(2, actual.facts().columns().stream().filter(BlockFacts.Column::materialOnly).count());
        assertArrayEquals(PackedBlockFactsTest.encoded(expected.facts()), PackedBlockFactsTest.encoded(actual.facts()));
        long held = valleyBytes();
        assertEquals(List.of(PointMembershipIndex.valleyPeak(form), held + 5 * 160), lease.valley.grants);
        assertEquals(List.of(held, held + 5 * 160), lease.valley.held);
        assertEquals(List.of(5 * 96L, held + 5 * (160 - 96)), lease.valley.retired);
        assertEquals(2, lease.reader.grants.size(), "composition and profile readers");
        assertTrue(lease.reader.grants.getLast() <= FluvialReader.publicationReaderBytes(form));
        assertEquals(List.of(), lease.index.grants);
        assertEquals(List.of(INITIAL_POINT_BYTES), lease.detail.grants);
        assertEquals(List.of(INITIAL_POINT_BYTES), lease.detail.retired);
        lease.assertDrained();
    }

    private static List<BlockFacts.Column> edits() {
        var rows = new ArrayList<BlockFacts.Column>();
        for (int x = 10; x <= 11; x++) rows.add(new BlockFacts.Column(x, 12, 96, Round6Contracts.NO_Y,
            Round6Contracts.WetKind.DRY, Material.TALUS, 1, 0, false, -1, null, List.of()));
        return rows;
    }

    @Test
    void materialReusesOneFullIndexAndFundsBothOutputGenerations() throws IOException {
        var form = overlappingValleys();
        var lease = new Account("");
        var expected = SurfaceMaterial.finish(form, state(), edits(), (x, z) -> 96, levels, SolveControl.NONE);
        var actual = SurfaceMaterial.finish(form, state(), edits(), lease, levels, SolveControl.NONE);
        assertEquals(expected, actual);
        assertArrayEquals(PackedBlockFactsTest.encoded(BlockFacts.of(expected)), PackedBlockFactsTest.encoded(BlockFacts.of(actual)));
        assertTrue(lease.valley.grants.isEmpty());
        assertEquals(1, lease.reader.grants.size());
        lease.assertMaterial(form);
        lease.assertPointsClosed();
    }

    @Test
    void refusedOutputGrowthUnwindsTheExpandedDetailAndTheReader() {
        var lease = new Account("output");
        var failure = assertThrows(IllegalStateException.class,
            () -> SurfaceMaterial.finish(overlappingValleys(), state(), edits(), lease, levels, SolveControl.NONE));
        assertEquals("output", failure.getMessage());
        assertEquals(List.of(INITIAL_POINT_BYTES, INITIAL_POINT_BYTES + 5 * 160), lease.detail.held);
        assertEquals(List.of(5 * 96L, INITIAL_POINT_BYTES + 5 * (160 - 96)), lease.detail.retired);
        lease.assertPointsClosed();
    }

    private static StoredForm river() {
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        read.sideReach = 0;
        read.freeboard = 2;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, 32, 32, 63, read);
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        byte[] cover = new byte[flags.length];
        Arrays.fill(cover, (byte) 8);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null, null, cover, null);
        var vectors = ChannelVectors.of(new int[]{0, 2}, new float[]{8, 12}, new float[]{8, 8},
            new float[]{80, 80}, new float[]{4, 4}, new float[]{1, 1}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_JOIN}, new float[0], new int[0], 0, 0, 1, 1, new int[]{0, 1}, new int[]{0});
        var active = new LandformFacts.ActivePiece(0, 0, 0, 0, 0, 0, 1, 0, 4);
        return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors)
            .withLandformFacts(LandformFacts.of(List.of(), List.of(), List.of(), List.of(active)));
    }

    private static final class Part {
        long capacity, live;
        final List<Long> grants = new ArrayList<>(), held = new ArrayList<>(), retired = new ArrayList<>();

        void reserve(long bytes) {
            capacity += bytes;
            if (bytes > 0) grants.add(capacity);
            assertTrue(capacity >= live);
        }

        void allocate(long bytes) {
            live += bytes;
            held.add(live);
            assertTrue(live <= capacity);
        }

        void retire(long bytes) {
            live -= bytes;
            capacity -= bytes;
            retired.add(bytes);
            assertTrue(live >= 0);
        }
    }

    private static final class Account implements BlockCompositionAssembly.Lease, OwnedBase {
        final String deny;
        final Part valley = new Part(), index = new Part(), detail = new Part(), reader = new Part();
        final Map<String, Part> parts = Map.of("profile-valley", valley, "point-index", index,
            "point-detail", detail, "reader", reader);
        long pointPeak;
        long reserved, live, retired, liveAtGeometry = -1, liveAtFirstStation = -1;

        Account(String deny) { this.deny = deny; }
        @Override public double height(int x, int z) { return 96; }

        @Override public void reserveRequired(String part, long bytes) {
            if (part.equals("profile-valleys") || part.equals("material-points")) fail("duplicate outer charge");
            var tracked = parts.get(part);
            if (tracked != null) {
                if (tracked == detail && deny.equals("output") && bytes == 2 * 160) throw new IllegalStateException("output");
                tracked.reserve(bytes);
                if (tracked == index || tracked == detail) assertEquals(0, valley.capacity);
                pointPeak = Math.max(pointPeak, valley.capacity + index.capacity + detail.capacity);
            }
            if (part.equals("profile-index")) reserved += bytes;
            if (part.equals("stations") && liveAtFirstStation == -1) {
                liveAtFirstStation = live;
                if (deny.equals("stations")) throw new IllegalStateException("stations");
            }
        }

        @Override public void allocated(String part, long bytes) {
            if (parts.containsKey(part)) parts.get(part).allocate(bytes);
            if (!part.equals("profile-index")) return;
            live += bytes;
            assertEquals(reserved, live);
        }

        @Override public void outputCounts(BlockCompositionAssembly.OutputCounts counts) {
            if (counts instanceof BlockCompositionAssembly.Geometry) {
                liveAtGeometry = live;
                if (deny.equals("geometry")) throw new IllegalStateException("geometry");
            }
        }

        @Override public void retire(String part, long bytes) {
            if (parts.containsKey(part)) parts.get(part).retire(bytes);
            if (!part.equals("profile-index")) return;
            live -= bytes;
            reserved -= bytes;
            retired += bytes;
        }

        void assertMaterial(StoredForm form) {
            long build = FluvialReader.actualPointIndexBytes(11, 11, 11, true);
            long retained = FluvialReader.actualPointIndexBytes(11, 1, 11, false);
            assertEquals(List.of(build), index.grants);
            assertEquals(List.of(retained), index.held);
            assertEquals(List.of(retained), index.retired);
            long expanded = INITIAL_POINT_BYTES + 5 * (160 - 96);
            var overlap = List.of(INITIAL_POINT_BYTES, INITIAL_POINT_BYTES + 5 * 160, expanded + 2 * 160);
            assertEquals(overlap, detail.grants);
            assertEquals(overlap, detail.held);
            assertEquals(List.of(5 * 96L, 2 * 96L, expanded + 2 * (160 - 96)), detail.retired);
            assertEquals(INITIAL_POINT_BYTES + build, pointPeak);
            assertEquals(FluvialReader.publicationPointBytes(form), pointPeak);
        }

        void assertPointsClosed() {
            parts.forEach((name, part) -> {
                assertEquals(0, part.capacity, name);
                assertEquals(0, part.live, name);
            });
        }

        void assertDrained() {
            assertPointsClosed();
            // V=2 and m=1 give seven int arrays with a 48-byte charge each.
            assertEquals(192, liveAtGeometry);
            assertEquals(192, retired);
            assertEquals(0, live);
            assertEquals(0, reserved);
        }
    }
}
