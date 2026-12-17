package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Band;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Rectangle;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

class PagedWetlandSheetsTest {
    private static final int LEVEL = 30;

    private static final class Polls implements SolveControl {
        int checks;
        boolean cancel;

        @Override public boolean cancelled() {
            checks++;
            return cancel;
        }

        @Override public void progress(String stage, double fraction) {}
    }

    @Test
    void cancellationAtDense4096PrecedesTheNextSparseSampleFailure() {
        var polls = new Polls();
        AdaptiveLakeShore.OwnedBase base = (x, z) -> {
            if (x == 58 && z == 56) polls.cancel = true; // Dense index 4062.
            if (x == 55 && z == 57) throw new IllegalStateException("sample 4128");
            return Double.NaN;
        };
        try (var p = WetlandSheets.open(BlockCompositionAssembly.Lease.none(), WetKind.WETLAND, LEVEL)) {
            p.include(new Band(0, 0, 64, 64, 1, 1), SolveControl.NONE);
            assertThrows(CancellationException.class, () -> {
                for (p.rewind(); p.next(polls); ) base.height(p.x(), p.z());
            });
            assertTrue(polls.cancel);
            assertEquals(2, polls.checks);
        }
    }

    @Test
    void bothOuterPassesAndSeedScanPollAcrossLeadingInteriorAndTrailingGaps() {
        var window = new BlockWindow(-1, -1, 8195, 4);
        try (var p = WetlandSheets.open(BlockCompositionAssembly.Lease.none(), WetKind.WETLAND, LEVEL)) {
            var inclusion = new Polls();
            p.include(new Rectangle(8192, 0, 8192, 0), inclusion);
            p.include(new Rectangle(0, 1, 0, 1), inclusion);
            assertEquals(2, inclusion.checks, "one check per piece row");
            assertOuterPolls(p, window);
            var seeds = new Polls();
            assertEquals(0, p.certify(seeds).wetColumns());
            assertEquals(Math.ceilDiv(window.size(), 8192), seeds.checks);
            assertOuterPolls(p, window);
        }
    }

    private static void assertOuterPolls(WetlandSheets.Paged p, BlockWindow window) {
        var polls = new Polls();
        int visits = 0;
        for (p.rewind(); p.next(polls); ) {
            assertEquals(1 + window.at(p.x(), p.z()) / 4096, polls.checks);
            visits++;
        }
        assertEquals(10, visits);
        assertFalse(p.next(polls));
        assertEquals(Math.ceilDiv(window.size(), 4096), polls.checks);
    }

    @Test
    void emptyFootprintStillPollsTheFullBandBeforeReturning() {
        var polls = new Polls();
        try (var p = WetlandSheets.open(BlockCompositionAssembly.Lease.none(), WetKind.WETLAND, LEVEL)) {
            p.include(new Band(0.5, 0.5, 4095.5, 0.5, 0, 0), SolveControl.NONE);
            p.rewind();
            assertFalse(p.next(polls));
            assertEquals(5, polls.checks); // 4099 by 4 cells, none on the zero-width band.
        }
    }

    @Test
    void interleavedSignedRowsOverlappingBandsAndSheetNumbersMatchDenseWalk() {
        var f = new Fixture(new Rectangle(15, -16, 25, -16), new Rectangle(-20, -15, -9, -15),
            new Band(41.5, 14.25, -46.5, -5.75, 0.25, 2.25),
            new Band(-12, -2, 12, 5, 1.5, 0.5), new Band(3, 17, 3, -7, 0, 0),
            new Band(-44.5, 14, -23.5, 14, 0.5, 1.0));
        var sheets = f.compare(WetKind.WETLAND);
        assertEquals(0, sheets.sheetAt(15, -16));
        assertEquals(1, sheets.sheetAt(-20, -15));
        assertEquals(0, sheets.dryMembers());
    }

