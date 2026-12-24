package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Map;

import org.junit.jupiter.api.Test;

class HydrologyPartitionBoundaryTest {
    private static final int WIDTH = 25;
    private static final int HEIGHT = 17;
    private static final int DIVIDE = 12;
    private static final int SPACING = 8;
    private static final double SEA = 63.0;

    @Test
    void foreignDivideRetainsOwnedCatchmentAndUsesGeographicArea() {
        HydrologyInput input = slope(false, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, false);
        byte[] kinds = input.nodeKind.clone();
        byte[] owned = input.owned.clone();
        float[] base = input.baseElevation.clone();
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);

        assertFalse(result.result.empty);
        assertEquals(0, result.result.excludedNodes);
        assertEquals(0, result.partition.ownedLandExcludedNodes());
        assertTrue(result.partition.activeOwnedLandDrainingToForeignNodes() > 0);
        assertTrue(result.partition.frozenOwnedLandNodes() > 0);
        assertTrue(result.partition.foreignEndingChannels().isEmpty());
        int draining = 0;
        int frozen = 0;
        for (int i = 0; i < input.nodeKind.length; i++) {
            if (input.nodeKind[i] == HydrologyInput.FOREIGN_LAND || result.foreignFrozen.get(i)) {
                assertFalse(result.state.active(i));
                assertFalse(result.state.wall(i));
                assertEquals(-1, result.solve.routing.receiver[i]);
                assertEquals(input.baseElevation[i], result.state.z[i]);
                assertEquals(0, storedDz(result.result, i % WIDTH, i / WIDTH));
            }
            if (input.nodeKind[i] != HydrologyInput.LAND || input.owned[i] == 0) continue;
            assertEquals(HydrologyInput.LAND, result.kinds[i]);
            assertTrue((storedFlags(result.result, i % WIDTH, i / WIDTH) & StoredForm.OWNED) != 0);
            if (result.foreignFrozen.get(i)) frozen++;
            if (!result.state.active(i)) continue;
            int end = i;
            while (result.solve.routing.receiver[end] >= 0) end = result.solve.routing.receiver[end];
            if (input.nodeKind[end] == HydrologyInput.FOREIGN_LAND || result.foreignFrozen.get(end)) draining++;
        }
        assertEquals(draining, result.partition.activeOwnedLandDrainingToForeignNodes());
        assertEquals(frozen, result.partition.frozenOwnedLandNodes());
        assertEquals(draining * SPACING * SPACING, result.partition.activeOwnedLandDrainingToForeignArea());
        assertEquals(frozen * SPACING * SPACING, result.partition.frozenOwnedLandArea());
        assertEquals((draining + frozen) * SPACING * SPACING, result.partition.ownedLandDrainingToForeignArea());
        assertTrue(result.result.statistics.get("12_partition") instanceof Map<?, ?>);
        assertArrayEquals(kinds, input.nodeKind);
        assertArrayEquals(owned, input.owned);
        assertArrayEquals(base, input.baseElevation);
    }

    @Test
    void foreignOutletSolveIsBitIdenticalAcrossWorkerCounts() {
        HydrologySolver.Detailed one = HydrologySolver.solveDetailed(slope(false, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, false), false);
        HydrologySolver.Detailed four = HydrologySolver.solveDetailed(slope(false, 4, 1.0e12, HydrologyInput.FOREIGN_LAND, false), false);
        assertEquals(one.result.contentHash, four.result.contentHash);
        assertArrayEquals(one.state.z, four.state.z);
        assertArrayEquals(one.solve.routing.receiver, four.solve.routing.receiver);
        assertEquals(one.partition, four.partition);
    }

    @Test
    void seaOwnershipDoesNotChangeOutletsOrRouting() {
        HydrologySolver.Detailed unowned = HydrologySolver.solveDetailed(slope(false, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, false), false);
        HydrologySolver.Detailed owned = HydrologySolver.solveDetailed(slope(false, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, true), false);
        assertArrayEquals(unowned.state.z, owned.state.z);
        assertArrayEquals(unowned.solve.routing.receiver, owned.solve.routing.receiver);
        assertArrayEquals(unowned.solve.routing.area, owned.solve.routing.area);
        assertEquals(unowned.partition, owned.partition);
        for (int i = 0; i < unowned.kinds.length; i++) {
            if (unowned.kinds[i] != HydrologyInput.OCEAN) continue;
            assertEquals((float) SEA, unowned.state.z[i]);
            assertEquals(-1, unowned.solve.routing.receiver[i]);
        }
    }

    @Test
    void legacyOutsideStillExcludesCutDrainage() {
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(slope(false, 1, 1.0e12, HydrologyInput.OUTSIDE, false), false);
        assertTrue(result.result.excludedNodes > 0);
        assertNull(result.partition);
        assertNull(result.foreignFrozen);
        assertFalse(result.result.statistics.containsKey("12_partition"));
        assertTrue(result.result.empty);
        assertNull(result.state);
        for (int i = 0; i < result.kinds.length; i++) {
            assertTrue(result.kinds[i] != HydrologyInput.LAND || result.frozen.get(i));
        }
    }

    @Test
    void bothStoredReadersMeetAtTheActualOwnershipBoundary() {
        HydrologyInput westInput = slope(false, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, false);
        HydrologySolver.Detailed west = HydrologySolver.solveDetailed(westInput, false);
        HydrologySolver.Detailed east = HydrologySolver.solveDetailed(slope(true, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, false), false);
        FluvialReader westReader = west.result.reader();
        FluvialReader eastReader = east.result.reader();
        assertTrue(west.partition.foreignEndingChannels().isEmpty());
        assertTrue(east.partition.foreignEndingChannels().isEmpty());
        boolean eroded = false;
        for (int i = 0; i < west.kinds.length; i++) {
            if (west.state.active(i) && west.state.z[i] < westInput.baseElevation[i]) eroded = true;
        }
        assertTrue(eroded, "the seam must be checked beside an actual nonzero correction");
        BlockSample a = new BlockSample();
        BlockSample b = new BlockSample();
        // The two frozen rows cover the spline support at the nearest-node ownership boundary.
        for (int z = 3; z < HEIGHT - 3; z++) {
            for (int offset : new int[] {-3, -1, 0, 1, 3}) {
                int x = DIVIDE * SPACING - SPACING / 2 + offset;
                int zz = z * SPACING + SPACING / 4;
                double base = height(x / (double) SPACING, zz / (double) SPACING);
                westReader.sample(x, zz, base, a);
                eastReader.sample(x, zz, base, b);
                assertTrue(a.owned != b.owned, "each boundary sample has exactly one owner");
                assertEquals(base, a.height, 0.0);
                assertEquals(base, b.height, 0.0);
                assertEquals(a.height, b.height, 0.0);
            }
        }
    }

    @Test
    void entirelyFrozenOwnedPatchStillProducesOwnedTiles() {
        int width = 9;
        int height = 9;
        float[] base = new float[width * height];
        Arrays.fill(base, 40f);
        byte[] kinds = new byte[base.length];
        byte[] owned = new byte[base.length];
        for (int z = 3; z <= 5; z++) {
            for (int x = 3; x <= 5; x++) {
                kinds[z * width + x] = HydrologyInput.FOREIGN_LAND;
                base[z * width + x] = 20f;
            }
        }
        int center = 4 * width + 4;
        kinds[center] = HydrologyInput.LAND;
        owned[center] = 1;
        base[center] = 100f;
        var request = input(base, kinds, owned, width, height, 1, 1.0e12);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(request, false);
        assertFalse(result.result.empty);
        assertTrue(result.result.stored.presentTiles() > 0);
        assertEquals(0, result.state.activeCount);
        assertNull(result.solve);
        assertNull(result.network);
        try (var fixture = new raccoonman.reterraforged.world.worldgen.hydrology.preparation.GraphAdmissionFixture()) {
            var plan = raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.planForPreparation(
                request, result.state, null, null, (x, z) -> org.junit.jupiter.api.Assertions.fail("frozen island has no route"), fixture.rillGrants(base.length));
            assertTrue(plan.plan().isEmpty());
        }
        assertEquals(0, result.partition.ownedLandExcludedNodes());
        assertEquals(0, result.partition.activeOwnedLandDrainingToForeignNodes());
        assertEquals(1, result.partition.frozenOwnedLandNodes());
        assertEquals(SPACING * SPACING, result.partition.frozenOwnedLandArea());
        assertEquals(20f, result.state.z[center - 1]);
        assertFalse(result.state.wall(center - 1));
        assertTrue((storedFlags(result.result, 4, 4) & StoredForm.OWNED) != 0);
        BlockSample sample = new BlockSample();
        result.result.reader().sample(4 * SPACING, 4 * SPACING, 100.0, sample);
        assertTrue(sample.owned);
        assertEquals(100.0, sample.height, 0.0);
    }

    @Test
    void lowThresholdReportsForeignEndingDrawnReachesWithoutSuppressingThem() {
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(slope(false, 1, SPACING * SPACING, HydrologyInput.FOREIGN_LAND, false), false);
        assertFalse(result.partition.foreignEndingChannels().isEmpty());
        assertTrue(result.result.stored.vectors.streamCount > 0);
        for (HydrologySolver.ForeignEndingChannel channel : result.partition.foreignEndingChannels()) {
            ChannelNetwork.Reach reach = result.network.reaches.get(channel.reach());
            assertEquals(reach.endNode, channel.outletNode());
            assertEquals(reach.nodes[reach.nodes.length - 1], channel.upstreamNode());
            assertEquals(result.solve.routing.area[channel.upstreamNode()], channel.drainageArea(), 0.0);
            assertEquals((channel.outletNode() % WIDTH) * SPACING, channel.outletX(), 0.0);
            assertEquals((channel.outletNode() / WIDTH) * SPACING, channel.outletZ(), 0.0);
            assertTrue(result.foreignFrozen.get(channel.outletNode()), "the owned fixed band intercepts the foreign outlet");
            assertEquals(HydrologyInput.LAND, result.kinds[channel.outletNode()]);
        }
        Map<?, ?> diagnostics = (Map<?, ?>) result.result.statistics.get("12_partition");
        assertEquals(result.partition.foreignEndingChannels().size(), diagnostics.get("foreignEndingChannelCount"));
    }

    @Test
    void foreignLandCannotBeInputOwned() {
        HydrologyInput source = slope(false, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, false);
        byte[] owned = source.owned.clone();
        owned[8 * WIDTH + DIVIDE] = 1;
        assertThrows(IllegalArgumentException.class, () -> input(source.baseElevation, source.nodeKind, owned, WIDTH, HEIGHT, 1, 1.0e12));
    }

    @Test
    void existingConstructorsStillDefaultToLegacyCut() {
        HydrologyInput implicit = edgeSlope(9, 9, 1, 1.0e12, false, false);
        HydrologyInput factoryOverload = new HydrologyInput(implicit.originX, implicit.originZ, implicit.spacing, implicit.width,
            implicit.height, implicit.seaLevel, implicit.baseElevation, implicit.nodeKind, implicit.owned, implicit.erodibility,
            implicit.rain, implicit.erosion, implicit.network, implicit.read, implicit.control, null);
        assertEquals(HydrologyInput.BoundaryMode.LEGACY_CUT, implicit.boundaryMode);
        assertEquals(HydrologyInput.BoundaryMode.LEGACY_CUT, factoryOverload.boundaryMode);
        HydrologySolver.Detailed original = HydrologySolver.solveDetailed(implicit, false);
        HydrologySolver.Detailed explicit = HydrologySolver.solveDetailed(mode(implicit, HydrologyInput.BoundaryMode.LEGACY_CUT), false);
        assertTrue(original.result.empty);
        assertEquals(original.result.contentHash, explicit.result.contentHash);
        assertEquals(original.result.contentHash, HydrologySolver.solve(factoryOverload).contentHash);
        assertNull(original.edgeFrozen);
        assertNull(original.partition);
    }

    @Test
    void ownedDividePreservesBorderLandWithoutAnyForeignNodes() {
        HydrologyInput source = edgeSlope(17, 13, 1, 1.0e12, false, false);
        byte[] originalKinds = source.nodeKind.clone();
        byte[] originalOwned = source.owned.clone();
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(mode(source, HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        assertFalse(result.result.empty);
        // This direct solver input has neither an adaptive epoch nor climate runoff.
        assertEquals(StoredForm.LEGACY_VERSION, result.result.stored.header.version);
        assertEquals(0, result.result.excludedNodes);
        assertEquals(0, result.partition.ownedLandExcludedNodes());
        assertEquals(0, result.partition.foreignLandNodes());
        assertEquals(0, result.partition.frozenOwnedLandNodes());
        assertEquals(0, result.partition.ownedLandDrainingToForeignAndEdgeNodes());
        assertTrue(result.partition.activeOwnedLandDrainingToEdgeNodes() > 0);
        int frozen = 0;
        for (int i = 0; i < source.nodeKind.length; i++) {
            int x = i % source.width, z = i / source.width;
            boolean edgeBand = x <= HydrologySolver.FROZEN_BAND || z <= HydrologySolver.FROZEN_BAND
                || x >= source.width - 1 - HydrologySolver.FROZEN_BAND || z >= source.height - 1 - HydrologySolver.FROZEN_BAND;
            assertEquals(edgeBand, result.edgeFrozen.get(i));
            assertEquals(HydrologyInput.LAND, result.kinds[i]);
            assertTrue((storedFlags(result.result, x, z) & StoredForm.OWNED) != 0);
            if (!edgeBand) continue;
            frozen++;
            assertFalse(result.state.active(i));
            assertFalse(result.state.wall(i));
            assertEquals(source.baseElevation[i], result.state.z[i]);
            assertEquals(-1, result.solve.routing.receiver[i]);
            assertEquals(0, storedDz(result.result, x, z));
        }
        assertEquals(frozen, result.partition.edgeFrozenOwnedLandNodes());
        assertEquals(source.nodeKind.length, result.partition.ownedLandDrainingToEdgeNodes());
        assertEquals(source.nodeKind.length * source.spacing * source.spacing, result.partition.ownedLandDrainingToEdgeArea());
        assertArrayEquals(originalKinds, source.nodeKind);
        assertArrayEquals(originalOwned, source.owned);
    }

    @Test
    void ownedDivideEdgeRoutingIsBitIdenticalAcrossWorkers() {
        HydrologySolver.Detailed one = HydrologySolver.solveDetailed(mode(edgeSlope(17, 13, 1, 1.0e12, false, false),
            HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        HydrologySolver.Detailed four = HydrologySolver.solveDetailed(mode(edgeSlope(17, 13, 4, 1.0e12, false, false),
            HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        assertEquals(one.result.contentHash, four.result.contentHash);
        assertArrayEquals(one.solve.routing.receiver, four.solve.routing.receiver);
        assertArrayEquals(one.state.z, four.state.z);
        assertEquals(one.partition, four.partition);
    }

    @Test
    void ownedDivideRejectsLegacyOutsideKinds() {
        HydrologyInput cut = slope(false, 1, 1.0e12, HydrologyInput.OUTSIDE, false);
        assertThrows(IllegalArgumentException.class, () -> mode(cut, HydrologyInput.BoundaryMode.OWNED_DIVIDE));
    }

    @Test
    void entirelyEdgeFrozenPatchStillOwnsEveryLandNode() {
        HydrologyInput source = edgeSlope(5, 5, 1, 1.0e12, false, false);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(mode(source, HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        assertFalse(result.result.empty);
        assertNotNull(result.state);
        assertEquals(0, result.state.activeCount);
        assertNull(result.solve);
        assertNull(result.network);
        assertEquals(25, result.partition.edgeFrozenOwnedLandNodes());
        assertEquals(25 * source.spacing * source.spacing, result.partition.edgeFrozenOwnedLandArea());
        assertEquals(0, result.partition.ownedLandExcludedNodes());
        for (int i = 0; i < source.nodeKind.length; i++) {
            assertEquals(HydrologyInput.LAND, result.kinds[i]);
            assertTrue(result.edgeFrozen.get(i));
            assertEquals(source.baseElevation[i], result.state.z[i]);
            assertTrue((storedFlags(result.result, i % source.width, i / source.width) & StoredForm.OWNED) != 0);
            assertEquals(0, storedDz(result.result, i % source.width, i / source.width));
        }
    }

    @Test
    void lowThresholdReportsEveryEdgeEndingReach() {
        HydrologyInput source = edgeSlope(17, 13, 1, SPACING * SPACING, false, false);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(mode(source, HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        assertFalse(result.partition.edgeEndingChannels().isEmpty());
        assertTrue(result.partition.foreignEndingChannels().isEmpty());
        long expected = result.network.reaches.stream().filter(reach -> !result.state.active(reach.endNode)
            && (result.edgeFrozen.get(reach.endNode) || result.state.lattice.onBorder(reach.endNode))).count();
        assertEquals(expected, result.partition.edgeEndingChannels().size());
        for (HydrologySolver.EdgeEndingChannel channel : result.partition.edgeEndingChannels()) {
            ChannelNetwork.Reach reach = result.network.reaches.get(channel.reach());
            assertEquals(reach.endNode, channel.outletNode());
            assertEquals(reach.nodes[reach.nodes.length - 1], channel.upstreamNode());
            assertEquals(result.solve.routing.area[channel.upstreamNode()], channel.drainageArea(), 0.0);
            assertEquals((channel.outletNode() % source.width) * source.spacing, channel.outletX(), 0.0);
            assertEquals((channel.outletNode() / source.width) * source.spacing, channel.outletZ(), 0.0);
            assertEquals(result.state.lattice.onBorder(channel.outletNode()), channel.onLatticeBorder());
            assertFalse(channel.foreignDivide());
        }
        Map<?, ?> diagnostics = (Map<?, ?>) result.result.statistics.get("12_partition");
        assertEquals(result.partition.edgeEndingChannels().size(), diagnostics.get("edgeEndingChannelCount"));
    }

    @Test
    void overlappingForeignAndEdgeOutletsKeepBothClassifications() {
        HydrologyInput source = edgeSlope(17, 13, 1, SPACING * SPACING, true, false);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(mode(source, HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        assertEquals(0, result.partition.ownedLandExcludedNodes());
        assertTrue(result.partition.activeOwnedLandDrainingToForeignAndEdgeNodes() > 0);
        assertFalse(result.partition.foreignEndingChannels().isEmpty());
        int overlap = 0;
        for (int i = 0; i < source.nodeKind.length; i++) {
            if (source.nodeKind[i] == HydrologyInput.LAND && source.owned[i] != 0 && result.foreignFrozen.get(i) && result.edgeFrozen.get(i)) overlap++;
        }
        assertTrue(overlap > 0);
        assertEquals(overlap, result.partition.foreignAndEdgeFrozenOwnedLandNodes());
        assertEquals(overlap * source.spacing * source.spacing, result.partition.foreignAndEdgeFrozenOwnedLandArea());
        var foreignReaches = result.partition.foreignEndingChannels().stream().map(HydrologySolver.ForeignEndingChannel::reach).toList();
        var overlappingReaches = result.partition.edgeEndingChannels().stream().filter(HydrologySolver.EdgeEndingChannel::foreignDivide)
            .map(HydrologySolver.EdgeEndingChannel::reach).toList();
        assertEquals(foreignReaches, overlappingReaches);
        Map<?, ?> diagnostics = (Map<?, ?>) result.result.statistics.get("12_partition");
        assertEquals((long) foreignReaches.size(), diagnostics.get("foreignAndEdgeEndingChannelCount"));
    }

    @Test
    void physicalBorderOceanEndpointsAreReportedWithoutFreezingSea() {
        HydrologyInput legacy = edgeSlope(17, 13, 1, SPACING * SPACING, false, true);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(mode(legacy, HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        assertEquals(0, result.partition.edgeLandNodes());
        assertEquals(0, result.partition.edgeFrozenOwnedLandNodes());
        assertFalse(result.partition.edgeEndingChannels().isEmpty());
        for (HydrologySolver.EdgeEndingChannel channel : result.partition.edgeEndingChannels()) {
            assertTrue(channel.onLatticeBorder());
            assertFalse(channel.foreignDivide());
            assertEquals(HydrologyInput.OCEAN, result.kinds[channel.outletNode()]);
            assertEquals((float) SEA, result.state.z[channel.outletNode()]);
        }
        assertEquals(HydrologySolver.solve(legacy).contentHash, result.result.contentHash);
    }

    @Test
    void foreignLandAcrossAOneNodeStraitFreezesNothing() {
        HydrologyInput input = mode(strait(), HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);
        int mouth = RIVER_Z * WIDTH + STRAIT - 1;
        // The square band of the same radius would freeze every LAND node beside the strait, the mouth included.
        int square = 0;
        for (int i = 0; i < input.nodeKind.length; i++) {
            if (input.nodeKind[i] == HydrologyInput.LAND && nearForeign(input, i)) square++;
        }
        assertTrue(nearForeign(input, mouth));
        assertEquals(square, result.partition.foreignBandAcrossWaterNodes());
        assertTrue(square > 0);
        for (int i = 0; i < input.nodeKind.length; i++) assertFalse(result.foreignFrozen.get(i), "node " + i);
        assertTrue(result.state.active(mouth));
        assertTrue(result.partition.foreignEndingChannels().isEmpty());
        assertEquals(0, result.partition.frozenOwnedLandNodes());
        ChannelNetwork.Reach river = result.network.reaches.stream()
            .filter(reach -> Arrays.stream(reach.nodes).anyMatch(node -> node == mouth)).findFirst().orElseThrow();
        assertEquals(HydrologyInput.OCEAN, result.kinds[river.endNode], "the river ends in the strait");
    }

    @Test
    void contiguousForeignLandStillFreezesItsWholeBand() {
        HydrologyInput input = slope(false, 1, 1.0e12, HydrologyInput.FOREIGN_LAND, false);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);
        int frozen = 0;
        for (int i = 0; i < input.nodeKind.length; i++) {
            boolean expected = input.nodeKind[i] == HydrologyInput.LAND && nearForeign(input, i);
            assertEquals(expected, result.foreignFrozen.get(i), "node " + i);
            if (expected) frozen++;
        }
        assertTrue(frozen > 0);
        assertEquals(0, result.partition.foreignBandAcrossWaterNodes());
    }

    @Test
    void anUnownedIsletInTheStraitDoesNotRelayTheBand() {
        HydrologyInput source = strait();
        byte[] kinds = source.nodeKind.clone();
        kinds[6 * WIDTH + STRAIT] = HydrologyInput.UNOWNED_LAND;
        HydrologyInput input = withKinds(mode(source, HydrologyInput.BoundaryMode.OWNED_DIVIDE), kinds);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);
        for (int i = 0; i < kinds.length; i++) assertFalse(result.foreignFrozen.get(i), "node " + i);
        assertEquals(0, result.partition.frozenOwnedLandNodes());
        assertTrue(result.partition.foreignEndingChannels().isEmpty());
        assertFalse(result.frozen.get(RIVER_Z * WIDTH + STRAIT - 1), "the mouth is not frozen");
    }

    @Test
    void aDiagonalContactBetweenTwoOceanNodesFreezesNothing() {
        int size = 13;
        float[] base = new float[size * size];
        byte[] kinds = new byte[base.length];
        byte[] owned = new byte[base.length];
        Arrays.fill(base, 40f);
        for (int z = 1; z < size - 1; z++) {
            for (int x = 1; x < size - 1; x++) {
                int i = z * size + x;
                if (x <= 6 && z <= 6) {
                    kinds[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 70f + x + z;
                } else if (x >= 7 && z >= 7) {
                    kinds[i] = HydrologyInput.FOREIGN_LAND;
                    base[i] = 90f;
                }
            }
        }
        HydrologyInput input = mode(input(base, kinds, owned, size, size, 1, 1.0e12), HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);
        assertTrue(nearForeign(input, 6 * size + 6), "the square band would reach the corner");
        for (int i = 0; i < kinds.length; i++) assertFalse(result.foreignFrozen.get(i), "node " + i);
        // One land node beside the diagonal opens the step: the corner is then contiguous land.
        byte[] joined = kinds.clone();
        joined[6 * size + 7] = HydrologyInput.FOREIGN_LAND;
        HydrologySolver.Detailed contiguous = HydrologySolver.solveDetailed(mode(withKinds(input, joined), HydrologyInput.BoundaryMode.OWNED_DIVIDE), false);
        assertTrue(contiguous.foreignFrozen.get(6 * size + 6));
    }

    @Test
    void aDiagonalStepNeedsOnlyOneCardinalLandNode() {
        int size = 13;
        float[] base = new float[size * size];
        byte[] kinds = new byte[base.length];
        byte[] owned = new byte[base.length];
        Arrays.fill(base, 40f);
        for (int z = 1; z < size - 1; z++) {
            for (int x = 1; x < size - 1; x++) {
                int i = z * size + x;
                if (x <= 6 && z <= 6) {
                    kinds[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 70f + x + z;
                } else if (x >= 7 && z >= 7) {
                    kinds[i] = HydrologyInput.FOREIGN_LAND;
                    base[i] = 90f;
                }
            }
        }
        // Owned land at (7, 6) opens the diagonal step from (7, 7) to (6, 6); (6, 7) stays OCEAN.
        kinds[6 * size + 7] = HydrologyInput.LAND;
        owned[6 * size + 7] = 1;
        base[6 * size + 7] = 83f;
        HydrologyInput input = mode(input(base, kinds, owned, size, size, 1, 1.0e12), HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);
        assertEquals(HydrologyInput.OCEAN, kinds[7 * size + 6]);
        assertTrue(result.foreignFrozen.get(6 * size + 7));
        assertTrue(result.foreignFrozen.get(6 * size + 6));
        // Two steps away only through that diagonal: the cardinal detour through (7, 6) needs three.
        assertTrue(result.foreignFrozen.get(5 * size + 5), "the band crosses a diagonal beside one land node");
        assertFalse(result.foreignFrozen.get(4 * size + 4));
    }

    @Test
    void theEdgeBandFollowsLandAndUnownedBorderLandSeedsNothing() {
        int size = 11;
        for (byte border : new byte[] {HydrologyInput.FOREIGN_LAND, HydrologyInput.UNOWNED_LAND}) {
            float[] base = new float[size * size];
            byte[] kinds = new byte[base.length];
            byte[] owned = new byte[base.length];
            Arrays.fill(base, 40f);
            for (int z = 1; z < size - 1; z++) {
                kinds[z * size] = border;
                base[z * size] = 90f;
                for (int x = 2; x < size - 1; x++) {
                    int i = z * size + x;
                    kinds[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 60f + 3f * x;
                }
                // Column 1 stays OCEAN only for the foreign case; next to unowned border land it is owned land.
                if (border == HydrologyInput.UNOWNED_LAND) {
                    kinds[z * size + 1] = HydrologyInput.LAND;
                    owned[z * size + 1] = 1;
                    base[z * size + 1] = 63.5f;
                }
            }
            HydrologyInput input = ownedDivide(base, kinds, owned, size, size, 1.0e12);
            HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);
            for (int i = 0; i < kinds.length; i++) assertFalse(result.edgeFrozen.get(i), "border " + border + " node " + i);
            assertEquals(0, result.partition.edgeFrozenOwnedLandNodes());
        }
    }

    /**
     * Review A's capture probe: an unowned coast strip between owned land and the sea receives owned drainage at its own
     * height (the outlet rule kept after decision 18's comparison). Both the ending channels and the drained owned land are
     * reported.
     */
    @Test
    void ownedDrainageEndingOnUnownedLandIsReported() {
        HydrologyInput source = strait();
        byte[] kinds = source.nodeKind.clone();
        float[] base = source.baseElevation.clone();
        byte[] owned = source.owned.clone();
        int strip = STRAIT - 1;
        for (int z = 2; z < HEIGHT - 2; z++) {
            int i = z * WIDTH + strip;
            kinds[i] = HydrologyInput.UNOWNED_LAND;
            owned[i] = 0;
            base[i] = 64.2f;
        }
        HydrologyInput input = ownedDivide(base, kinds, owned, WIDTH, HEIGHT, SPACING * SPACING);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(input, false);
        int draining = 0;
        for (int i = 0; i < kinds.length; i++) {
            if (kinds[i] != HydrologyInput.LAND || !result.state.active(i)) continue;
            int end = i;
            while (result.solve.routing.receiver[end] >= 0) end = result.solve.routing.receiver[end];
            if (kinds[end] == HydrologyInput.UNOWNED_LAND) draining++;
        }
        assertTrue(draining > 0);
        assertEquals(draining, result.partition.activeOwnedLandDrainingToUnownedNodes());
        assertFalse(result.partition.unownedEndingChannels().isEmpty());
        for (var channel : result.partition.unownedEndingChannels()) {
            assertEquals(HydrologyInput.UNOWNED_LAND, result.kinds[channel.outletNode()]);
            assertEquals(base[channel.outletNode()], result.state.z[channel.outletNode()], "the outlet sits at the unowned node's own height");
        }
        Map<?, ?> diagnostics = (Map<?, ?>) result.result.statistics.get("12_partition");
        assertEquals(draining, diagnostics.get("activeOwnedLandDrainingToUnownedNodes"));
    }

    /**
     * Core 4.1 with the lab's fixture "core 4.1 unowned land": owned land drains east onto an unowned strip that lies partly
     * below sea level. Every UNOWNED_LAND node is a fixed base at its own height (not raised to sea level, no receiver, not a
     * wall, not active) and is stored OUTSIDE and not OWNED; four workers give the one-worker result.
     */
    @Test
    void unownedLandIsAFixedBaseAtItsOwnHeightAndStoredOutside() {
        int width = 40, height = 24;
        float[] base = new float[width * height];
        byte[] kinds = new byte[base.length];
        byte[] owned = new byte[base.length];
        int unowned = 0, belowSea = 0;
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int i = z * width + x;
                base[i] = 40f;
                if (x < 2 || z < 2 || x >= width - 2 || z >= height - 2 || x >= 24) continue;
                if (x < 20) {
                    kinds[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 64f + 3f * (20 - x) + 2f * Math.abs(z - height / 2);
                } else {
                    kinds[i] = HydrologyInput.UNOWNED_LAND;
                    base[i] = z < height / 2 ? 60f + 0.5f * (x - 20) : 64f + 0.5f * (24 - x);
                    unowned++;
                    if (base[i] < SEA) belowSea++;
                }
            }
        }
        assertTrue(belowSea > 0 && belowSea < unowned);
        HydrologySolver.Detailed result = HydrologySolver.solveDetailed(ownedDivide(base, kinds, owned, width, height, 1, SPACING * SPACING), false);
        HydrologySolver.Detailed four = HydrologySolver.solveDetailed(ownedDivide(base, kinds, owned, width, height, 4, SPACING * SPACING), false);
        assertEquals(result.result.contentHash, four.result.contentHash);
        for (int i = 0; i < kinds.length; i++) {
            if (kinds[i] != HydrologyInput.UNOWNED_LAND) continue;
            String node = "unowned node " + i + " at " + base[i];
            assertFalse(result.state.active(i), node);
            assertFalse(result.state.wall(i), node);
            assertEquals(base[i], result.state.z[i], node);
            assertEquals(-1, result.solve.routing.receiver[i], node);
            int flags = storedFlags(result.result, i % width, i / width);
            assertTrue((flags & StoredForm.OUTSIDE) != 0, node);
            assertEquals(0, flags & StoredForm.OWNED, node);
        }
        assertTrue(result.partition.activeOwnedLandDrainingToUnownedNodes() > 0);
    }

    /** OWNED_DIVIDE input built through the legacy helper, which does not accept UNOWNED_LAND itself. */
    private static HydrologyInput ownedDivide(float[] base, byte[] kinds, byte[] owned, int width, int height, double areaChannel) {
        return ownedDivide(base, kinds, owned, width, height, 1, areaChannel);
    }

    private static HydrologyInput ownedDivide(float[] base, byte[] kinds, byte[] owned, int width, int height, int threads, double areaChannel) {
        byte[] legacy = kinds.clone();
        for (int i = 0; i < legacy.length; i++) if (legacy[i] == HydrologyInput.UNOWNED_LAND) legacy[i] = HydrologyInput.FOREIGN_LAND;
        return withKinds(mode(input(base, legacy, owned, width, height, threads, areaChannel), HydrologyInput.BoundaryMode.OWNED_DIVIDE), kinds);
    }

    private static HydrologyInput withKinds(HydrologyInput source, byte[] kinds) {
        return new HydrologyInput(source.originX, source.originZ, source.spacing, source.width, source.height, source.seaLevel,
            source.baseElevation, kinds, source.owned, source.erodibility, source.rain, source.erosion, source.network,
            source.read, source.control, source.threadFactory, source.boundaryMode);
    }

    private static final int STRAIT = 12, RIVER_Z = 8;

    private static boolean nearForeign(HydrologyInput input, int i) {
        int x = i % input.width, z = i / input.width;
        for (int dz = -HydrologySolver.FROZEN_BAND; dz <= HydrologySolver.FROZEN_BAND; dz++) {
            for (int dx = -HydrologySolver.FROZEN_BAND; dx <= HydrologySolver.FROZEN_BAND; dx++) {
                int xx = x + dx, zz = z + dz;
                if (xx >= 0 && zz >= 0 && xx < input.width && zz < input.height
                    && input.nodeKind[zz * input.width + xx] == HydrologyInput.FOREIGN_LAND) return true;
            }
        }
        return false;
    }

    /** Owned land draining east along z = 8 into a one-node strait; another landmass's land on the far side. */
    private static HydrologyInput strait() {
        float[] base = new float[WIDTH * HEIGHT];
        byte[] kinds = new byte[base.length];
        byte[] owned = new byte[base.length];
        for (int z = 0; z < HEIGHT; z++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = z * WIDTH + x;
                base[i] = 40f;
                if (x < 2 || z < 2 || x >= WIDTH - 2 || z >= HEIGHT - 2 || x == STRAIT) continue;
                if (x < STRAIT) {
                    kinds[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 64f + 3f * (STRAIT - x) + 2f * Math.abs(z - RIVER_Z);
                } else {
                    kinds[i] = HydrologyInput.FOREIGN_LAND;
                    base[i] = 100f;
                }
            }
        }
        return input(base, kinds, owned, WIDTH, HEIGHT, 1, SPACING * SPACING);
    }

    private static HydrologyInput mode(HydrologyInput source, HydrologyInput.BoundaryMode mode) {
        return new HydrologyInput(source.originX, source.originZ, source.spacing, source.width, source.height, source.seaLevel,
            source.baseElevation, source.nodeKind, source.owned, source.erodibility, source.rain, source.erosion, source.network,
            source.read, source.control, source.threadFactory, mode);
    }

    private static HydrologyInput edgeSlope(int width, int height, int threads, double areaChannel, boolean foreignWest, boolean borderOcean) {
        float[] base = new float[width * height];
        byte[] kinds = new byte[base.length];
        byte[] owned = new byte[base.length];
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int i = z * width + x;
                base[i] = 120f + 3f * x + 2f * Math.abs(z - height / 2);
                kinds[i] = HydrologyInput.LAND;
                owned[i] = 1;
                if (borderOcean && (x == 0 || z == 0 || x == width - 1 || z == height - 1)) {
                    kinds[i] = HydrologyInput.OCEAN;
                    owned[i] = 0;
                    base[i] = 40f;
                } else if (foreignWest && x == 0) {
                    kinds[i] = HydrologyInput.FOREIGN_LAND;
                    owned[i] = 0;
                }
            }
        }
        return input(base, kinds, owned, width, height, threads, areaChannel);
    }

    private static HydrologyInput slope(boolean east, int threads, double areaChannel, byte foreignKind, boolean ownSea) {
        float[] base = new float[WIDTH * HEIGHT];
        byte[] kinds = new byte[base.length];
        byte[] owned = new byte[base.length];
        for (int z = 0; z < HEIGHT; z++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = z * WIDTH + x;
                if (x < 2 || z < 2 || x >= WIDTH - 2 || z >= HEIGHT - 2) {
                    base[i] = 40f;
                    owned[i] = (byte) (ownSea ? 1 : 0);
                } else {
                    base[i] = (float) height(x, z);
                    boolean own = east ? x >= DIVIDE : x < DIVIDE;
                    kinds[i] = own ? HydrologyInput.LAND : foreignKind;
                    owned[i] = (byte) (own ? 1 : 0);
                }
            }
        }
        return input(base, kinds, owned, WIDTH, HEIGHT, threads, areaChannel);
    }

    private static double height(double x, double z) {
        return 160.0 + 3.0 * (DIVIDE - x) + 2.0 * Math.abs(z - HEIGHT / 2);
    }

    private static HydrologyInput input(float[] base, byte[] kinds, byte[] owned, int width, int height, int threads, double areaChannel) {
        float[] rock = new float[base.length];
        float[] rain = new float[base.length];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 2f);
        ErosionParameters parameters = ErosionParameters.builder().set("steps", "2").set("strength", "2")
            .set("dither", "0").set("breachMaxDepth", "0").set("diffusion", "0").set("lakeSettleRounds", "0")
            .set("streamPowerThreshold", "0").set("channelHeadArea", "0").set("areaFloodplain", "1.0e12")
            .set("threads", Integer.toString(threads)).build();
        ChannelNetwork.Parameters network = new ChannelNetwork.Parameters();
        network.areaChannel = areaChannel;
        return new HydrologyInput(0.0, 0.0, SPACING, width, height, SEA, base, kinds, owned, rock, rain,
            parameters, network, new ReadParameters(), null);
    }

    private static int storedFlags(HydrologyResult result, int x, int z) {
        StoredForm.Tile tile = tile(result, x, z);
        return tile.flags[tileIndex(x, z)] & 0xff;
    }

    private static int storedDz(HydrologyResult result, int x, int z) {
        StoredForm.Tile tile = tile(result, x, z);
        return tile.dz[tileIndex(x, z)];
    }

    private static StoredForm.Tile tile(HydrologyResult result, int x, int z) {
        StoredForm.Tile tile = result.stored.source().tile(x / StoredForm.TILE, z / StoredForm.TILE);
        assertNotNull(tile);
        return tile;
    }

    private static int tileIndex(int x, int z) {
        return (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
    }
}
