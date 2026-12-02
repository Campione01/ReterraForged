package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;

class StageJ5CanonicalCensusProbeTest {
    /** Owned land x 2..19 beside an unowned strip x 20..23 (rows 2..21): 58 eight-neighbour pairs, largest base step 87 - 60. */
    @Test
    void theUnownedSeamCountsEightNeighbourPairsAndKeepsTheLargestStep() {
        int w = 40, h = 24;
        float[] base = new float[w * h], rock = new float[w * h], rain = new float[w * h];
        byte[] kinds = new byte[w * h], owned = new byte[w * h];
        java.util.Arrays.fill(rock, 1f);
        java.util.Arrays.fill(rain, 2f);
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                base[i] = 40f;
                if (x < 2 || z < 2 || x >= w - 2 || z >= h - 2 || x >= 24) continue;
                if (x < 20) {
                    kinds[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 64f + 3f * (20 - x) + 2f * Math.abs(z - h / 2);
                } else {
                    kinds[i] = HydrologyInput.UNOWNED_LAND;
                    base[i] = z < h / 2 ? 60f : 66f;
                }
            }
        }
        var network = new ChannelNetwork.Parameters();
        var input = new HydrologyInput(0.0, 0.0, 8.0, w, h, 63.0, base, kinds, owned, rock, rain,
            ErosionParameters.builder().set("threads", "1").build(), network, new ReadParameters(), null, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        Map<String, Object> seam = StageJ5CanonicalCensusProbe.unownedSeam(input, HydrologySolver.solve(input).stored);
        assertEquals(58L, seam.get("pairs"));
        assertEquals(27.0, seam.get("maxAbsBaseStep"));
        @SuppressWarnings("unchecked")
        var site = (Map<String, Object>) seam.get("site");
        assertEquals(152.0, site.get("ownedX"));
        assertEquals(160.0, site.get("unownedX"));
        assertEquals(60.0, (double) site.get("unownedBase"));
        assertEquals((double) seam.get("maxAbsFinalStep"), Math.abs((double) site.get("ownedFinal") - (double) site.get("unownedBase")));
    }

    @Test
    void targetedCaseSelectionIsExactAndDefaultKeepsTheWholeCohort() {
        var draft = censusCase("default/29/DRAFT");
        var fast = censusCase("default/29/FAST");
        var all = List.of(draft, fast);
        assertEquals(all, StageJ5CanonicalCensusProbe.selectCases(all, null));
        assertEquals(List.of(draft), StageJ5CanonicalCensusProbe.selectCases(all, "default/29/DRAFT"));
        assertThrows(IllegalArgumentException.class, () -> StageJ5CanonicalCensusProbe.selectCases(all, "default/29"));
    }

    @Test
    void notRunDoesNotCarryOldZeroMetricsIntoANewRow() {
        var report = new JsonObject();
        report.add("partition", new JsonObject());
        report.add("uncoveredLandAudit", new JsonObject());
        report.add("edgeSeam", new JsonObject());
        StageJ5CanonicalCensusProbe.initializeDiagnostics(report);
        assertEquals("NOT_RUN", report.get("partitionStatus").getAsString());
        assertEquals("NOT_RUN", report.get("uncoveredLandAuditStatus").getAsString());
        assertEquals("NOT_RUN", report.get("edgeSeamStatus").getAsString());
        assertEquals("NOT_RUN", report.get("subgridStatus").getAsString());
        assertFalse(report.has("partition"));
        assertFalse(report.has("uncoveredLandAudit"));
        assertFalse(report.has("edgeSeam"));
        assertFalse(report.has("subgrid"));
    }