    @Test
    void lateLeakOrDeepCellRollsBackAcrossPagesWithoutBridgingDiagonalContact() {
        var f = new Fixture(new Rectangle(-144, -1, 143, -1), new Rectangle(144, 0, 144, 0));
        var sealed = f.compare(WetKind.WETLAND);
        assertEquals(2, sealed.count());
        assertEquals(289, sealed.wetColumns());
        int corner = f.window.at(143, -2);
        f.top[corner] = NO_Y;
        var leaking = f.compare(WetKind.WETLAND);
        assertEquals(1, leaking.wetColumns());
        assertEquals(288, leaking.dryMembers());
        assertEquals(NO_Y, leaking.waterAt(-144, -1));
        assertEquals(LEVEL, leaking.waterAt(144, 0));
        f.top[corner] = LEVEL;
        f.top[f.window.at(143, -1)] = LEVEL - 2;
        assertEquals(1, f.compare(WetKind.WETLAND).wetColumns());
        assertEquals(289, f.compare(WetKind.OXBOW).wetColumns());
    }

    @Test
    void openBranchRequiresRegisteredMouthAndStillRejectsAnUnsealedComponent() {
        var f = new Fixture(new Rectangle(-7, 7, 23, 8));
        assertEquals(0, f.compare(WetKind.OPEN_BRANCH).count());
        int mouth = f.window.at(24, 7);
        f.wet[mouth] = WetKind.RIVER;
        f.top[mouth] = LEVEL - 4;
        assertEquals(0, f.compare(WetKind.OPEN_BRANCH).count());
        f.mouth[mouth] = true;
        assertEquals(62, f.compare(WetKind.OPEN_BRANCH).wetColumns());
        f.top[f.window.at(-8, 8)] = LEVEL - 1;
        assertEquals(0, f.compare(WetKind.OPEN_BRANCH).wetColumns());
    }

    @Test
    void oneLakeKeepsItsDryFringeAndMultipleLakesWithdrawTheWholeOxbow() {
        var f = new Fixture(new Rectangle(-9, 8, 12, 8), new Rectangle(15, 8, 15, 8));
        for (int x = -9; x <= 12; x++) {
            int q = f.window.at(x, 8);
            f.wet[q] = WetKind.LAKE;
            f.lake[q] = 5;
            f.top[q] = LEVEL - 3;
        }
        var one = f.compare(WetKind.OXBOW);
        assertEquals(22, one.wetColumns());
        assertEquals(NO_Y, one.waterAt(15, 8));
        f.lake[f.window.at(12, 8)] = 8;
        assertEquals(0, f.compare(WetKind.OXBOW).count());
    }

    /** Independently rasterize the original full bounding box and compare every visit, including the halo. */
    private static final class Fixture {
        final PointMembershipIndex.Coverage[] pieces;
        final BlockWindow window;
        final int[] top, lake;
        final WetKind[] wet;
        final long[] source;
        final boolean[] mouth, present;

        Fixture(PointMembershipIndex.Coverage... pieces) {
            this.pieces = pieces;
            int x0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z0 = x0, z1 = x1;
            for (var piece : pieces) {
                var bounds = piece.bounds();
                x0 = Math.min(x0, bounds.minX());
                z0 = Math.min(z0, bounds.minZ());
                x1 = Math.max(x1, bounds.maxX());
                z1 = Math.max(z1, bounds.maxZ());
            }
            window = new BlockWindow(x0 - 1, z0 - 1, x1 - x0 + 3, z1 - z0 + 3);
            int n = window.size();
            top = new int[n];
            lake = new int[n];
            wet = new WetKind[n];
            source = new long[n];
            mouth = new boolean[n];
            present = new boolean[n];
            Arrays.fill(top, LEVEL);
            Arrays.fill(lake, -1);
            Arrays.fill(wet, WetKind.DRY);
            Arrays.fill(source, NO_KEY);
            for (int q = 0; q < n; q++) {
                for (var piece : pieces) {
                    if (Double.isNaN(piece.station(window.x(q), window.z(q)))) continue;
                    source[q] = 14;
                    top[q] = LEVEL - 1;
                    present[q] = true;
                    for (int side = 0; side < 4; side++) present[window.neighbor(q, side)] = true;
                }
            }
        }

