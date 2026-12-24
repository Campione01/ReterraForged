package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.function.BiPredicate;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

class UncoveredLandAuditTest {
    private static final PreparationLattice SMALL = new PreparationLattice(-32, -32, 16, 5, 5, true);
    private static final CanonicalLandmassResolver.Limits LIMITS = CanonicalLandmassResolver.Limits.PRODUCTION;

    @Test
    void closedIndependentAreaAboveRetired65536ThresholdIsReportedNotStopped() {
        var terrain = terrain((x, z) -> x == 0 && z == 0 || x == 784 && z >= 16 && z <= 300 * 16);
        var result = measure(terrain, SMALL);
        assertTrue(result.observationCompleted());
        assertFalse(result.coverageViolation());
        assertEquals(16, result.spacing());
        assertEquals(0, result.unownedComponentCount());
        assertEquals(1, result.fineOnlyLandmassCount());
        assertEquals(76_800, result.fineOnlyAreaBlocksSquared());
        assertFalse(result.components().getFirst().ownedByAuditedLandmass());
        assertEquals(new HydrologyBounds(784, 16, 784, 4800), result.components().getFirst().bounds());
        assertTrue(result.components().getFirst().bounds().maxZ() > result.observationBounds().maxZ());
    }

    @Test
    void fullClosuresOnEitherSideOfTheRetired400000ThresholdAreCountedOnce() {
        var terrain = terrain((x, z) -> x == 0 && z == 0
            || x == 784 && z >= 16 && z <= 1562 * 16
            || x == 816 && z >= 16 && z <= 1563 * 16);
        var lattice = new PreparationLattice(-32, -32, 16, 6, 5, true);
        var result = measure(terrain, lattice);
        assertTrue(result.observationCompleted());
        assertFalse(result.coverageViolation());
        assertEquals(0, result.unownedComponentCount());
        assertEquals(2, result.fineOnlyLandmassCount());
        assertEquals(java.util.List.of(399_872L, 400_128L), result.fineOnlyAreasBlocksSquared());
        var ids = result.components().stream().map(UncoveredLandAudit.Component::fineOnlyId).toList();
        ids.forEach(id -> assertNotNull(id));
        assertEquals(2L, ids.stream().distinct().count());
    }

    @Test
    void independentIsletCrossing768UsesItsOwnFinalLatticeForCoverage() {
        var terrain = terrain((x, z) -> x == 0 && z == 0 || z == 16 && x >= 752 && x <= 800);
        var coarse = measure(terrain, SMALL);
        assertTrue(coarse.observationCompleted());
        assertFalse(coarse.coverageViolation());
        assertFalse(coarse.components().getFirst().ownedByAuditedLandmass());
        var owner = descriptor(terrain, 752, 16);
        var narrow = UncoveredLandAudit.measure(owner, SMALL, terrain, () -> false, LIMITS);
        assertTrue(narrow.coverageViolation());
        assertFalse(narrow.observationCompleted());
        assertEquals(4, narrow.observedOwnedOutsideFinalNodes());
        assertEquals(FineLandComponents.Disposition.FINE_ONLY, narrow.components().getFirst().disposition());
        assertTrue(narrow.components().getFirst().ownedByAuditedLandmass());
        var finalLattice = new PreparationLattice(0, 0, 16, 51, 3, true);
        var complete = UncoveredLandAudit.measure(owner, finalLattice, terrain, () -> false, LIMITS);
        assertTrue(complete.observationCompleted());
        assertFalse(complete.coverageViolation());
        assertEquals(1024, complete.components().getFirst().areaBlocksSquared());
        assertEquals(new HydrologyBounds(0, 0, 800, 32), complete.latticeBounds());
    }

    @Test
    void connectedOwnedLandOutsideFinalBoxRemainsAHardCoverageWitness() {
        var terrain = terrain((x, z) -> z == 0 && x >= 0 && x <= 64);
        var result = measure(terrain, SMALL);
        assertEquals(UncoveredLandAudit.Status.PARTIAL_OWNED_OUTSIDE_FINAL_LATTICE, result.status());
        assertTrue(result.coverageViolation());
        assertEquals(1, result.observedOwnedOutsideFinalNodes());
        assertEquals("COARSE_CONNECTED", result.outsideWitnesses().getFirst().ownership());
    }

