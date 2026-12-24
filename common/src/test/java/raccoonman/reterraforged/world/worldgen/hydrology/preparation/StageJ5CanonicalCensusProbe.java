package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Manual D7 census of final coverage, drawn boundary channels and bounded fixed-16 component observations. */
public final class StageJ5CanonicalCensusProbe {
	private static final int ROWS = 200;
	private static final int WORKERS = 16;
	private static final int PRIORITY = 4;
	private static final long MINIMUM_FREE_BYTES = 3L << 30;
	private static final Gson GSON = new GsonBuilder().serializeNulls().create();
	private static final InputContract LEGACY_INPUT = new InputContract(BoundaryMode.LEGACY_CUT, 1);
	private static final InputContract CANONICAL_INPUT = new InputContract(BoundaryMode.OWNED_DIVIDE, 2);

	private StageJ5CanonicalCensusProbe() {
	}

	public static void main(String[] args) throws IOException {
		if (args.length != 3 && args.length != 5 || args.length == 5 && !args[3].equals("--case")) {
			throw new IllegalArgumentException("StageJ5CanonicalCensusProbe <selection200.json> <owner-preset.json> <fresh-output.jsonl> [--case <caseId>]");
		}
		String onlyCase = args.length == 5 ? args[4] : null;
		List<Case> selected = selectCases(selection(readJson(Path.of(args[0]))), onlyCase);
		Path output = Path.of(args[2]).toAbsolutePath().normalize();
		Path parent = output.getParent();
		if (parent == null) throw new IllegalArgumentException("Use a fresh output file, not a drive root");
		var volume = Files.getFileStore(parent);
		if (volume.getUsableSpace() < MINIMUM_FREE_BYTES) throw new IOException("Census stopped below the 3 GiB disk floor");
		JsonElement ownerJson = readJson(Path.of(args[1]));
		int measuredWindows = 0, partialWindows = 0, notRunWindows = 0;
		try (var writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			TestContexts.bootstrapMinecraft();
			Preset owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, ownerJson).getOrThrow();
			int completed = 0;
			for (Case input : selected) {
				if (volume.getUsableSpace() < MINIMUM_FREE_BYTES) throw new IOException("Census stopped below the 3 GiB disk floor");
				JsonObject report = input.source().deepCopy();
				report.addProperty("workers", WORKERS);
				report.addProperty("phase", "setup");
				report.addProperty("censusSelectionScope", onlyCase == null ? "FULL_200" : "TARGETED_SINGLE_CASE");
				report.addProperty("selectedRows", selected.size());
				report.addProperty("fullCensusSelectionRows", ROWS);
				report.addProperty("isFull200Census", onlyCase == null);
				if (onlyCase != null) report.addProperty("requestedCaseId", onlyCase);
				initializeDiagnostics(report);
				report.add("oldInputContract", GSON.toJsonTree(LEGACY_INPUT));
				report.add("newInputContract", GSON.toJsonTree(CANONICAL_INPUT));
				report.addProperty("inputHashComparison", "RAW_DIGEST_ACROSS_CONTRACT_VERSIONS_NOT_FIELD_PARITY");
				report.addProperty("newLatticePolicy", "FINAL_CONNECTED_OWNED_FLOOD_AND_WHOLE_FIXED16_ISLETS");
				try {
					audit(input, owner, report);
				} catch (RuntimeException | AssertionError failure) {
					if (!report.has("outcome")) report.addProperty("outcome", "ERROR");
					report.add("hardStop", GSON.toJsonTree(new Stop(failure.getClass().getName(), failure.getMessage())));
					try { write(writer, report); } catch (IOException outputFailure) { failure.addSuppressed(outputFailure); }
					throw failure;
				}
				write(writer, report);
				String observation = report.get("uncoveredLandAuditStatus").getAsString();
				if (observation.equals("MEASURED")) measuredWindows++;
				else if (observation.startsWith("PARTIAL_")) partialWindows++;
				else notRunWindows++;
				System.out.printf("J5_CANONICAL_CENSUS_ROW %d/%d %s %s%n", ++completed, selected.size(), input.caseId(), report.get("outcome").getAsString());
			}
		}
		String marker = onlyCase == null ? "J5_CANONICAL_CENSUS_COMPLETE" : "J5_CANONICAL_CENSUS_SUBSET_COMPLETE";
		System.out.printf("%s rows=%d fullCensusRows=%d measuredWindows=%d partialWindows=%d notRunWindows=%d iterationOnly=true output=%s%n",
			marker, selected.size(), ROWS, measuredWindows, partialWindows, notRunWindows, output);
	}

    // Reports retain scalar/descriptive data only; audits use the computed FINAL lattice, never the initial estimate.
    private static void audit(Case input, Preset owner, JsonObject report) {
        Preset preset = input.preset().equals("owner") ? owner.copy() : TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.fluvialErosion().quality = input.quality();
        var noises = TestContexts.noise(preset);
        var preparation = new LandmassPreparation(preset, noises, input.seed());
        var solveInput = new AtomicReference<HydrologyInput>();
        preparation.solveInputForTest(solveInput::set);
        var work = PreparationWork.fixed(WORKERS, PRIORITY, () -> false);
        report.addProperty("phase", "resolve");
        var resolveBefore = preparation.topology().stats();
        long resolveStarted = System.nanoTime();
        LandmassPreparation.Resolution resolution;
        boolean resolvedNormally = false;
        try {
            resolution = preparation.resolve(new BlockPos(input.x(), 0, input.z()), work);
            resolvedNormally = true;
        } finally {
            recordGeodesic(report, "resolve", geodesicObservation(resolveBefore, preparation.topology().stats(),
                System.nanoTime() - resolveStarted, resolvedNormally ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
        }
        if (!(resolution instanceof LandmassPreparation.Resolved resolved)) {
            switch (resolution) {
                case LandmassPreparation.NotLand ignored -> report.addProperty("outcome", "NOT_LAND");
                case LandmassPreparation.UnownedLand unowned -> recordUnowned(report, unowned);
                case LandmassPreparation.Refused refused -> {
                    refused(report, refused);
                    requireRepresentableSubgrid(refused);
                }
                case LandmassPreparation.Cancelled cancelled -> cancelled(report, cancelled);
                default -> throw new AssertionError("Unhandled resolution: " + resolution);
            }
            return;
        }
        var descriptor = resolved.descriptor();
        report.add("resolveApiGeodesic", GSON.toJsonTree(resolved.geodesic()));
        report.addProperty("apiResolveMillis", resolved.elapsedMillis());
        LandmassKind kind = descriptor.canonicalKind().orElseThrow();
        String id = descriptor.id().value();
        int identityNodes = descriptor.coarseLandMask().length;
        int coarse = kind == LandmassKind.COARSE ? identityNodes : 0;
        report.addProperty("newDomainId", id);
        report.addProperty("newLandmassKind", kind.name());
        report.addProperty("newIdentitySpacing", descriptor.coarseSpacing());
        report.addProperty("newIdentityNodes", identityNodes);
        report.addProperty("newDescriptorContentHash", HexFormat.of().toHexDigits(descriptor.contentHash()));
        report.addProperty("newCoarseNodes", coarse);
        report.addProperty("domainIdChanged", changed(input.oldDomainId(), id));
        report.addProperty("coarseNodeCountChanged", input.oldCoarseNodes() == null ? null : coarse != input.oldCoarseNodes());
        report.addProperty("coarseNodeDelta", delta(input.oldCoarseNodes(), coarse));
        report.add("newLandBounds", GSON.toJsonTree(descriptor.landBounds()));
        report.add("newSamplingBounds", GSON.toJsonTree(descriptor.samplingBounds()));

        report.addProperty("phase", "plan");
        var planning = preparation.plan(descriptor, new LandmassPreparation.Named(input.quality()));
        if (planning instanceof LandmassPreparation.Refused refused) {
            refused(report, refused);
            return;
        }
        var plan = (LandmassPreparation.Plan) planning;
        report.addProperty("initialGeometry", geometry(plan.initialLattice()));
        report.addProperty("initialEstimateContainsRequestedPoint", plan.initialEstimateContainsBlock(input.x(), input.z()));
        report.addProperty("initialGeometryIsCoverageVerdict", false);
        report.addProperty("phase", "compute");
        report.addProperty("partitionStatus", "NO_COMPUTED_DIAGNOSTICS");
        var prepareBefore = preparation.topology().stats();
        long prepareStarted = System.nanoTime();
        LandmassPreparation.Computation computation;
        boolean computedNormally = false;
        try {
            computation = preparation.compute(plan, work);
            computedNormally = true;
        } finally {
            recordGeodesic(report, "prepare", geodesicObservation(prepareBefore, preparation.topology().stats(),
                System.nanoTime() - prepareStarted, computedNormally ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
        }
        switch (computation) {
            case LandmassPreparation.Computed computed -> {
                computed(input, report, plan.initialLattice(), computed);
                report.add("unownedSeam", GSON.toJsonTree(unownedSeam(solveInput.get(), computed.stored())));
                var context = GeneratorContext.makeUncached(preset, noises, (int) input.seed(), TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null);
                try {
                    report.addProperty("phase", "uncoveredLandAudit");
                    report.addProperty("uncoveredLandAuditStatus", "NO_RESULT");
                    UncoveredLandAudit.Result observation = UncoveredLandAudit.measure(context, computed.descriptor(), computed.lattice(), work::cancelled);
                    recordCoverage(report, observation);
                    requireCoverage(observation);
                    report.addProperty("phase", "edgeSeam");
                    report.addProperty("edgeSeamStatus", "NO_RESULT");
                    Map<String, Object> edge = StageJ5DivideSeamProbe.edgeAudit(context, computed.lattice(), computed.stored(), null);
                    report.add("edgeSeam", GSON.toJsonTree(edge));
                    report.addProperty("edgeSeamStatus", "MEASURED");
                    requireBoundaryChannels((Map<?, ?>) computed.coreResult().statistics.get("12_partition"));
                    var regions = (Map<?, ?>) edge.get("regions");
                    var join = (Map<?, ?>) regions.get("joinEdgeAndOneInside");
                    if (((Number) join.get("nonfiniteSamples")).longValue() != 0
                        || ((Number) join.get("maxAbsSamePointHeightDifference")).doubleValue() != 0.0) {
                        throw new IllegalStateException(input.caseId() + ": final lattice edge does not meet base RTF terrain");
                    }
                } catch (CancellationException cancelled) {
                    report.addProperty("outcome", "CANCELLED");
                    report.addProperty("cancelledStage", report.get("phase").getAsString());
                    throw cancelled;
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                } finally {
                    context.close();
                }
                report.addProperty("phase", "complete");
            }
            case LandmassPreparation.Cancelled cancelled -> cancelled(report, cancelled);
            case LandmassPreparation.Refused refused -> {
                refused(report, refused);
                requireRepresentableSubgrid(refused);
                if (refused.kind() == LandmassPreparation.FailureKind.LAND_EXCLUDED && refused.preparation() != null
                    && refused.preparation().excludedNodes() > 0) {
                    throw new IllegalStateException(input.caseId() + ": core excluded " + refused.preparation().excludedNodes() + " LAND nodes");
                }
            }
        }
    }

    private static void requireRepresentableSubgrid(LandmassPreparation.Refused refusal) {
        var fine = refusal.fineDiscovery();
        if (fine != null && fine.reason() == CanonicalLandmassResolver.IncompleteReason.RAW_ISLET_WITHOUT_FIXED_ANCHOR) {
            throw new IllegalStateException("Closed raw-only LAND meets the D7 threshold without a fixed-grid anchor at " + fine.x() + ", " + fine.z());
        }
    }

    static void initializeDiagnostics(JsonObject report) {
        for (String field : List.of("partition", "unownedSeam", "uncoveredLandAudit", "edgeSeam", "resolveGeodesic", "prepareGeodesic", "resolveApiGeodesic", "geometryArtifacts", "subgrid")) report.remove(field);
        report.addProperty("partitionStatus", "NOT_RUN");
        report.addProperty("uncoveredLandAuditStatus", "NOT_RUN");
        report.addProperty("edgeSeamStatus", "NOT_RUN");
        report.addProperty("subgridStatus", "NOT_RUN");
        report.addProperty("subgridRiverOver64Assessment", "NOT_RUN");
        report.addProperty("resolveGeodesicStatus", "NOT_RUN");
        report.addProperty("prepareGeodesicStatus", "NOT_RUN");
        report.addProperty("geodesicCacheScope", "Fresh per census row; shared by resolve and compute in that row");
        report.addProperty("geodesicCostSemantics", geodesicCostSemantics());
        report.addProperty("coarseIdentityVersion", LandmassKind.COARSE.identityVersion());
        report.addProperty("fineOnlyIdentityVersion", LandmassKind.FINE_ONLY.identityVersion());
        report.addProperty("ownershipRule", "FIXED16_LAND_GEODESIC_SIGNED_COARSE_SOURCE_TIES");
    }

    static void recordSubgrid(JsonObject report, LandmassPreparation.SubgridStats stats) {
        if (stats == null) {
            report.addProperty("subgridStatus", "MISSING_UNEXPECTED");
            throw new IllegalStateException("Computed result has no final subgrid statistics");
        }
        report.add("subgrid", GSON.toJsonTree(stats));
        if (stats.reattachedPoints() < 0 || stats.unrepresentedMisses() < 0 || stats.maximumSteps() < 0 || stats.maximumSteps() > 64
            || stats.connectedBeyondLimit() < 0 || stats.connectedBeyondLimit() > stats.unrepresentedMisses()
            || stats.reattachedPoints() == 0 && stats.maximumSteps() != 0 || stats.reattachedPoints() > 0 && stats.maximumSteps() == 0) {
            report.addProperty("subgridStatus", "INVALID_FINAL_STATS");
            throw new IllegalStateException("Invalid final D12 attachment counters: " + stats);
        }
        report.addProperty("subgridStatus", "MEASURED_FINAL_ACCEPTED_LATTICE");
        report.addProperty("subgridRiverOver64Assessment", stats.connectedBeyondLimit() == 0
            ? "NO_CONNECTED_OVER_LIMIT_ON_FINAL_LATTICE" : "CONNECTED_LAND_ONLY_RIVER_NOT_PROVEN");
        report.addProperty("subgridCountScope", "Owned positive attachments on this row's final solver lattice only; direct0, growth copies and discarded retries are excluded. Do not sum qualities as unique world points.");
        report.addProperty("subgridStepUnits", "one raw block-level four-neighbour LAND step; inclusive production cap64");
        report.addProperty("subgridMissInterpretation", "Unattached points are closed or have proven connectivity beyond the attachment limit. Connectivity alone does not identify river land.");
    }

    static String geodesicCostSemantics() {
        return "Serial shared-cache counter deltas: resolve surrounds resolve(); prepare surrounds compute(), including attachment/sampling misses. "
            + "EngineMillis=(discoveryNanos+multisourceNanos)/1e6 only. OwnershipInclusiveNanos nests dependent-region work and MUST NOT be added to engine phases. "
            + "CallWallMillis is the whole API call, not just field construction. Zero builds is measured reuse/no new build, never zero wall time. "
            + "apiPrepareGeodesicMillis is the API's main geometry-prepare subset; coverage stays inside sample, and all compute phase times stay inside apiComputeMillis. "
            + "Separate coverage/seam validation after compute is outside these production-call deltas.";
    }

    static Map<String, Object> geodesicObservation(CanonicalLandmassResolver.SharedCache.Stats before,
                                                  CanonicalLandmassResolver.SharedCache.Stats after, long wallNanos, String status) {
        long builds = difference(before.buildCount(), after.buildCount());
        long tests = difference(before.samples(), after.samples());
        long discovery = difference(before.discoveryNanos(), after.discoveryNanos());
        long multisource = difference(before.multisourceNanos(), after.multisourceNanos());
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("status", status);
        result.put("regionsBuilt", builds); result.put("landTests", tests);
        result.put("discoveryNanos", discovery); result.put("multisourceNanos", multisource);
        result.put("engineMillis", (discovery + (double) multisource) / 1_000_000.0);
        result.put("ownershipBuilds", difference(before.ownershipBuildCount(), after.ownershipBuildCount()));
        result.put("ownershipInclusiveNanos", difference(before.ownershipNanos(), after.ownershipNanos()));
        result.put("callWallMillis", wallNanos / 1_000_000.0);
        return result;
    }

    private static long difference(long before, long after) {
        if (after < before) throw new IllegalStateException("Geodesic counters moved backwards or changed cache scope");
        return after - before;
    }

    private static final List<String> GEODESIC_SUFFIXES = List.of("Status", "RegionsBuilt", "LandTests", "DiscoveryNanos", "MultisourceNanos",
        "EngineMillis", "OwnershipBuilds", "OwnershipInclusiveNanos", "CallWallMillis");

    static List<String> withGeodesicColumns(List<String> existing) {
        List<String> result = new ArrayList<>(existing);
        for (String phase : List.of("resolve", "prepare")) for (String suffix : GEODESIC_SUFFIXES) result.add(phase + "Geodesic" + suffix);
        return List.copyOf(result);
    }

    static void initializeGeodesicColumns(Map<String, Object> row) {
        row.put("resolveGeodesicStatus", "NOT_RUN"); row.put("prepareGeodesicStatus", "NOT_RUN");
    }

    static void recordGeodesicColumns(Map<String, Object> row, String phase, Map<String, Object> observation) {
        for (String suffix : GEODESIC_SUFFIXES) {
            String key = Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1);
            row.put(phase + "Geodesic" + suffix, observation.get(key));
        }
    }

    private static void recordGeodesic(JsonObject row, String phase, Map<String, Object> observation) {
        row.add(phase + "Geodesic", GSON.toJsonTree(observation));
        row.addProperty(phase + "GeodesicStatus", observation.get("status").toString());
    }

    static List<Map<String, Object>> geometryArtifacts(LandmassPreparation.Computed result) {
        List<Map<String, Object>> artifacts = new ArrayList<>();
        for (var artifact : result.geometryArtifacts()) {
            var region = artifact.region();
            artifacts.add(Map.of("key", artifact.key().fingerprint().value(), "semanticVersion", artifact.key().semanticVersion(),
                "regionAnchorX", region.anchorBlockX(), "regionAnchorZ", region.anchorBlockZ(), "regionNodes", region.nodeCount(),
                "coarseSources", region.coarseSourceCount(), "ownerCount", artifact.ownerCount(), "retainedBytes", artifact.retainedBytes()));
        }
        return List.copyOf(artifacts);
    }

    static void recordUnowned(JsonObject report, LandmassPreparation.UnownedLand unowned) {
        report.addProperty("outcome", "UNOWNED_LAND");
        report.addProperty("resolutionUnownedStatus", unowned.closed() == null ? "SUB16_NO_REPRESENTED_COMPONENT" : "COMPLETE_CLOSED_16_COMPONENT");
        report.addProperty("resolutionObservationScope", "Requested component only; no computed final lattice or window audit");
        if (unowned.closed() == null) {
            report.add("resolutionUnownedComponent", GSON.toJsonTree(null));
        } else {
            var closed = unowned.closed();
            report.add("resolutionUnownedComponent", GSON.toJsonTree(Map.of("canonicalX", closed.canonicalAnchorX(),
                "canonicalZ", closed.canonicalAnchorZ(), "bounds", closed.bounds(), "nodeCount", closed.nodeCount(),
                "areaBlocksSquared", closed.areaBlocksSquared(), "disposition", closed.disposition().name())));
        }
    }

    static void recordCoverage(JsonObject report, UncoveredLandAudit.Result coverage) {
        var observation = GSON.toJsonTree(coverage).getAsJsonObject();
        observation.addProperty("scope", UncoveredLandAudit.SCOPE);
        observation.addProperty("observationMarginBlocks", UncoveredLandAudit.OBSERVATION_MARGIN);
        observation.addProperty("fineOnlyAreaThresholdBlocksSquared", FineLandComponents.AREA_THRESHOLD);
        observation.addProperty("observedUnownedComponentCount", coverage.unownedComponentCount());
        observation.addProperty("observedUnownedAreaBlocksSquared", coverage.unownedAreaBlocksSquared());
        observation.addProperty("largestObservedUnownedAreaBlocksSquared", coverage.largestUnownedAreaBlocksSquared());
        observation.addProperty("observedFineOnlyLandmassCount", coverage.fineOnlyLandmassCount());
        observation.addProperty("observedFineOnlyAreaBlocksSquared", coverage.fineOnlyAreaBlocksSquared());
        observation.add("observedFineOnlyAreasBlocksSquared", GSON.toJsonTree(coverage.fineOnlyAreasBlocksSquared()));
        observation.addProperty("observationCompleted", coverage.observationCompleted());
        observation.addProperty("observedCountsAreLowerBoundsForWindow", !coverage.observationCompleted());
        observation.addProperty("listedComponentsHaveFullClosure", true);
        observation.addProperty("outsideWitnessLimit", 32);
        observation.addProperty("areaUnits", "closed fixed-16 node count * 256; not exact block coastline area");
        report.add("uncoveredLandAudit", observation);
        report.addProperty("uncoveredLandAuditStatus", coverage.observationCompleted() ? "MEASURED" : coverage.status().name());
    }

    static void requireCoverage(UncoveredLandAudit.Result observation) {
        if (observation.coverageViolation()) {
            throw new IllegalStateException("Owned/fine-only LAND observed outside its owner's FINAL lattice: "
                + observation.observedOwnedOutsideFinalNodes() + " fixed-16 sample(s)");
        }
    }

    static void requireBoundaryChannels(Map<?, ?> values) {
        for (String kind : List.of("edge", "foreign")) {
            int count = partitionCount(values, kind + "EndingChannelCount");
            if (!(values.get(kind + "EndingChannels") instanceof List<?> details) || details.size() != count) {
                throw new IllegalStateException("Inconsistent " + kind + "-ending channel details");
            }
            if (count != 0) throw new IllegalStateException(count + " drawn channel(s) end at a " + kind + " divide");
        }
    }

	private static void computed(Case input, JsonObject report, PreparationLattice initialLattice, LandmassPreparation.Computed result) {
		String geometry = geometry(result.lattice());
		String inputHash = result.inputContentHash().value(), storedHash = result.storedFormHash().value();
		int land = result.landNodes(), owned = result.ownership().nodes();
		long storedOwnedLand = countStoredOwnedLand(result.stored());
		report.addProperty("outcome", "COMPUTED");
		report.addProperty("newGeometry", geometry);
		report.addProperty("geometryChanged", changed(input.oldGeometry(), geometry));
		report.addProperty("newInputHash", inputHash);
		report.addProperty("newStoredHash", storedHash);
		report.addProperty("inputHashChanged", changed(input.oldInputHash(), inputHash));
		report.addProperty("storedHashChanged", changed(input.oldStoredHash(), storedHash));
		report.addProperty("newLandNodes", land);
		report.addProperty("newOwnedNodes", owned);
		report.addProperty("landNodeDelta", delta(input.oldLandNodes(), land));
		report.addProperty("ownedNodeDelta", delta(input.oldOwnedNodes(), owned));
		report.addProperty("storedOwnedLandNodes", storedOwnedLand);
		report.addProperty("storedOwnedLandDeltaFromInput", storedOwnedLand - land);
		report.addProperty("coreExcludedNodes", result.coreResult().excludedNodes);
		report.addProperty("growthSteps", result.growthSteps());
		report.addProperty("samplingAttempts", result.samplingAttempts());
		report.addProperty("initialEstimateMatchesFinalLattice", initialLattice.equals(result.lattice()));
		report.addProperty("finalContainsRequestedPoint", result.coversBlock(input.x(), input.z()));
		report.add("timings", GSON.toJsonTree(result.timings()));
		report.addProperty("coverageMillisIsSubsetOfSampleMillis", true);
		report.addProperty("isletDiscoveryMillisIsSeparatePreparePhase", true);
		report.addProperty("apiPrepareGeodesicMillis", result.timings().geodesicMillis());
		report.add("geometryArtifacts", GSON.toJsonTree(geometryArtifacts(result)));
		report.addProperty("geometryArtifactCount", result.geometryArtifacts().size());
		recordSubgrid(report, result.subgrid());

		Object partition = result.coreResult().statistics.get("12_partition");
		if (!(partition instanceof Map<?, ?> values)) {
			report.addProperty("partitionStatus", "MISSING_UNEXPECTED");
			throw new IllegalStateException(input.caseId() + ": OWNED_DIVIDE compute did not return 12_partition diagnostics");
		}
		report.addProperty("partitionStatus", "MEASURED");
		report.add("partition", GSON.toJsonTree(partition));
		int ownedExcluded = partitionCount(values, "ownedLandExcludedNodes");
		if (!result.coversBlock(input.x(), input.z())) throw new IllegalStateException(input.caseId() + ": resolved owned point is outside the FINAL lattice");
		if (storedOwnedLand != land || ownedExcluded != 0 || result.coreResult().excludedNodes != 0) {
			throw new IllegalStateException(input.caseId() + ": owned LAND gate failed (input=" + land + ", output=" + storedOwnedLand
				+ ", ownedExcluded=" + ownedExcluded + ", coreExcluded=" + result.coreResult().excludedNodes + ")");
		}
		if (Boolean.FALSE.equals(changed(input.oldInputHash(), inputHash)) && Boolean.TRUE.equals(changed(input.oldStoredHash(), storedHash))) {
			throw new IllegalStateException(input.caseId() + ": same sampled input hash produced a different stored form");
		}
	}

	/**
	 * Review A delta item 4: the height step between owned LAND and an 8-neighbour UNOWNED_LAND node, which the solver holds at
	 * its own height. Final owned height = base + stored correction; the largest step's site is kept.
	 */
	static Map<String, Object> unownedSeam(HydrologyInput input, StoredForm stored) {
		int w = input.width, h = input.height;
		long pairs = 0, over2 = 0, over4 = 0, over8 = 0, over16 = 0;
		double maxBase = 0, maxFinal = 0;
		Map<String, Object> site = null;
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				int n = z * w + x;
				if (input.nodeKind[n] != HydrologyInput.LAND || input.owned[n] == 0) continue;
				double base = input.baseElevation[n], end = base + storedDz(stored, x, z) * StoredForm.DZ_QUANTUM;
				for (int dz = -1; dz <= 1; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						int xx = x + dx, zz = z + dz;
						if ((dx | dz) == 0 || xx < 0 || zz < 0 || xx >= w || zz >= h || input.nodeKind[zz * w + xx] != HydrologyInput.UNOWNED_LAND) continue;
						double other = input.baseElevation[zz * w + xx];
						double step = Math.abs(end - other);
						pairs++;
						if (step > 2) over2++;
						if (step > 4) over4++;
						if (step > 8) over8++;
						if (step > 16) over16++;
						maxBase = Math.max(maxBase, Math.abs(base - other));
						if (site == null || step > maxFinal) {
							maxFinal = step;
							site = new LinkedHashMap<>();
							site.put("ownedX", input.originX + x * input.spacing);
							site.put("ownedZ", input.originZ + z * input.spacing);
							site.put("unownedX", input.originX + xx * input.spacing);
							site.put("unownedZ", input.originZ + zz * input.spacing);
							site.put("ownedBase", base);
							site.put("ownedFinal", end);
							site.put("unownedBase", other);
						}
					}
				}
			}
		}
		Map<String, Object> seam = new LinkedHashMap<>();
		seam.put("pairs", pairs);
		seam.put("maxAbsBaseStep", maxBase);
		seam.put("maxAbsFinalStep", maxFinal);
		seam.put("finalStepOver2", over2);
		seam.put("finalStepOver4", over4);
		seam.put("finalStepOver8", over8);
		seam.put("finalStepOver16", over16);
		seam.put("seaLevel", input.seaLevel);
		seam.put("site", site);
		return seam;
	}

	private static int storedDz(StoredForm stored, int x, int z) {
		StoredForm.Tile tile = stored.tiles[z / StoredForm.TILE * stored.header.tilesX + x / StoredForm.TILE];
		if (tile == null) return 0;
		return tile.dz[(z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO];
	}

	// The frozen support may be OWNED and OUTSIDE at once. Count it, but never the overlapping tile aprons or OCEAN.
	private static long countStoredOwnedLand(StoredForm stored) {
		long count = 0;
		for (StoredForm.Tile tile : stored.tiles) {
			if (tile == null) continue;
			int width = Math.min(StoredForm.TILE, stored.header.width - tile.tx * StoredForm.TILE);
			int height = Math.min(StoredForm.TILE, stored.header.height - tile.tz * StoredForm.TILE);
			for (int z = 0; z < height; z++) {
				int start = (z + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
				for (int x = 0; x < width; x++) {
					if ((tile.flags[start + x] & (StoredForm.OWNED | StoredForm.OCEAN)) == StoredForm.OWNED) count++;
				}
			}
		}
		return count;
	}

	private static int partitionCount(Map<?, ?> values, String key) {
		if (values.get(key) instanceof Integer count && count >= 0) return count;
		throw new IllegalStateException("Invalid core 12_partition count: " + key);
	}

	private static void refused(JsonObject report, LandmassPreparation.Refused failure) {
		report.addProperty("outcome", "REFUSED");
		report.add("refusal", GSON.toJsonTree(failure));
	}

	private static void cancelled(JsonObject report, LandmassPreparation.Cancelled failure) {
		report.addProperty("outcome", "CANCELLED");
		report.addProperty("cancelledStage", failure.stage().name());
	}

	private static String geometry(PreparationLattice lattice) {
		return lattice.originX() + ":" + lattice.originZ() + ":" + lattice.spacing() + ":" + lattice.width() + ":" + lattice.height() + ":" + lattice.enclosed();
	}

	private static Boolean changed(String before, String after) {
		return before == null ? null : !before.equalsIgnoreCase(after);
	}

	private static Integer delta(Integer before, int after) {
		return before == null ? null : after - before;
	}

	private static void write(BufferedWriter writer, JsonObject report) throws IOException {
		writer.write(GSON.toJson(report));
		writer.newLine();
		writer.flush();
	}

	private static JsonElement readJson(Path path) throws IOException {
		try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			return JsonParser.parseReader(reader);
		}
	}

	private static List<Case> selection(JsonElement json) {
		if (!json.isJsonArray() || json.getAsJsonArray().size() != ROWS) throw new IllegalArgumentException("Expected exactly " + ROWS + " census rows");
		List<Case> chosen = new ArrayList<>(ROWS);
		var seen = new HashSet<String>();
		for (JsonElement element : json.getAsJsonArray()) {
			try {
				var row = element.getAsJsonObject();
				var id = text(row, "caseId", false);
				var preset = text(row, "preset", false);
				var quality = FluvialQuality.valueOf(text(row, "quality", false));
				if (id.isBlank() || !seen.add(id)) throw new IllegalArgumentException("Empty or duplicate caseId: " + id);
				if (!preset.equals("owner") && !preset.equals("default")) throw new IllegalArgumentException("Unexpected preset: " + preset);
				if (quality != FluvialQuality.DRAFT && quality != FluvialQuality.FAST) throw new IllegalArgumentException("Unexpected quality: " + quality);
				chosen.add(new Case(row, id, preset, field(row, "seed", true, false).getAsBigDecimal().longValueExact(),
					quality, field(row, "x", true, false).getAsBigDecimal().intValueExact(), field(row, "z", true, false).getAsBigDecimal().intValueExact(),
					oldCount(row, "oldCoarseNodes"), text(row, "oldStoredHash", true), text(row, "oldInputHash", true),
					text(row, "oldDomainId", true), text(row, "oldGeometry", true), oldCount(row, "oldLandNodes"), oldCount(row, "oldOwnedNodes")));
			} catch (RuntimeException invalid) {
				throw new IllegalArgumentException("Invalid selection row " + (chosen.size() + 1) + ": " + invalid.getMessage(), invalid);
			}
		}
		return List.copyOf(chosen);
	}

	static List<Case> selectCases(List<Case> all, String onlyCase) {
		if (onlyCase == null) return all;
		List<Case> selected = all.stream().filter(row -> row.caseId().equals(onlyCase)).toList();
		if (selected.size() != 1) throw new IllegalArgumentException("Expected exactly one matching caseId: " + onlyCase);
		return selected;
	}

	private static Integer oldCount(JsonObject row, String key) {
		var value = field(row, key, true, true);
		if (value == null) return null;
		int count = value.getAsBigDecimal().intValueExact();
		if (count < 0) throw new IllegalArgumentException("Negative " + key);
		return count;
	}

	private static String text(JsonObject row, String key, boolean nullable) {
		var value = field(row, key, false, nullable);
		return value == null ? null : value.getAsString();
	}

	private static JsonPrimitive field(JsonObject row, String key, boolean numeric, boolean nullable) {
		var value = row.get(key);
		if (nullable && value != null && value.isJsonNull()) return null;
		if (!(value instanceof JsonPrimitive primitive) || !(numeric ? primitive.isNumber() : primitive.isString())) {
			throw new IllegalArgumentException("Expected " + (numeric ? "numeric " : "string ") + key);
		}
		return primitive;
	}

	record Case(JsonObject source, String caseId, String preset, long seed, FluvialQuality quality, int x, int z,
		Integer oldCoarseNodes, String oldStoredHash, String oldInputHash, String oldDomainId, String oldGeometry, Integer oldLandNodes, Integer oldOwnedNodes) {
	}

	private record Stop(String exception, String message) {
	}

	private record InputContract(BoundaryMode boundaryMode, int sampledInputFingerprintVersion) {
	}
}