        WetlandSheets.Sheets compare(WetKind kind) {
            int n = window.size();
            var independent = new byte[n];
            var levels = new int[n];
            Arrays.fill(levels, LEVEL);
            var matching = kind == WetKind.OXBOW ? new boolean[n] : null;
            var allowed = new boolean[n];
            long lakes = Arrays.stream(lake).filter(id -> id >= 0).distinct().count();
            try (var page = WetlandSheets.open(BlockCompositionAssembly.Lease.none(), kind, LEVEL)) {
                for (var piece : pieces) page.include(piece, SolveControl.NONE);
                page.rewind();
                for (int q = 0; q < n; q++) {
                    independent[q] = (byte) wet[q].code;
                    if (!present[q]) continue;
                    assertTrue(page.next(SolveControl.NONE));
                    assertEquals(q, window.at(page.x(), page.z()));
                    assertEquals(source[q] != NO_KEY, page.member());
                    page.measure(top[q], wet[q]);
                    if (mouth[q]) page.riverMouth();
                    if (lake[q] >= 0) {
                        matching[q] = true;
                        page.matchingLake(lake[q]);
                        allowed[q] = lakes == 1;
                    } else if (source[q] != NO_KEY && wet[q] == WetKind.DRY) {
                        page.land(true, kind != WetKind.OPEN_BRANCH);
                        allowed[q] = lakes == 0;
                    }
                }
                assertFalse(page.next(SolveControl.NONE));
                var dense = WetlandSheets.certify(new WetlandSheets.Ground(window, top, independent, allowed, source, levels),
                    kind, matching, kind == WetKind.OPEN_BRANCH ? mouth : null, SolveControl.NONE);
                var result = page.certify(SolveControl.NONE);
                assertEquals(dense.count(), result.count());
                assertEquals(dense.wetColumns(), result.wetColumns());
                assertEquals(dense.dryMembers(), result.dryMembers());
                for (page.rewind(); page.next(SolveControl.NONE); ) {
                    assertEquals(dense.sheetAt(page.x(), page.z()), page.sheet());
                    assertEquals(dense.waterAt(page.x(), page.z()), page.water());
                    assertEquals(allowed[window.at(page.x(), page.z())], page.admitted());
                }
                return dense;
            }
        }
    }

