package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Band;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Entry;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Rectangle;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class FluvialReaderLeaseTest {
    @Test void replacementAndOutOfOrderClosesPreserveEachDerivedUntilItsLastHolder() {
        var form = cached();
        var ledger = new Ledger();
        var seed = new FluvialReader(form).derived();
        var cache = FluvialReader.pin(form.vectors, ledger);
        long first = 48 + seed.bytes();
        assertEquals(48 + first, ledger.live);
        var a = FluvialReader.open(form, ledger);
        var b = FluvialReader.open(form, ledger);
        assertSame(seed, a.derived());
        assertTrue(a.sharesDerivedWith(b));
        assertEquals(48 + first + 2 * 192, ledger.live);
        assertEquals(ledger.live + 192, FluvialReader.publicationReaderBytes(form));

        form.header.read.lakeStrip = -0.0;
        ledger.limit = ledger.live + 192;
        assertThrows(Denied.class, () -> FluvialReader.open(form, ledger));
        assertSame(seed, form.vectors.readerCache.latest);
        assertEquals(48 + first + 2 * 192, ledger.live);
        ledger.limit = Long.MAX_VALUE;
        var replacement = FluvialReader.open(form, ledger);
        assertFalse(replacement.sharesDerivedWith(a));
        long second = 48 + replacement.derivedBytes();
        assertEquals(48 + first + second + 3 * 192, ledger.live);
        a.close();
        a.close();
        replacement.close();
        assertEquals(48 + first + second + 192, ledger.live);
        cache.close();
        assertEquals(first + 192, ledger.live);
        assertNull(form.vectors.readerCache.latest);
        assertNull(form.vectors.readerCache.account);
        b.close();
        assertEquals(0, ledger.live);
    }

    @Test void waterMarksAndBankSelectorsHaveDistinctReaderKeysAndContent() {
        var form = cached();
        var read = form.header.read;
        var keys = new HashSet<Double>();
        var hashes = new HashSet<String>();
        for (int vertices : new int[]{0, Integer.MAX_VALUE - 1, Integer.MAX_VALUE}) {
            read.set("bankVertices", Integer.toString(vertices));
            for (int falls = 0; falls <= 2; falls++) {
                read.waterfalls = falls > 0;
                read.tallFalls = falls == 2;
                for (boolean glaciers : new boolean[]{false, true}) {
                    read.glaciers = glaciers;
                    try (var reader = new FluvialReader(form); var again = new FluvialReader(form)) {
                        assertTrue(reader.sharesDerivedWith(again));
                        double key = reader.derived().parameters[28];
                        assertEquals(read.bankKey(), ((long) key >>> 16) & ((1L << 34) - 1));
                        assertTrue(keys.add(key));
                        assertTrue(hashes.add(ContentHash.of(form)));
                    }
                }
            }
        }
    }

    @Test void firstOwnedDetailReservesKeysBeforeAllocationAndShrinksToDistinctCells() {
        var box = new Rectangle(0, 0, 16, 16);
        var facts = LandformFacts.of(List.of(), List.of(), List.of(
            new Entry(Membership.BASIN, 1, 0, box), new Entry(Membership.BASIN, 2, 0, box)));
        var form = cached().withLandformFacts(facts);
        var ledger = new Ledger();
        var point = new Round6Contracts.PointFacts();
        try (var reader = FluvialReader.open(form, ledger); var detail = FluvialReader.PointDetail.open(ledger)) {
            long prior = ledger.live;
            reader.samplePoint(-1, 4, 100, point, detail, null);
            assertEquals(0, reader.membershipBytes());
            long peak = FluvialReader.actualPointIndexBytes(2, 2, 2, true);
            ledger.limit = prior + peak - 1;
            assertThrows(Denied.class, () -> reader.samplePoint(4, 4, 100, point, detail, null));
            assertEquals(0, reader.membershipBytes());
            assertEquals(prior, ledger.live);
            ledger.limit++;
            reader.samplePoint(4, 4, 100, point, detail, null);
            assertEquals(2, point.count());
            long actual = FluvialReader.actualPointIndexBytes(2, 1, 2, false);
            assertEquals(actual, reader.membershipBytes());
            assertEquals(prior + actual, ledger.live);
            assertEquals(prior + peak, ledger.lastPeak);
            ledger.limit = ledger.live;
            reader.samplePoint(4, 4, 100, point, detail, null);
            assertEquals(prior + actual, ledger.live);
        }
        assertEquals(0, ledger.live);
    }

    @Test void valleySubsetHasItsOwnAdmissionAndOverlappingDetailGrowth() {
        var entries = new ArrayList<Entry>();
        entries.add(new Entry(Membership.BASIN, 0, 0, new Rectangle(Integer.MIN_VALUE, 0, Integer.MAX_VALUE, 0)));
        var runs = new ArrayList<LandformFacts.ValleyRun>();
        for (int i = 0; i < 9; i++) {
            entries.add(new Entry(Membership.VALLEY, i, 0, new Band(2, 2, 3, 2, 1, 1)));
            runs.add(new LandformFacts.ValleyRun(i, i, 1, 0, 1, Round6Contracts.Valley.V_VALLEY));
        }
        var facts = LandformFacts.of(List.of(), runs, entries);
        var form = cached().withLandformFacts(facts);
        form.header.read.c4Hydraulics = true;
        long full = FluvialReader.actualPointIndexBytes(facts, true);
        assertEquals(PointMembershipIndex.sortBytes(10), full);
        var ledger = new Ledger();
        long peak = 32 + 80 + 5 * 96 + FluvialReader.actualPointIndexBytes(9, 9, 9, true);
        assertEquals(peak, PointMembershipIndex.valleyPeak(form));
        // The two live samples outweigh this small lookup. They are never open beside it.
        long samples = PublicationPointLeaseTest.INITIAL_POINT_BYTES - (80 + 5 * 96) - (128 + 2 * 96);
        assertEquals(Math.max(samples + PointMembershipIndex.pointPeak(entries), peak), FluvialReader.publicationPointBytes(form));
        ledger.limit = peak - 1;
        assertThrows(Denied.class, () -> PointMembershipIndex.valleys(form, ledger));
        assertEquals(0, ledger.live);
        ledger.limit++;
        try (var lookup = PointMembershipIndex.valleys(form, ledger)) {
            long held = 32 + 80 + 5 * 96 + FluvialReader.actualPointIndexBytes(9, 1, 9, false);
            assertEquals(held, ledger.live);
            assertEquals(held, lookup.bytes());
            ledger.limit = held + 5 * 160 - 1;
            assertThrows(Denied.class, () -> lookup.index.collect(2, 2, lookup.detail));
            assertEquals(8, lookup.detail.count());
            assertEquals(held, ledger.live);
            ledger.limit++;
            assertSame(lookup.detail, lookup.collect(2, 2));
            assertEquals(9, lookup.detail.count());
            assertEquals(8, lookup.detail.id(8));
            assertEquals(held + 5 * 160, ledger.lastPeak);
            assertEquals(held + 5 * (160 - 96), ledger.live);
            assertEquals(lookup.bytes(), ledger.live);
        }
        assertEquals(0, ledger.live);
        ledger.limit = Long.MAX_VALUE;
        var point = new Round6Contracts.PointFacts();
        try (var reader = FluvialReader.open(form, ledger)) {
            long prior = ledger.live;
            var detail = new FluvialReader.PointDetail();
            assertThrows(IllegalArgumentException.class, () -> reader.samplePoint(4, 4, 100, point, detail, null));
            assertEquals(0, reader.membershipBytes());
            assertEquals(prior, ledger.live);
        }
        assertEquals(0, ledger.live);
    }

    @Test void managedPointGrowsAfterItsDetailAndKeepsBothGenerationsFunded() {
        var entries = new ArrayList<Entry>();
        for (int i = 0; i < 17; i++) entries.add(new Entry(Membership.BASIN, i, 0, new Rectangle(3, 3, 6, 6)));
        var form = cached().withLandformFacts(LandformFacts.of(List.of(), List.of(), entries));
        var ledger = new Ledger();
        var external = new Round6Contracts.PointFacts();
        try (var reader = FluvialReader.open(form, ledger)) {
            long alone = ledger.live;
            long initial = PublicationPointLeaseTest.INITIAL_POINT_BYTES;
            ledger.limit = alone + initial - 1;
            assertThrows(Denied.class, () -> FluvialReader.PointDetail.open(ledger));
            ledger.limit = Long.MAX_VALUE;
            try (var detail = FluvialReader.PointDetail.open(ledger)) {
                var point = detail.point();
                assertEquals(initial, detail.bytes());
                assertEquals(alone + initial, ledger.live);
                reader.samplePoint(4, 4, 100, external, detail, null);
                long base = ledger.live;
                assertEquals(17, external.count());
                assertEquals(alone + initial + 5 * (288 - 96) + reader.membershipBytes(), base);
                ledger.limit = base + 2 * 160 - 1;
                assertThrows(Denied.class, () -> reader.samplePoint(4, 4, 100, point, detail, null));
                assertEquals(8, point.count());
                assertEquals(base, ledger.live);
                ledger.limit = base + 2 * (160 - 96) + 2 * 288;
                reader.samplePoint(4, 4, 100, point, detail, null);
                assertEquals(ledger.limit, ledger.lastPeak);
                assertEquals(base + 2 * (288 - 96), ledger.live);
                assertEquals(alone + reader.membershipBytes() + detail.bytes(), ledger.live);
                assertTrue(ledger.lastPeak - alone <= FluvialReader.publicationPointBytes(form));
                assertEquals(external.count(), point.count());
                for (int i = 0; i < point.count(); i++) {
                    assertEquals(external.kind(i), point.kind(i));
                    assertEquals(external.id(i), point.id(i));
                }
                ledger.limit = ledger.live;
                reader.samplePoint(4, 4, 100, point, detail, null);
                assertEquals(17, point.count());
            }
            assertEquals(alone + reader.membershipBytes(), ledger.live);
        }
        assertEquals(0, ledger.live);
        assertEquals(0, ledger.reserved);
    }

    @Test void leadInUsesTheReadersCurrentInheritanceSign() {
        var vectors = new ChannelVectors(new int[]{0, 3}, new float[]{0, 8, 8}, new float[]{0, 0, 8},
            new float[]{100, 76, 76}, new float[]{2, 2, 2}, new float[]{2, 2, 2}, new int[]{1},
            new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN}, new float[0], new int[0], 0, 0,
            1, 1, new int[]{0, 2}, new int[]{0, 1});
        var read = new ReadParameters();
        var reader = new FluvialReader(form(read, vectors));
        var point = new BlockSample();
        reader.sample(0, 0, 110, point);
        assertEquals(Double.doubleToRawLongBits(88), Double.doubleToRawLongBits(point.water));
        read.bendInherit = -1;
        reader.sample(0, 0, 110, point);
        assertEquals(Double.doubleToRawLongBits(84), Double.doubleToRawLongBits(point.water));
        read.bendInherit = -0.0;
        reader.sample(0, 0, 110, point);
        assertEquals(Double.doubleToRawLongBits(88), Double.doubleToRawLongBits(point.water));
    }

    @Test void verificationCannotPinAColdIndexAfterItsGrantCloses() {
        var form = cached();
        assertNull(form.vectors.readerCache.latest);
        var reader = FluvialReader.forVerification(form);
        assertNull(form.vectors.readerCache.latest);
        assertTrue(reader.derivedBytes() > 0);
        var warm = new FluvialReader(form);
        assertTrue(FluvialReader.forVerification(form).sharesDerivedWith(warm));
    }

    @Test void validationPreservesTheFirstNonfiniteFieldBeforeAnyRangeFailure() {
        var form = cached();
        var read = form.header.read;
        new FluvialReader(form);
        read.minHalfWidth = -1;
        read.bendInherit = Double.NaN;
        read.cliffBands = Double.POSITIVE_INFINITY;
        read.talusSlope = Double.NEGATIVE_INFINITY;
        assertEquals("read parameter bendInherit is not finite",
            assertThrows(IllegalArgumentException.class, () -> new FluvialReader(form)).getMessage());
        read.bendInherit = 1;
        assertEquals("read parameter cliffBands is not finite",
            assertThrows(IllegalArgumentException.class, () -> new FluvialReader(form)).getMessage());
        read.cliffBands = 0;
        assertEquals("read parameter talusSlope is not finite",
            assertThrows(IllegalArgumentException.class, () -> new FluvialReader(form)).getMessage());
        read.talusSlope = 0.7;
        assertEquals("minHalfWidth must be above 0",
            assertThrows(IllegalArgumentException.class, () -> new FluvialReader(form)).getMessage());
    }

    @Test void onlyAChainWithinOneStreamCanRequireACorrectionIntegral() {
        // Each split leaves three disjoint bends in total. Only the second
        // split puts all three on one steep stream.
        checkCorrectionForecast(3, 1, false);
        checkCorrectionForecast(5, 1, true);
        checkCorrectionForecast(5, -1, false);
    }

    private static void checkCorrectionForecast(int split, double inherit, boolean changed) {
        var read = new ReadParameters();
        read.bendInherit = inherit;
        var vectors = ChannelVectors.of(new int[]{0, split, 7},
            new float[]{0, 12, 12, 24, 24, 36, 36}, new float[]{0, 0, 12, 12, 24, 24, 36},
            new float[]{400, 352, 304, 256, 208, 160, 112}, new float[]{1, 1, 1, 1, 1, 1, 1},
            new float[]{2, 2, 2, 2, 2, 2, 2}, new int[]{1, 1}, new int[]{-1, -1},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN}, new float[0], new int[0],
            0, 0, 1, 1, new int[]{0, 5}, split == 3 ? new int[]{0, 1, 3, 4, 5} : new int[]{0, 1, 2, 3, 5});
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 6, 6, 62, read);
        var reader = new FluvialReader(header, (x, z) -> null, vectors);
        var derived = reader.derived();
        assertEquals(3, derived.runs().runStart().length);
        assertEquals(changed, derived.runs().dropChange() != null);
        assertEquals(changed, derived.levelCorrection() != null);
        assertEquals(reader.bytes(), FluvialReader.actualReaderBytes(vectors, read, false));
        long scratch = 2 * AdaptiveLeaves.arrayBytes(8L * vectors.x.length) + (changed ? 0 : AdaptiveLeaves.arrayBytes(8L * 3));
        assertEquals(reader.bytes() + scratch, FluvialReader.actualReaderBytes(vectors, read, true));
    }

    @Test void validationAndCacheHitsFitTheirConstructionBounds() {
        var form = cached();
        var v = form.vectors;
        var external = new ChannelVectors(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
            v.lakeLevel, v.lakeNodes, 0, 0, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
        // Includes the two section endpoint references and the optional bank correction reference.
        long endpoints = 2 * AdaptiveLeaves.arrayBytes(0);
        assertEquals(880 + endpoints, FluvialReader.actualReaderBytes(external, form.header.read, false));
        assertEquals(1008 + endpoints, FluvialReader.actualReaderBytes(external, form.header.read, true));
        var threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(threads != null && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled());
        var source = form.source();
        var batch = new FluvialReader[256];
        for (var vectors : List.of(external, v)) {
            for (int i = 0; i < batch.length; i++) batch[i] = new FluvialReader(form.header, source, vectors);
            long before = threads.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < batch.length; i++) batch[i] = new FluvialReader(form.header, source, vectors);
            long bytes = threads.getCurrentThreadAllocatedBytes() - before;
            assertEquals(vectors == v, batch[0].sharesDerivedWith(batch[1]));
            assertTrue(bytes <= batch.length * (vectors == v ? 192L : 1008L + endpoints), () -> "allocated " + bytes + " bytes");
        }
    }

    private static StoredForm cached() {
        var grid = new Lattice(5, 5, 4);
        var state = new ErosionState(grid, new float[25], new byte[25], new float[25], new float[25], 62);
        var network = ChannelNetwork.extract(state, new FlowRouting(grid), new ChannelNetwork.Parameters(), 0, 0);
        var read = new ReadParameters();
        return form(read, ChannelVectors.build(network, state, read, 0, 0));
    }

    private static StoredForm form(ReadParameters read, ChannelVectors vectors) {
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, 4, 5, 5, 62, read);
        byte[] flags = new byte[25];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        return new StoredForm(h, StoredForm.buildTiles(h, new float[25], new float[25], flags, new short[25], new byte[25]), vectors);
    }

    private static final class Denied extends RuntimeException {}

    private static final class Ledger implements BlockCompositionAssembly.Lease {
        long live, reserved, lastPeak, limit = Long.MAX_VALUE;

        @Override public void reserveRequired(String part, long bytes) {
            if (reserved + bytes > limit) throw new Denied();
            reserved += bytes;
            if (bytes > 0) lastPeak = reserved;
        }
        @Override public void allocated(String part, long bytes) {
            live += bytes;
            assertTrue(live <= reserved, part);
        }
        @Override public void retire(String part, long bytes) {
            live -= bytes;
            reserved -= bytes;
            assertTrue(live >= 0 && reserved >= live, part);
        }
    }
}