    @Test
    void diagonalIsletsRemainSeparateAndUnseededComponentsStayOutsideTheClaim() {
        var terrain = terrain((x, z) -> x == 0 && z == 0 || x == -784 && z == -16 || x == -800 && z == -32 || x == 1600 && z == 16);
        var result = measure(terrain, SMALL);
        assertTrue(result.observationCompleted());
        assertEquals(0, result.unownedComponentCount());
        assertEquals(2, result.fineOnlyLandmassCount());
        assertEquals(512, result.fineOnlyAreaBlocksSquared());
        assertEquals(java.util.List.of(256L, 256L), result.fineOnlyAreasBlocksSquared());
        assertEquals(2L, result.components().stream().map(UncoveredLandAudit.Component::fineOnlyId).distinct().count());
    }

    @Test
    void limitAfterTheAreaThresholdIsPartialNotAFakeFineOnlyClosure() {
        var terrain = terrain((x, z) -> x == 0 && z == 0 || x == 784 && z >= 16 && z <= 2001 * 16);
        var result = UncoveredLandAudit.measure(descriptor(terrain, 0, 0), SMALL, terrain, () -> false,
            new CanonicalLandmassResolver.Limits(100_000, 25_600));
        assertEquals(UncoveredLandAudit.Status.PARTIAL_DISCOVERY_LIMIT, result.status());
        assertFalse(result.observationCompleted());
        assertFalse(result.coverageViolation());
        assertEquals(0, result.fineOnlyLandmassCount());
        assertEquals(0, result.unownedComponentCount());
        assertEquals(CanonicalLandmassResolver.IncompleteReason.EXTENT, result.incomplete().reason());
        assertTrue(result.classifiedSeedNodes() < result.windowSeedNodes());
    }

    @Test
    void fineOnlyOwnerMustCoverItsWholeClosedComponent() {
        var terrain = terrain((x, z) -> x == 0 && z == 0 || x == 784 && z >= 16 && z <= 1563 * 16);
        var owner = descriptor(terrain, 784, 16);
        var narrow = new PreparationLattice(768, 0, 16, 3, 50, true);
        var missing = UncoveredLandAudit.measure(owner, narrow, terrain, () -> false, LIMITS);
        assertTrue(missing.coverageViolation());
        assertEquals(1, missing.fineOnlyLandmassCount());
        assertTrue(missing.components().getFirst().ownedByAuditedLandmass());
        var full = new PreparationLattice(768, 0, 16, 3, 1565, true);
        var covered = UncoveredLandAudit.measure(owner, full, terrain, () -> false, LIMITS);
        assertTrue(covered.observationCompleted());
        assertFalse(covered.coverageViolation());
        assertEquals(400_128, covered.fineOnlyAreaBlocksSquared());
    }

    @Test
    void cancellationIsNotAnAcceptedZeroObservation() {
        var terrain = terrain((x, z) -> x == 0 && z == 0);
        assertThrows(CancellationException.class, () -> UncoveredLandAudit.measure(descriptor(terrain, 0, 0), SMALL, terrain, () -> true, LIMITS));
    }

    private static UncoveredLandAudit.Result measure(TerrainSurfaceSampler terrain, PreparationLattice lattice) {
        return UncoveredLandAudit.measure(descriptor(terrain, 0, 0), lattice, terrain, () -> false, LIMITS);
    }
    private static HydrologyDomainDescriptor descriptor(TerrainSurfaceSampler terrain, int x, int z) {
        return new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(42,
            new IslandDomainFingerprint("1".repeat(64)), x, z, terrain)).orElseThrow();
    }
    private static TerrainSurfaceSampler terrain(BiPredicate<Integer, Integer> land) {
        return (x, z, sample) -> {
            boolean dry = land.test(x, z);
            sample.set(dry ? 1f : 0f, dry ? .75f : .25f, .25f, .5f, 0, 0);
        };
    }
}