    @Test
    void farApartDryColumnsPayForOnlyTwoPagesAndNoQueue() {
        var lease = new Ledger();
        try (var p = WetlandSheets.open(lease, WetKind.DRY, NO_Y)) {
            for (int v : new int[] {1_000_000_003, -999_999_997}) p.include(new Rectangle(v, v, v, v), SolveControl.NONE);
            int visits = 0;
            for (p.rewind(); p.next(SolveControl.NONE); ) {
                p.measure(LEVEL, WetKind.DRY);
                if (p.member()) p.land(p.x() < 0, true);
                visits++;
            }
            assertEquals(10, visits);
            assertEquals(2, p.certify(SolveControl.NONE).dryMembers());
            for (p.rewind(); p.next(SolveControl.NONE); ) {
                assertEquals(NO_Y, p.water());
                assertEquals(p.member(), p.drySurface());
                assertEquals(p.member() && p.x() < 0, p.admitted());
            }
            assertEquals(224L + 2 * 720L, p.bytes());
            assertEquals(p.bytes(), lease.live);
            assertEquals(4, lease.allocations);
        }
        assertEquals(0, lease.reserved);
        assertEquals(0, lease.live);
        assertThrows(ArithmeticException.class, () -> WetlandSheets.Paged.bytes(Long.MAX_VALUE, 0));
        assertThrows(ArithmeticException.class, () -> WetlandSheets.Paged.bytes(0, Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> WetlandSheets.Paged.bytes(-1, 0));
    }

    @Test
    void summaryIsReservedAtOpenButLiveOnlyAfterSuccessfulCertification() {
        var lease = new Ledger();
        try (var p = WetlandSheets.open(lease, WetKind.WETLAND, LEVEL)) {
            assertEquals(224, lease.reserved);
            assertEquals(176, lease.live);
            p.include(new Rectangle(3, 3, 3, 3), SolveControl.NONE);
            assertEquals(224 + 720, lease.reserved);
            assertEquals(176 + 720, lease.live);
            var result = p.certify(SolveControl.NONE);
            assertSame(result, p.certify(SolveControl.NONE));
            assertEquals(224 + 720, lease.reserved);
            assertEquals(lease.reserved, lease.live);
        }
        assertEquals(0, lease.released);
        assertEquals(0, lease.live);
        assertEquals(0, lease.reserved);
    }

    @Test
    void fifoIsChargedBeforeGrowthReusedAcrossComponentsAndRetiredOnRefusal() {
        var lease = new Ledger();
        try (var p = WetlandSheets.open(lease, WetKind.WETLAND, LEVEL)) {
            prepareTwoRuns(p);
            assertEquals(224L + 33 * 720L, p.bytes());
            var polls = new Polls();
            assertEquals(514, p.certify(polls).wetColumns());
            assertEquals(3, polls.checks, "one seed check and two flood heads, none on writeback");
            assertEquals(224L + 33 * 720L + 2 * 2128L, p.bytes());
            assertEquals(WetlandSheets.Paged.bytes(33, 2), lease.live);
            assertEquals(37, lease.allocations);
        }
        assertEquals(0, lease.reserved);
        assertEquals(0, lease.live);
        lease.limit = WetlandSheets.Paged.bytes(33, 1);
        assertThrows(CancellationException.class, () -> {
            try (var p = WetlandSheets.open(lease, WetKind.WETLAND, LEVEL)) {
                prepareTwoRuns(p);
                p.certify(SolveControl.NONE);
            }
        });
        assertEquals(48, lease.released);
        assertEquals(lease.limit - 48, lease.lastRetired);
        assertEquals(0, lease.reserved);
        assertEquals(0, lease.live);
    }

    private static void prepareTwoRuns(WetlandSheets.Paged p) {
        p.include(new Rectangle(1, 2, 257, 2), SolveControl.NONE);
        p.include(new Rectangle(1, 5, 257, 5), SolveControl.NONE);
        for (p.rewind(); p.next(SolveControl.NONE); ) {
            p.measure(p.member() ? LEVEL - 1 : LEVEL, WetKind.DRY);
            if (p.member()) p.land(true, true);
        }
    }

    private static final class Ledger implements BlockCompositionAssembly.Lease {
        long live, reserved, released, lastRetired, limit = Long.MAX_VALUE;
        int allocations;

        @Override
        public void reserveRequired(String part, long bytes) {
            assertEquals("wetland", part);
            long total = Math.addExact(reserved, bytes);
            if (total > limit) throw new CancellationException("refused wetland page");
            reserved = total;
        }

        @Override
        public void allocated(String part, long bytes) {
            assertEquals("wetland", part);
            live = Math.addExact(live, bytes);
            assertTrue(live <= reserved);
            allocations++;
        }

        @Override
        public void releaseReserved(String part, long bytes) {
            assertEquals("wetland", part);
            assertEquals(reserved - live, bytes);
            reserved -= bytes;
            released += bytes;
        }

        @Override
        public void retire(String part, long bytes) {
            assertEquals("wetland", part);
            assertEquals(live, bytes);
            lastRetired = bytes;
            reserved -= bytes;
            live = 0;
        }
    }
}