    @Test
    void closedUnownedAndOtherFineOnlyAreasAreReportsNotRetiredStops() {
        var unowned = component(FineLandComponents.Disposition.UNOWNED, 300, false, 0);
        var fineOnly = component(FineLandComponents.Disposition.FINE_ONLY, 1563, false, 0);
        var observation = result(UncoveredLandAudit.Status.COMPLETE, List.of(unowned, fineOnly), 0, null);
        var report = new JsonObject();
        StageJ5CanonicalCensusProbe.recordCoverage(report, observation);
        assertDoesNotThrow(() -> StageJ5CanonicalCensusProbe.requireCoverage(observation));
        assertEquals("MEASURED", report.get("uncoveredLandAuditStatus").getAsString());
        var audit = report.getAsJsonObject("uncoveredLandAudit");
        assertEquals(76_800, audit.get("observedUnownedAreaBlocksSquared").getAsLong());
        assertEquals(1, audit.get("observedFineOnlyLandmassCount").getAsLong());
        assertEquals(400_128, audit.get("observedFineOnlyAreaBlocksSquared").getAsLong());
        assertFalse(audit.has("patchAreaLimitBlocksSquared"));
        assertFalse(audit.has("areaChannel"));
    }

    @Test
    void incompleteDiscoveryIsNotAnAcceptedZeroWindow() {
        var incomplete = new UncoveredLandAudit.Incomplete(784, 16, CanonicalLandmassResolver.IncompleteReason.EXTENT);
        var observation = result(UncoveredLandAudit.Status.PARTIAL_DISCOVERY_LIMIT, List.of(), 0, incomplete);
        var report = new JsonObject();
        StageJ5CanonicalCensusProbe.recordCoverage(report, observation);
        assertEquals("PARTIAL_DISCOVERY_LIMIT", report.get("uncoveredLandAuditStatus").getAsString());
        var audit = report.getAsJsonObject("uncoveredLandAudit");
        assertFalse(audit.get("observationCompleted").getAsBoolean());
        assertTrue(audit.get("observedCountsAreLowerBoundsForWindow").getAsBoolean());
        assertEquals(0, audit.get("observedUnownedComponentCount").getAsLong());
        assertDoesNotThrow(() -> StageJ5CanonicalCensusProbe.requireCoverage(observation), "partial evidence is reported, not an obsolete area stop");
    }

    @Test
    void ownedAndFineOnlyOutsideFinalBoxStillStop() {
        var observation = result(UncoveredLandAudit.Status.PARTIAL_OWNED_OUTSIDE_FINAL_LATTICE,
            List.of(component(FineLandComponents.Disposition.FINE_ONLY, 1563, true, 4)), 4, null);
        assertThrows(IllegalStateException.class, () -> StageJ5CanonicalCensusProbe.requireCoverage(observation));
    }

    @Test
    void allEightForeignEndingChannelsRemainAHardGate() {
        Map<String, Object> partition = zeroChannels();
        var endings = IntStream.range(0, 8).mapToObj(i -> Map.of("reach", i, "outletX", i * 16, "outletZ", 0, "drainageArea", 400_000)).toList();
        partition.put("foreignEndingChannelCount", 8);
        partition.put("foreignEndingChannels", endings);
        var stop = assertThrows(IllegalStateException.class, () -> StageJ5CanonicalCensusProbe.requireBoundaryChannels(partition));
        assertTrue(stop.getMessage().contains("8 drawn"));
        assertTrue(stop.getMessage().contains("foreign"));
        assertEquals(8, ((List<?>) partition.get("foreignEndingChannels")).size());
        assertDoesNotThrow(() -> StageJ5CanonicalCensusProbe.requireBoundaryChannels(zeroChannels()));
    }

    @Test
    void unownedResolutionHasNoFakeComputedWindow() {
        var report = new JsonObject();
        StageJ5CanonicalCensusProbe.initializeDiagnostics(report);
        StageJ5CanonicalCensusProbe.recordUnowned(report, new LandmassPreparation.UnownedLand(new BlockPos(7, 0, 7), null));
        assertEquals("UNOWNED_LAND", report.get("outcome").getAsString());
        assertEquals("SUB16_NO_REPRESENTED_COMPONENT", report.get("resolutionUnownedStatus").getAsString());
        assertTrue(report.get("resolutionUnownedComponent").isJsonNull());
        assertEquals("NOT_RUN", report.get("uncoveredLandAuditStatus").getAsString());
        assertFalse(report.has("uncoveredLandAudit"));
    }

