package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@NativeEvolutionFixture
public class ProposalRenewalTest {
    @Test
    void retryTransfersTheSameBackedGraphWithOnlyItsOwnMaterialCredit() {
        record Credit(long graph, long resident, long material) {}
        var credits = new ArrayList<Credit>();
        var strip = new BackedRows();
        var input = strip.adaptive((total, resident, material, allocation, increment, index) -> {
            if (allocation == AdaptiveDrainage.Allocation.RESUME) credits.add(new Credit(total, resident, material));
        }, (state, topology) -> {});
        var key = new Round6Contracts.EpochKey(input.domainKey(), 15, 0);
        var retry = new ErosionSolver.RetryGraph();
        var first = retry.acquire(input.domain(), new AdaptiveBootstrapProgress(SolveControl.NONE), 123, true);
        var geometry = credits.getFirst();
        String fingerprint = first.solveBase(key).fingerprint(SolveControl.NONE);
        credits.clear();
        var resumed = retry.acquire(input.domain(), new AdaptiveBootstrapProgress(SolveControl.NONE), 456, false);
        assertSame(first, resumed);
        assertEquals(List.of(new Credit(geometry.graph(), geometry.resident(), 456)), credits);
        assertEquals(fingerprint, resumed.solveBase(key).fingerprint(SolveControl.NONE));
        assertEquals(1, strip.opened);
        assertEquals(1, strip.ready);
        strip.release();
        var independent = new ErosionSolver.RetryGraph().acquire(input.domain(), new AdaptiveBootstrapProgress(SolveControl.NONE), 123, true);
        assertNotSame(first, independent);
        assertEquals(2, strip.opened);
        assertEquals(2, strip.ready);
        strip.release();
    }

    /** Every row descends west. The complete D8 contacts fund both projections of
     * the two backed pages, so each solve can use the previous-route window. */
    public static class BackedRows implements AdaptiveDrainage.Source {
        private AdaptiveIncidenceIndexTest.PackedStore store;
        public int opened, ready;

        public AdaptiveEpochInput adaptive(AdaptiveDrainage.StagedAdmission budget,
                                           BiConsumer<ErosionState, Round6Contracts.Topology> bound) {
            var domain = new AdaptiveDrainage.Domain(new AdaptiveDrainage.Bounds(0, 0, 65, 65),
                new AdaptiveDrainage.Profile(128, 32, 4), this, 4600, budget);
            return new AdaptiveEpochInput("backed", domain, (state, topology) -> {
                assertTrue(backed());
                bound.accept(state, topology);
                return leaf -> leaf.site().base();
            }, null, 16, null, ProposalRenewalTest::verifyPackedColumn);
        }

        public boolean backed() { return store != null; }

        public void release() {
            assertNotNull(store);
            store = null;
        }

        int backedPages() { return 2; }

        @Override public AdaptiveArcStorage.Packed arcStorage(int leaves, int pageSize) {
            assertNull(store, "attempted to reopen the original lease");
            opened++;
            return store = new AdaptiveIncidenceIndexTest.PackedStore(backedPages() * pageSize);
        }

        @Override public void graphReady(AdaptiveDrainage.GraphSize size) {
            assertEquals(65 * 65, size.active());
            assertEquals(backedPages(), size.backedPages());
            assertTrue(store.reads >= 4);
            ready++;
        }

        @Override public AdaptiveDrainage.Coverage coverage(AdaptiveDrainage.Bounds box) {
            int sea = box.x0() == 0 ? box.z1() - box.z0() : 0;
            return new AdaptiveDrainage.Coverage(box.area() - sea, sea, 0, 0);
        }

