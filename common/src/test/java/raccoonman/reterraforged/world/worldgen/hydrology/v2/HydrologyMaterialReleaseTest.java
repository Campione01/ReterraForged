package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

@NativeEvolutionFixture
class HydrologyMaterialReleaseTest {
    @Test
    void cancellationAtNetworkOrBeltReturnsAllMaterialBeforePublication() {
        for (String stage : new String[]{"network", "belt planing"}) {
            var owner = new Owner(stage);
            assertSame(owner.cancel, assertThrows(CancellationException.class, () -> HydrologySolver.solveForPublication(input(owner))));
            assertEquals(0, owner.cancel.getSuppressed().length);
            owner.assertEmpty();
        }
    }

    @Test
    void failedStackRetirementKeepsTheCancellationAndDrainsProjectionAndReceipt() {
        var owner = new Owner("network");
        owner.stackFailure = new IllegalStateException("stack retirement");
        assertSame(owner.cancel, assertThrows(CancellationException.class, () -> HydrologySolver.solveForPublication(input(owner))));
        assertArrayEquals(new Throwable[]{owner.stackFailure}, owner.cancel.getSuppressed());
        owner.assertEmpty();
    }

    @Test
    void aSuccessfulMaterialHandoffLeavesTheFinalReleaseToTheCaller() {
        var owner = new Owner("");
        var solved = HydrologySolver.solveForPreparation(input(owner)).solve;
        owner.assertLive();
        solved.releaseMaterial();
        owner.assertEmpty();
    }

    private static final class Owner implements SolveControl, ErosionSolver.MaterialLease {
        final CancellationException cancel;
        IllegalStateException stackFailure;
        boolean cancelling;
        long stack, material;

        Owner(String stage) { cancel = new CancellationException(stage); }
        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {
            if (fraction == 0 && stage.equals(cancel.getMessage())) {
                assertLive();
                cancelling = true;
                throw cancel;
            }
        }
        @Override public FlowRouting.Lease stackLease() {
            return new FlowRouting.Lease() {
                @Override public void allocated(long bytes) { stack += bytes; }
                @Override public void retire(long bytes) {
                    stack -= bytes;
                    assertTrue(stack >= 0);
                    if (cancelling && stackFailure != null) throw stackFailure;
                }
            };
        }
        @Override public int donorBound(int nodes) { return 1; }
        @Override public void allocated(long bytes) { material += bytes; }
        @Override public void retire(long bytes) {
            material -= bytes;
            assertTrue(material >= 0);
        }
        void assertLive() {
            assertTrue(stack > 0);
            assertEquals(AdaptiveMaterialRouting.projectionBytes(69 * 9, 1) + AdaptiveMaterialRouting.sedimentBytes(1), material);
        }
        void assertEmpty() {
            assertEquals(0, stack);
            assertEquals(0, material);
        }
    }

    // One owned interface on the eastward slope projects onto the coarse lattice at x=32.
    private static HydrologyInput input(Owner owner) {
        var strip = new Source() {
            @Override public Coverage coverage(Bounds box) {
                long sea = (long) Math.max(0, box.x1() - Math.max(64, box.x0())) * (box.z1() - box.z0());
                return new Coverage(box.area() - sea, sea, 0, 0);
            }
            @Override public boolean needsRefinement(Bounds box, int spacing, Coverage coverage) { return spacing > 4; }
            @Override public Site exactSample(int x, int z) {
                if (x >= 64) return new Site(x, z, new Sample(0, 0), Kind.SEA, Round6Contracts.Terminal.SEA, 1);
                return new Site(x, z, new Sample(64 - x, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
            }
            @Override public Crossing crossing(Leaf from, Leaf to) {
                int x = to.bounds().x0();
                return x < from.bounds().x0() ? null : new Crossing(x - 1, 4, x, 4, 0, true);
            }
        };
        var domain = new Domain(new Bounds(0, 4, 68, 8), new Profile(128, 32, 4), strip, 128);
        var adaptive = new AdaptiveEpochInput("lease", domain, (state, topology) -> leaf -> leaf.site().base(), null, 16);
        var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").set("beltPlaneMax", "1")
            .set("strength", "0").set("diffusion", "0").set("sediment", "false").set("alluviumMax", "0")
            .set("captureBudget", "0").set("hillslopeRhoMax", "0").build();
        float[] base = new float[69 * 9], driver = new float[base.length];
        byte[] kind = new byte[base.length], owned = new byte[base.length];
        Arrays.fill(driver, 1f);
        for (int z = 1; z < 8; z++) {
            for (int x = 1; x < 68; x++) {
                int node = z * 69 + x;
                base[node] = 69 - x;
                kind[node] = HydrologyInput.LAND;
                owned[node] = 1;
            }
        }
        return new HydrologyInput(0, 0, 1, 69, 9, 0, base, kind, owned, driver, driver, parameters,
            new ChannelNetwork.Parameters(), new ReadParameters(), owner).withAdaptiveEpoch(adaptive);
    }
}