    @Test
    void unownedResolutionReportsItsClosed16GridAreaWithoutInvokingAWindowAudit() {
        var components = new FineLandComponents((x, z, sample) -> {
            boolean land = x == 16 && z >= 16 && z <= 299 * 16;
            sample.set(land ? 1f : 0f, land ? .75f : .25f, .25f, .5f, 0, 0);
        }, () -> false);
        var closed = (FineLandComponents.ClosedIslet) components.discover(16, 16);
        var report = new JsonObject();
        StageJ5CanonicalCensusProbe.initializeDiagnostics(report);
        StageJ5CanonicalCensusProbe.recordUnowned(report, new LandmassPreparation.UnownedLand(new BlockPos(16, 0, 16), closed));
        assertEquals("UNOWNED_LAND", report.get("outcome").getAsString());
        assertEquals(299, report.getAsJsonObject("resolutionUnownedComponent").get("nodeCount").getAsInt());
        assertEquals(76_544, report.getAsJsonObject("resolutionUnownedComponent").get("areaBlocksSquared").getAsLong());
        assertEquals("NOT_RUN", report.get("uncoveredLandAuditStatus").getAsString());
        assertFalse(report.has("uncoveredLandAudit"));
    }

    @Test
    void geodesicPhasesDoNotDoubleSumInclusiveOwnershipTime() {
        var before = new CanonicalLandmassResolver.SharedCache.Stats(1, 100, 5_000_000, 2_000_000, 1, 10_000_000);
        var after = new CanonicalLandmassResolver.SharedCache.Stats(2, 130, 9_000_000, 5_000_000, 3, 30_000_000);
        var observed = StageJ5CanonicalCensusProbe.geodesicObservation(before, after, 50_000_000, "MEASURED_CALL_DELTA");
        assertEquals(1L, observed.get("regionsBuilt"));
        assertEquals(30L, observed.get("landTests"));
        assertEquals(7.0, observed.get("engineMillis"));
        assertEquals(20_000_000L, observed.get("ownershipInclusiveNanos"));
        assertEquals(50.0, observed.get("callWallMillis"));
    }

    @Test
    void reusedGeodesicFieldReportsMeasuredZeroBuildsWithoutHidingWallTime() {
        var stats = new CanonicalLandmassResolver.SharedCache.Stats(2, 130, 9_000_000, 5_000_000, 3, 30_000_000);
        var observed = StageJ5CanonicalCensusProbe.geodesicObservation(stats, stats, 9_000_000, "MEASURED_CALL_DELTA");
        assertEquals(0L, observed.get("regionsBuilt"));
        assertEquals(0.0, observed.get("engineMillis"));
        assertEquals(9.0, observed.get("callWallMillis"));
        Map<String, Object> row = new LinkedHashMap<>();
        StageJ5CanonicalCensusProbe.initializeGeodesicColumns(row);
        assertEquals("NOT_RUN", row.get("prepareGeodesicStatus"));
        assertFalse(row.containsKey("prepareGeodesicRegionsBuilt"));
        StageJ5CanonicalCensusProbe.recordGeodesicColumns(row, "resolve", observed);
        assertEquals(0L, row.get("resolveGeodesicRegionsBuilt"));
        assertEquals(9.0, row.get("resolveGeodesicCallWallMillis"));
    }