        @Override public AdaptiveDrainage.Site exactSample(int x, int z) {
            if (x == 0) return new AdaptiveDrainage.Site(x, z, new AdaptiveDrainage.Sample(0, 0),
                AdaptiveDrainage.Kind.SEA, Round6Contracts.Terminal.SEA, 0);
            return new AdaptiveDrainage.Site(x, z, new AdaptiveDrainage.Sample(x, 1),
                AdaptiveDrainage.Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
        }

        @Override public AdaptiveDrainage.Site leafSite(AdaptiveDrainage.Bounds box, AdaptiveDrainage.Coverage area) {
            return box.area() == 1 ? exactSample(box.x0(), box.z0()) : null;
        }

        @Override public boolean allowsBlockFallback(AdaptiveDrainage.Bounds box, AdaptiveDrainage.Coverage area) {
            return true;
        }

        @Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf from, AdaptiveDrainage.Leaf to) {
            return new AdaptiveDrainage.Crossing(from.site().x(), from.site().z(), to.site().x(), to.site().z(), 0, true);
        }
    }

    /** Seven pages give the packed read window four pages of capacity. Refuse the second
     * optional flood projection, leaving six pages whose readers must revisit the store. */
    public static final class PartialRows extends BackedRows {
        private final RuntimeException shortage = new IllegalStateException("second flood page");
        private int fullReads, tailReads;
        private boolean declined;

        @Override int backedPages() { return 7; }
        public int tailReads() { return tailReads; }

        public AdaptiveEpochInput adaptive() {
            return adaptive((total, resident, material, allocation, increment, index) -> {
                if (allocation == AdaptiveDrainage.Allocation.OPTIONAL && fullReads == 1 && !declined) throw shortage;
            }, (state, topology) -> {});
        }

        @Override public AdaptiveArcStorage.Packed arcStorage(int leaves, int pageSize) {
            var store = super.arcStorage(leaves, pageSize);
            int generation = opened;
            return new AdaptiveArcStorage.Packed() {
                @Override public long workspaceBytes() { return store.workspaceBytes(); }
                @Override public int readBlockEdges() { return store.readBlockEdges(); }
                @Override public boolean append(int first, int[] other, int[] geometry, float[] elevation) {
                    return store.append(first, other, geometry, elevation);
                }
                @Override public void read(int first, int[] other, int[] geometry, float[] elevation) {
                    throw new AssertionError("expected packed reads");
                }
                @Override public void readPacked(int first, int count, byte[] destination) {
                    if (!backed() || opened != generation) throw new AssertionError("read from retired arc pages");
                    store.readPacked(first, count, destination);
                    if (count == pageSize) {
                        assertEquals(0, first);
                        fullReads++;
                    } else if (ready != 0 && first >= pageSize) {
                        tailReads++;
                    }
                }
                @Override public boolean projectionShortage(RuntimeException failure) {
                    if (failure != shortage) return false;
                    declined = true;
                    return true;
                }
            };
        }

        @Override public void graphReady(AdaptiveDrainage.GraphSize size) {
            super.graphReady(size);
            assertEquals(1, fullReads);
            assertTrue(declined, "the first page must fit before the second projection is declined");
        }
    }

    @Test
    void secondProposalRefusesBeforeAllocatingItsFirstCorridorBackup() {
        var refusal = new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.NODE_LIMIT, "no room for the second proposal");
        class Probe implements SolveControl, AdaptiveDrainage.StagedAdmission {
            ErosionState state;
            long validation = -1;
            int committed;

            @Override public boolean cancelled() { return false; }

            @Override public void progress(String stage, double fraction) {
                if (!stage.equals("erosion") || fraction == 0) return;
                assertEquals(1, ++committed);
                assertTrue(validation > 0);
                assertNull(state.corridor);
                // A newly committed capture needs its first savedCorridor on the next begin().
                state.corridor = new byte[state.lattice.size];
                state.corridor[state.lattice.size / 2] = 1;
            }

