package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PublicationContactsTest {
    @Test
    void detourCanUseNewContactsButNotADiagonalOrAnotherTree() {
        // The top pair used to meet at Y=9. Lowering the right level removes that
        // face. The lower two columns supply an alternate path only as a pair.
        long[] keys = {BlockWindow.key(-1, -1), BlockWindow.key(0, -1),
            BlockWindow.key(-1, 0), BlockWindow.key(0, 0)};
        int[] next = {1, 2, 3, -1};
        int[] before = {8, 5, 8, 5}, level = {10, 9, 10, 7};
        int[] bed = {8, 5, 6, 5}, water = {10, 8, 10, 7};
        try (var gate = new PublicationContacts(BlockCompositionAssembly.Lease.none(), keys, next, before, level,
                bed, key -> Arrays.binarySearch(keys, key), SolveControl.NONE)) {
            assertTrue(gate.preserves(0, i -> water[i]));
            next[2] = -1;
            assertFalse(gate.preserves(0, i -> water[i]), "the diagonal cannot replace a face");
            next[1] = -1;
            next[2] = 3;
            assertTrue(gate.preserves(2, i -> water[i]));
            assertFalse(gate.preserves(0, i -> water[i]), "do not retain another tree's connections");
            level[1] = 8;
            assertTrue(gate.preserves(0, i -> water[i]), "bed equal to the other water top was already a fall");
        }
    }

    @Test
    void onlyTheHybridTreeWithANewSplitReturnsToItsMeasuredPlacement() {
        for (boolean hybrid : new boolean[]{false, true}) {
            for (int allowed : new int[]{0, 1}) {
                var survey = new Probe(hybrid, allowed);
                var result = compile(survey, SolveControl.NONE);
                try (var columns = result.columns()) {
                    assertEquals(6, result.surveyedColumns());
                    assertEquals(hybrid ? 1 : 2, result.certifiedTrees());
                    assertEquals(hybrid ? 1 : 0, result.refusedTrees());
                    var first = columns.stream().filter(c -> c.z() == 0).toList();
                    var second = columns.stream().filter(c -> c.z() == 8).toList();
                    assertEquals(3, second.size());
                    assertEquals(79, second.get(1).waterTopY());
                    assertTrue(second.get(1).placementOverride());
                    if (hybrid) {
                        // On refusal, the station shared by 81 and 79 lacks dry-bank
                        // clearance for the high water. Only its upstream section survives.
                        assertEquals(1, first.size());
                        assertFalse(first.getFirst().placementOverride());
                        assertEquals(-1, columns.search(BlockWindow.key(0, 0)));
                    } else {
                        assertEquals(3, first.size());
                        assertEquals(81, first.get(1).baselineWaterTopY());
                        assertEquals(79, first.get(1).waterTopY());
                    }
                }
                assertEquals(List.of("PLAN", "MEASURE", "RESOLVE", "REPLAY", "COMPOSE"), survey.stages);
                assertEquals(allowed, survey.releases);
                assertEquals(1 - allowed, survey.walks);
                assertEquals(hybrid ? 1 : 0, survey.gates);
                survey.drained();
            }
        }
    }

    @Test
    void aDeniedSecondPageTriggersExactlyOneCompleteOrderedWalk() {
        var survey = new Probe(true, 1);
        ExactProfileAssemblyTest.compareNativeWalk(survey);
        assertEquals(2, survey.pages);
        assertEquals(1, survey.releases);
        assertEquals(1, survey.walks);
        assertEquals(1, survey.gates);
        assertFalse(survey.checking);
    }

    @Test
    void cancellationRetiresScratchWithoutFollowingAbandonedLinks() {
        var survey = new Probe(true, 0);
        int[] next = {-1}, heights = {0};
        var control = new SolveControl() {
            @Override public boolean cancelled() {
                assertEquals(-1, next[0], "no further polls after cancellation");
                // Make a cleanup walk observable even if it never polls again.
                next[0] = next.length;
                return true;
            }
            @Override public void progress(String stage, double fraction) {}
        };
        try (var gate = new PublicationContacts(survey, new long[1], next, heights, heights, heights,
                key -> -1, control)) {
            assertThrows(CancellationException.class, () -> gate.preserves(0, i -> 1));
            survey.drained();
        }
        survey.drained();
    }

    @Test
    void clearingACompletedProofPollsBeyondTheFirstBlock() {
        var survey = new Probe(true, 0);
        int rows = 8193;
        long[] keys = new long[rows];
        int[] next = new int[rows], heights = new int[rows];
        Arrays.setAll(keys, i -> BlockWindow.key(2 * i, 0));
        Arrays.setAll(next, i -> i + 1 < rows ? i + 1 : -1);
        var control = new SolveControl() {
            boolean scanned;
            int cleanupChecks;
            @Override public boolean cancelled() { return scanned && ++cleanupChecks == 2; }
            @Override public void progress(String stage, double fraction) {}
        };
        try (var gate = new PublicationContacts(survey, keys, next, heights, heights, heights,
                key -> -1, control)) {
            assertThrows(CancellationException.class, () -> gate.preserves(0, i -> {
                if (i == rows - 1) control.scanned = true;
                return 1;
            }));
            survey.drained();
        }
        survey.drained();
    }

    @Test
    void scratchIsReturnedOnFailedAllocationAndCancellation() {
        for (String part : List.of("profile-columns", "profile-sort", "profile-contacts")) {
            var survey = new Probe(true, 1) {
                @Override public void allocated(String name, long bytes) {
                    if (name.equals(part)) throw new IllegalStateException(part);
                    super.allocated(name, bytes);
                }
            };
            assertEquals(part, assertThrows(IllegalStateException.class, () -> compile(survey, SolveControl.NONE)).getMessage());
            survey.drained();
            assertEquals(1, survey.releases);
        }
        var cancelled = new Probe(true, 0);
        assertThrows(CancellationException.class, () -> compile(cancelled, new SolveControl() {
            @Override public boolean cancelled() { return cancelled.checking; }
            @Override public void progress(String stage, double fraction) {}
        }));
        cancelled.drained();
    }

    // The middle point shares a station with the endpoint. Both stations can solve
    // to 83 -> 79, but only the second river has an upstream bed below 79.
    private static ExactProfileAssembly.Result compile(Probe survey, SolveControl control) {
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        read.sideReach = 0;
        read.freeboard = 2;
        var header = new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63, read);
        var flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        int[] index = new int[17], segments = new int[32];
        for (int i = 0; i < 16; i++) {
            index[i + 1] = 2 * (i + 1);
            segments[2 * i + 1] = 2;
        }
        var vectors = ChannelVectors.of(new int[]{0, 2, 4}, new float[]{-1, 1, -1, 1}, new float[]{0, 0, 8, 8},
            new float[]{83, 79, 83, 79}, new float[]{3, 5, 5, 5}, new float[]{1, 1, 1, 1},
            new int[]{1, 1}, new int[]{-1, -1}, new byte[]{ChannelVectors.END_JOIN, ChannelVectors.END_JOIN},
            new float[0], new int[0], -64, -64, 4, 4, index, segments);
        var pieces = List.of(new LandformFacts.ActivePiece(0, 0, 0, 0, 0, 0, 1, 0, 2),
            new LandformFacts.ActivePiece(1, 0, 0, 1, 2, 0, 1, 0, 2));
        var form = new StoredForm(header, new StoredForm.Tile[]{tile}, vectors)
            .withLandformFacts(LandformFacts.of(List.of(), List.of(), List.of(), pieces));
        return ExactProfileAssembly.compile(form, survey, new Round6Contracts.Quantizer() {
            @Override public int solidTopY(double height) { return (int) Math.floor(height); }
            @Override public int waterTopY(double level) { return (int) Math.floor(level); }
        }, control);
    }

    private static class Probe implements BlockCompositionAssembly.Replay, BlockCompositionAssembly.Lease {
        final List<String> stages = new ArrayList<>();
        final boolean hybrid;
        final int allowed;
        int pages, releases, walks, gates;
        long pending, live;
        boolean checking;

        Probe(boolean hybrid, int allowed) {
            this.hybrid = hybrid;
            this.allowed = allowed;
        }

        @Override public boolean hybrid() { return hybrid; }
        @Override public double height(int x, int z) { return ExactProfileAssemblyTest.raw(x, z); }
        @Override public void request(int x, int z) {}
        @Override public void prepare() {}
        @Override public void stage(String name) { stages.add(name); }
        @Override public boolean reserve(long bytes) { return ++pages <= allowed; }
        @Override public void releaseReplay() { releases++; }
        @Override public void replayWalk() { walks++; }
        @Override public boolean batchProfiles() { return allowed == 0; }

        @Override public void reserveRequired(String part, long bytes) {
            if (part.startsWith("profile-")) pending += bytes;
        }

        @Override public void allocated(String part, long bytes) {
            if (!part.startsWith("profile-")) return;
            assertTrue(pending >= bytes);
            pending -= bytes;
            live += bytes;
            if (part.equals("profile-contacts")) {
                checking = true;
                gates++;
            }
        }

        @Override public void retire(String part, long bytes) {
            if (part.startsWith("profile-")) live -= bytes;
            if (part.equals("profile-contacts")) checking = false;
        }

        void drained() {
            assertFalse(checking);
            assertEquals(0, pending);
            assertEquals(0, live);
        }
    }
}