    @Test
    void finalSubgridCountersAreRecordedOnceAndNotAccumulatedAcrossRowsOrAttempts() {
        var report = new JsonObject();
        StageJ5CanonicalCensusProbe.initializeDiagnostics(report);
        var stats = new LandmassPreparation.SubgridStats(7, 24, 3);
        StageJ5CanonicalCensusProbe.recordSubgrid(report, stats);
        StageJ5CanonicalCensusProbe.recordSubgrid(report, stats);
        assertEquals("MEASURED_FINAL_ACCEPTED_LATTICE", report.get("subgridStatus").getAsString());
        assertEquals(7, report.getAsJsonObject("subgrid").get("reattachedPoints").getAsInt());
        assertEquals(24, report.getAsJsonObject("subgrid").get("maximumSteps").getAsInt());
        assertEquals(3, report.getAsJsonObject("subgrid").get("unrepresentedMisses").getAsInt());
        StageJ5CanonicalCensusProbe.initializeDiagnostics(report);
        assertEquals("NOT_RUN", report.get("subgridStatus").getAsString());
        assertFalse(report.has("subgrid"));
    }

    @Test
    void softSubgridMissesAreNotInventedLongerRiverWitnesses() {
        var report = new JsonObject();
        StageJ5CanonicalCensusProbe.initializeDiagnostics(report);
        assertDoesNotThrow(() -> StageJ5CanonicalCensusProbe.recordSubgrid(report, new LandmassPreparation.SubgridStats(0, 0, 123)));
        assertEquals(123, report.getAsJsonObject("subgrid").get("unrepresentedMisses").getAsInt());
        assertEquals("NO_CONNECTED_OVER_LIMIT_ON_FINAL_LATTICE", report.get("subgridRiverOver64Assessment").getAsString());
        StageJ5CanonicalCensusProbe.recordSubgrid(report, new LandmassPreparation.SubgridStats(0, 0, 123, 1));
        assertEquals("CONNECTED_LAND_ONLY_RIVER_NOT_PROVEN", report.get("subgridRiverOver64Assessment").getAsString());
    }

    @Test
    void subgridCapIsInclusive64AndMalformedAcceptedStatsStayVisibleBeforeStopping() {
        var report = new JsonObject();
        assertDoesNotThrow(() -> StageJ5CanonicalCensusProbe.recordSubgrid(report, new LandmassPreparation.SubgridStats(1, 64, 0)));
        assertThrows(IllegalStateException.class,
            () -> StageJ5CanonicalCensusProbe.recordSubgrid(report, new LandmassPreparation.SubgridStats(1, 65, 0)));
        assertEquals("INVALID_FINAL_STATS", report.get("subgridStatus").getAsString());
        assertEquals(65, report.getAsJsonObject("subgrid").get("maximumSteps").getAsInt());
    }

    private static Map<String, Object> zeroChannels() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("edgeEndingChannelCount", 0);
        values.put("edgeEndingChannels", List.of());
        values.put("foreignEndingChannelCount", 0);
        values.put("foreignEndingChannels", List.of());
        return values;
    }

    private static StageJ5CanonicalCensusProbe.Case censusCase(String id) {
        return new StageJ5CanonicalCensusProbe.Case(new JsonObject(), id, "default", 29, FluvialQuality.DRAFT, 0, 0,
            null, null, null, null, null, null, null);
    }

    private static UncoveredLandAudit.Component component(FineLandComponents.Disposition disposition, int nodes, boolean ours, long outside) {
        return new UncoveredLandAudit.Component(16, 16, 16, 16, new HydrologyBounds(16, 16, 16, nodes * 16), nodes, nodes * 256L,
            disposition, disposition == FineLandComponents.Disposition.FINE_ONLY ? "1".repeat(32) : null, null, null, ours, outside);
    }

    private static UncoveredLandAudit.Result result(UncoveredLandAudit.Status status, List<UncoveredLandAudit.Component> components,
                                                   long outside, UncoveredLandAudit.Incomplete incomplete) {
        return new UncoveredLandAudit.Result(new HydrologyBounds(0, 0, 16, 16), new HydrologyBounds(-16, -16, 32, 32), 16,
            status, 16, 16, status == UncoveredLandAudit.Status.COMPLETE ? 16 : 8, components, outside, List.of(), incomplete);
    }
}