            @Override public void admitStage(long graph, long resident, long material,
                                             AdaptiveDrainage.Allocation allocation, long increment, AdaptiveDrainage.IndexCost index) {
                if (allocation != AdaptiveDrainage.Allocation.RESUME) return;
                if (increment != Long.MAX_VALUE) {
                    assertEquals(0, committed);
                    validation = material;
                } else if (committed == 1) {
                    assertEquals(validation + state.corridor.length, material, "only the committed corridor is live");
                    throw refusal;
                }
            }
        }
        var probe = new Probe();
        var in = input(probe).withAdaptiveEpoch(adaptive(probe, (state, topology) -> {
            assertTrue(topology.key().epoch() <= 1);
            probe.state = state;
        }));
        assertSame(refusal, assertThrows(AdaptiveDrainage.Refusal.class, () -> HydrologySolver.solveForPreparation(in)));
        assertEquals(1, probe.committed);
    }

    /** One active node and one fixed land band on a small ordinary frame. */
    public static HydrologyInput input(SolveControl control) {
        int n = 9 * 9;
        float[] ground = new float[n], driver = new float[n];
        byte[] kinds = new byte[n], owned = new byte[n];
        Arrays.fill(driver, 1f);
        ground[n / 2] = 1f;
        kinds[n / 2] = HydrologyInput.LAND;
        owned[n / 2] = 1;
        kinds[0] = HydrologyInput.UNOWNED_LAND;
        var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("strength", "0").set("diffusion", "0").set("sediment", "true").set("alluviumMax", "0")
            .set("seaDepositShare", "0").set("captureBudget", "0").set("hillslopeRhoMax", "0").build();
        return new HydrologyInput(0, 0, 8, 9, 9, 0, ground, kinds, owned, driver, driver, parameters,
            new ChannelNetwork.Parameters(), new ReadParameters(), control, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
    }

    public static AdaptiveEpochInput adaptive(AdaptiveDrainage.StagedAdmission budget,
                                              BiConsumer<ErosionState, Round6Contracts.Topology> bound) {
        var source = new AdaptiveDrainage.Source() {
            @Override public AdaptiveDrainage.Coverage coverage(AdaptiveDrainage.Bounds box) {
                return new AdaptiveDrainage.Coverage(0, box.area(), 0, 0);
            }
            @Override public AdaptiveDrainage.Site exactSample(int x, int z) {
                return new AdaptiveDrainage.Site(x, z, new AdaptiveDrainage.Sample(0, 0), AdaptiveDrainage.Kind.SEA,
                    Round6Contracts.Terminal.SEA, 0);
            }
            @Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf from, AdaptiveDrainage.Leaf to) {
                return null;
            }
        };
        var domain = new AdaptiveDrainage.Domain(new AdaptiveDrainage.Bounds(0, 0, 65, 65),
            new AdaptiveDrainage.Profile(256, 64, 8), source, 8, budget);
        return new AdaptiveEpochInput("renewal", domain, (state, topology) -> {
            bound.accept(state, topology);
            return leaf -> leaf.site().base();
        }, null, 16, null, ProposalRenewalTest::verifyPackedColumn);
    }

    private static BlockFacts verifyPackedColumn(StoredForm packed, ErosionState state, SolveControl control) {
        if (state.q4Placement != null) {
            // Inject one paid site after the real solve has packed its first candidate.
            var inlet = new Q4PlacementGate.Column(31, 32);
            var paid = new Q4PlacementGate.Column(32, 32);
            var wet = new Q4PlacementGate.Column(33, 32);
            var outlet = new Q4PlacementGate.Column(34, 32);
            var site = new Q4PlacementGate.Admission(1, 1, inlet, paid, wet, outlet, state.lattice.spacing,
                1, 1, 21, 1, 0, 0, Set.of(paid), null, Set.of(wet), Map.of(), Set.of(inlet, paid), 1);
            Q4LakePlacement.verifyFinal(state.q4Placement, List.of(site), new FluvialReader(packed), control);
            fail("the missing paid column must refuse the packed candidate");
        }
        return BlockFacts.EMPTY;
    }
}
