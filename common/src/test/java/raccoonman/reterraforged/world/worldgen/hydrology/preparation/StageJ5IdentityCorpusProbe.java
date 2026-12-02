package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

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
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/** Manual D11 COARSE_ONLY identity corpus and construction telemetry, not a throughput or whole-world coverage proof. */
public final class StageJ5IdentityCorpusProbe {
	private static final Gson GSON = new GsonBuilder().serializeNulls().create();
	private static final int STARTS = 20;
	private static final int WORKERS = 16;
	private static final int BUDGET = 1_000_000;
	private static final int COARSE = CanonicalLandmassResolver.COARSE_SPACING;
	private static final int LOCAL_WINDOW_RADIUS = 768;
	private static final List<FluvialQuality> QUALITIES = List.of(FluvialQuality.DRAFT, FluvialQuality.BALANCED);
	private static final List<String> COLUMNS = StageJ5CanonicalCensusProbe.withGeodesicColumns(List.of("caseId", "preset", "seed", "mode", "startIndex", "x", "z", "selectionReasons",
		"quality", "workers", "phase", "outcome", "computeInvoked", "descriptorMatch", "descriptorDifferences", "domainId", "domainContentHash",
		"identityKind", "identityVersion", "identitySpacing", "coarseNodes",
		"initialLattice", "finalLattice", "growthSteps", "samplingAttempts", "landNodes", "ownedNodes", "excludedNodes", "storedOwnsStart",
		"inputContentHash", "storedFormHash", "inputHashMatch", "storedHashMatch", "hashReferenceStart", "refusal", "cancelledStage", "exception",
		"resolveObservationId", "resolveCostAccounting", "apiResolveMillis", "resolveApiGeodesic", "apiPrepareGeodesicMillis",
		"sampleMillis", "coverageMillis", "isletDiscoveryMillis", "solveMillis", "finishMillis", "apiComputeMillis", "geometryArtifactCount", "geometryArtifacts"));

	private StageJ5IdentityCorpusProbe() {}

	public static void main(String[] args) throws IOException {
		if (args.length != 4) throw new IllegalArgumentException(
			"StageJ5IdentityCorpusProbe <selection.json> <owner.json> <fresh-output-dir> <resolve|full|budget-parity>");
		Mode mode = Mode.parse(args[3]);
		var cases = readSelection(readJson(Path.of(args[0])));
		if (cases.isEmpty() || mode != Mode.BUDGET_PARITY && cases.size() != 6) {
			throw new IllegalArgumentException("resolve/full require six landmasses; budget-parity requires at least one");
		}
		JsonElement ownerJson = readJson(Path.of(args[1]));
		Path output = Path.of(args[2]).toAbsolutePath().normalize();
		Files.createDirectory(output);
		writeJson(output.resolve("manifest.json"), Map.of("mode", mode.label, "cases", cases, "startsPerCase", STARTS,
			"namedQualities", QUALITIES, "namedWorkers", WORKERS, "budgetParity", "two distinct starts, each at 1 and 16 workers, Budget(1000000)",
			"scope", "COARSE_ONLY functional identity and explicitly in-bounds starts. DRAFT/BALANCED and worker/hash obligations are unchanged. Fine-only twenty-start coverage is not claimed.",
			"coverageRule", "D6 growing coverage and D7 whole islets remain; D11 geodesic ownership selects starts. Initial boxes only bound this selector, not ownership. Full coverage/channel census is NOT_RUN here.",
			"identityRule", identityRule(),
			"presetHandling", "Fresh per-case preset; hydrologyMode set to REALISTIC before creating its stable API snapshot."));
		TestContexts.bootstrapMinecraft();
		Preset owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, ownerJson).getOrThrow();
		var summaries = new ArrayList<Map<String, Object>>();
		try (var rows = new Outputs(output)) {
			for (int i = 0; i < cases.size(); i++) summaries.add(runCase(cases.get(i), i + 1, owner, mode, output, rows));
		}
		long distinct = summaries.stream().map(summary -> summary.get("domainId")).filter(java.util.Objects::nonNull).distinct().count();
		boolean passed = distinct == cases.size() && summaries.stream().allMatch(summary -> Boolean.TRUE.equals(summary.get("passed")));
		String storedGate = mode == Mode.RESOLVE ? "NOT_RUN" : summaries.stream().allMatch(summary -> "PASS".equals(summary.get("storedHashGate"))) ? "PASS" : "FAIL_OR_INCOMPLETE";
		String selectedOwnershipGate = mode == Mode.RESOLVE ? "NOT_RUN" : summaries.stream().allMatch(summary -> "PASS".equals(summary.get("selectedStartOwnershipGate"))) ? "PASS" : "FAIL_OR_INCOMPLETE";
		writeJson(output.resolve("summary.json"), Map.of("mode", mode.label, "passed", passed, "cases", summaries,
			"distinctLandmasses", distinct,
			"storedHashGate", storedGate, "selectedStartOwnershipGate", selectedOwnershipGate,
			"identityRule", identityRule(),
			"coverageAndForeignChannelGate", "NOT_RUN: this corpus tests identity from twenty eligible starts, not coverage or channel endpoints"));
		System.out.printf("J5_IDENTITY_CORPUS_COMPLETE mode=%s cases=%d passed=%s storedHashGate=%s output=%s%n",
			mode.label, cases.size(), passed, storedGate, output);
		if (!passed) throw new AssertionError("The corpus has refused, failed or incomplete rows; inspect rows.jsonl and case summaries");
	}

	private static Map<String, Object> runCase(Case input, int ordinal, Preset owner, Mode mode, Path output, Outputs sink) throws IOException {
		var observed = new ArrayList<Map<String, Object>>();
		var summary = new LinkedHashMap<String, Object>();
		summary.put("caseId", input.caseId());
		summary.put("mode", mode.label);
		summary.put("eligibility", "COARSE_ONLY");
		summary.put("expectedRows", mode == Mode.BUDGET_PARITY ? 4 : STARTS * QUALITIES.size());
		summary.put("startResolveCalls", 0);
		String prefix = "case-" + String.format(java.util.Locale.ROOT, "%02d", ordinal);
		String phase = "baseline-resolve";
		try {
			Preset preset = input.preset().equals("owner") ? owner.copy() : TestContexts.preset();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			var noises = TestContexts.noise(preset);
			var preparation = new LandmassPreparation(preset, noises, input.seed());
			summary.put("geodesicCacheScope", "One shared preparation topology across baseline, selection and all starts/qualities in this case");
			summary.put("baselineResolveCalls", 1);
			var baselineBefore = preparation.topology().stats();
			long baselineStarted = System.nanoTime();
			LandmassPreparation.Resolution baselineOutcome;
			boolean baselineNormal = false;
			try {
				baselineOutcome = preparation.resolve(new BlockPos(input.x(), 0, input.z()), work(1));
				baselineNormal = true;
			} finally {
				summary.put("baselineResolveGeodesic", StageJ5CanonicalCensusProbe.geodesicObservation(baselineBefore,
					preparation.topology().stats(), System.nanoTime() - baselineStarted, baselineNormal ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
			}
			if (!(baselineOutcome instanceof LandmassPreparation.Resolved resolved)) {
				var failed = baseRow(input, mode, null, "", 1);
				failed.put("phase", phase);
				outcome(failed, baselineOutcome);
				emit(sink, observed, failed);
			} else {
				HydrologyDomainDescriptor baseline = resolved.descriptor();
				summary.put("baselineResolveApiGeodesic", resolved.geodesic());
				summary.put("baselineApiResolveMillis", resolved.elapsedMillis());
				summary.put("domainId", baseline.id().value());
				summary.put("identityKind", baseline.canonicalKind().map(Enum::name).orElse("UNSUPPORTED"));
				summary.put("identityVersion", baseline.algorithmVersion());
				writeJson(output.resolve(prefix + "-descriptor.json"), descriptorJson(baseline));
				phase = "coarse-eligibility";
				requireCoarseDescriptor(baseline);
				phase = "start-selection";
				Selection selection;
				var selectionBefore = preparation.topology().stats();
				long selectionStarted = System.nanoTime();
				boolean selectionNormal = false;
				GeneratorContext context = GeneratorContext.makeUncached(preset, noises, (int) input.seed(), 3, 0, 2, null);
				try {
					var terrain = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
					Graph graph = graph(baseline.coarseLandMask(), exactConnections(baseline, terrain));
					var planned = new ArrayList<PreparationLattice>();
					var selectionPlans = new LinkedHashMap<String, Object>();
					summary.put("selectionPlans", selectionPlans);
					for (FluvialQuality quality : QUALITIES) {
						var planning = preparation.plan(baseline, new LandmassPreparation.Named(quality));
						if (planning instanceof LandmassPreparation.Plan plan) {
							planned.add(plan.initialLattice());
							selectionPlans.put(quality.name(), Map.of("outcome", "PLANNED", "initialLattice", plan.initialLattice()));
						} else selectionPlans.put(quality.name(), planning);
					}
					selection = select(baseline, graph, terrain, new Point(input.x(), input.z()), planned, preparation.topology());
					selectionNormal = true;
				} finally {
					summary.put("startSelectionGeodesic", StageJ5CanonicalCensusProbe.geodesicObservation(selectionBefore,
						preparation.topology().stats(), System.nanoTime() - selectionStarted, selectionNormal ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
					context.close();
				}
				writeJson(output.resolve(prefix + "-selection.json"), selection);
				summary.put("selectedStarts", selection.starts().size());
				summary.put("neckEvidence", selection.neck());
				var references = new HashMap<String, Hashes>();
				if (mode == Mode.BUDGET_PARITY) {
					Start first = selection.starts().getFirst();
					Start second = selection.starts().stream().filter(start -> start.index() != first.index())
						.max(Comparator.comparingLong(start -> distance(first.point(), start.point()))).orElseThrow();
					summary.put("executedStartIndices", List.of(first.index(), second.index()));
					for (Start start : List.of(first, second)) {
						for (int workers : new int[] {1, 16}) {
							summary.put("startResolveCalls", (int) summary.get("startResolveCalls") + 1);
							ResolutionRow resolution = resolve(input, mode, start, workers, preparation, baseline);
							var row = new LinkedHashMap<>(resolution.row());
							row.put("quality", "BUDGET_1000000");
							if (resolution.descriptor() != null) computeRow(preparation, resolution.descriptor(), baseline,
								new LandmassPreparation.Budget(BUDGET), workers, start, row, references);
							emit(sink, observed, row);
						}
					}
				} else {
					summary.put("executedStartIndices", selection.starts().stream().map(Start::index).toList());
					for (Start start : selection.starts()) {
						summary.put("startResolveCalls", (int) summary.get("startResolveCalls") + 1);
						ResolutionRow resolution = resolve(input, mode, start, WORKERS, preparation, baseline);
						for (FluvialQuality quality : QUALITIES) {
							var row = new LinkedHashMap<>(resolution.row());
							row.put("quality", quality.name());
							row.put("resolveCostAccounting", quality == QUALITIES.getFirst());
							if (resolution.descriptor() != null) {
								var rule = new LandmassPreparation.Named(quality);
								if (mode == Mode.RESOLVE) planRow(preparation, resolution.descriptor(), rule, row);
								else computeRow(preparation, resolution.descriptor(), baseline, rule, WORKERS, start, row, references);
							}
							emit(sink, observed, row);
						}
					}
				}
			}
		} catch (RuntimeException | ReflectiveOperationException | AssertionError failure) {
			var row = baseRow(input, mode, null, "", 0);
			row.put("phase", phase);
			exception(row, failure);
			emit(sink, observed, row);
		}
		boolean complete = observed.size() == (int) summary.get("expectedRows");
		boolean descriptors = complete && observed.stream().allMatch(row -> Boolean.TRUE.equals(row.get("descriptorMatch")));
		boolean planned = complete && observed.stream().allMatch(row -> row.containsKey("initialLattice"));
		boolean computed = complete && observed.stream().allMatch(row -> "COMPUTED".equals(row.get("outcome")));
		boolean hashes = computed && observed.stream().allMatch(row -> Boolean.TRUE.equals(row.get("inputHashMatch"))
			&& Boolean.TRUE.equals(row.get("storedHashMatch")));
		boolean ownedStarts = computed && observed.stream().allMatch(row -> Boolean.TRUE.equals(row.get("storedOwnsStart"))
			&& row.get("excludedNodes") instanceof Number count && count.longValue() == 0);
		summary.put("actualRows", observed.size());
		summary.put("computeCalls", observed.stream().filter(row -> Boolean.TRUE.equals(row.get("computeInvoked"))).count());
		summary.put("descriptorGate", descriptors);
		summary.put("planningGate", planned);
		summary.put("storedHashGate", mode == Mode.RESOLVE ? "NOT_RUN" : hashes ? "PASS" : "FAIL_OR_INCOMPLETE");
		summary.put("outcomes", observed.stream().collect(Collectors.groupingBy(row -> String.valueOf(row.get("outcome")), TreeMap::new, Collectors.counting())));
		summary.put("storedUnownedStartRows", observed.stream().filter(row -> Boolean.FALSE.equals(row.get("storedOwnsStart"))).count());
		summary.put("storedUnownedStartCoordinates", observed.stream().filter(row -> Boolean.FALSE.equals(row.get("storedOwnsStart")))
			.map(row -> Map.of("x", row.get("x"), "z", row.get("z"), "quality", row.get("quality"), "startIndex", row.get("startIndex"))).toList());
		summary.put("selectedStartOwnershipGate", mode == Mode.RESOLVE ? "NOT_RUN" : ownedStarts ? "PASS" : "FAIL_OR_INCOMPLETE");
		summary.put("geodesicCounterTotals", geodesicTotals(summary, observed));
		summary.put("passed", descriptors && planned && (mode == Mode.RESOLVE || hashes && ownedStarts));
		writeJson(output.resolve(prefix + "-summary.json"), summary);
		System.out.printf("J5_IDENTITY_CASE %s mode=%s rows=%d passed=%s%n", input.caseId(), mode.label, observed.size(), summary.get("passed"));
		return summary;
	}

	private static ResolutionRow resolve(Case input, Mode mode, Start start, int workers, LandmassPreparation preparation,
		HydrologyDomainDescriptor baseline) {
		var row = baseRow(input, mode, start, "", workers);
		row.put("phase", "resolve");
		row.put("resolveObservationId", input.caseId() + ":start-" + start.index() + ":workers-" + workers);
		row.put("resolveCostAccounting", true);
		var before = preparation.topology().stats();
		long started = System.nanoTime();
		long callNanos = 0;
		boolean normal = false;
		try {
			var resolution = preparation.resolve(new BlockPos(start.point().x(), 0, start.point().z()), work(workers));
			callNanos = System.nanoTime() - started;
			normal = true;
			if (resolution instanceof LandmassPreparation.Resolved resolved) {
				row.put("apiResolveMillis", resolved.elapsedMillis());
				row.put("resolveApiGeodesic", resolved.geodesic());
				row.put("identityKind", resolved.descriptor().canonicalKind().map(Enum::name).orElse("UNSUPPORTED"));
				row.put("identityVersion", resolved.descriptor().algorithmVersion());
				row.put("identitySpacing", resolved.descriptor().coarseSpacing());
				requireCoarseDescriptor(resolved.descriptor());
				var differences = descriptorDifferences(baseline, resolved.descriptor());
				row.put("descriptorMatch", differences.isEmpty());
				row.put("descriptorDifferences", differences);
				row.put("domainId", resolved.descriptor().id().value());
				row.put("domainContentHash", hex(resolved.descriptor().contentHash()));
				row.put("coarseNodes", resolved.descriptor().coarseLandMask().length);
				row.put("outcome", "RESOLVED");
				return new ResolutionRow(row, resolved.descriptor());
			}
			outcome(row, resolution);
		} catch (RuntimeException | AssertionError failure) {
			exception(row, failure);
		} finally {
			StageJ5CanonicalCensusProbe.recordGeodesicColumns(row, "resolve", StageJ5CanonicalCensusProbe.geodesicObservation(before,
				preparation.topology().stats(), normal ? callNanos : System.nanoTime() - started, normal ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
		}
		return new ResolutionRow(row, null);
	}

	private static LandmassPreparation.Plan planRow(LandmassPreparation preparation, HydrologyDomainDescriptor descriptor,
		LandmassPreparation.QualityRule rule, Map<String, Object> row) {
		row.put("phase", "plan");
		try {
			var planned = preparation.plan(descriptor, rule);
			if (planned instanceof LandmassPreparation.Plan plan) {
				row.put("initialLattice", plan.initialLattice());
				row.put("outcome", "PLANNED");
				return plan;
			}
			outcome(row, planned);
		} catch (RuntimeException | AssertionError failure) {
			exception(row, failure);
		}
		return null;
	}

	// Only hashes and small metadata leave this method; no Computed, StoredForm, core arrays or reader is retained for the next row.
	private static void computeRow(LandmassPreparation preparation, HydrologyDomainDescriptor descriptor, HydrologyDomainDescriptor baseline,
		LandmassPreparation.QualityRule rule, int workers, Start start, Map<String, Object> row, Map<String, Hashes> references) {
		var plan = planRow(preparation, descriptor, rule, row);
		if (plan == null) return;
		row.put("phase", "compute");
		var before = preparation.topology().stats();
		long started = System.nanoTime();
		long callNanos = 0;
		boolean normal = false;
		try {
			row.put("computeInvoked", true);
			var computation = preparation.compute(plan, work(workers));
			callNanos = System.nanoTime() - started;
			normal = true;
			if (computation instanceof LandmassPreparation.Computed computed) {
				var differences = descriptorDifferences(baseline, computed.descriptor());
				if (!differences.isEmpty()) {
					row.put("descriptorMatch", false);
					row.put("descriptorDifferences", differences);
				}
				String input = computed.inputContentHash().value(), stored = computed.storedFormHash().value();
				Hashes reference = references.computeIfAbsent(String.valueOf(row.get("quality")), ignored -> new Hashes(input, stored, start.index()));
				row.put("outcome", "COMPUTED");
				row.put("finalLattice", computed.lattice());
				row.put("growthSteps", computed.growthSteps());
				row.put("samplingAttempts", computed.samplingAttempts());
				row.put("landNodes", computed.landNodes());
				row.put("ownedNodes", computed.ownership().nodes());
				row.put("excludedNodes", computed.coreResult().excludedNodes);
				row.put("storedOwnsStart", computed.ownership().owns(start.point().x(), start.point().z()));
				row.put("inputContentHash", input);
				row.put("storedFormHash", stored);
				row.put("inputHashMatch", input.equals(reference.input()));
				row.put("storedHashMatch", stored.equals(reference.stored()));
				row.put("hashReferenceStart", reference.startIndex());
				row.put("apiPrepareGeodesicMillis", computed.timings().geodesicMillis());
				row.put("sampleMillis", computed.timings().sampleMillis());
				row.put("coverageMillis", computed.timings().coverageMillis());
				row.put("isletDiscoveryMillis", computed.timings().isletDiscoveryMillis());
				row.put("solveMillis", computed.timings().solveMillis());
				row.put("finishMillis", computed.timings().finishMillis());
				row.put("apiComputeMillis", computed.timings().totalMillis());
				row.put("geometryArtifactCount", computed.geometryArtifacts().size());
				row.put("geometryArtifacts", StageJ5CanonicalCensusProbe.geometryArtifacts(computed));
			} else outcome(row, computation);
		} catch (RuntimeException | AssertionError failure) {
			exception(row, failure);
		} finally {
			StageJ5CanonicalCensusProbe.recordGeodesicColumns(row, "prepare", StageJ5CanonicalCensusProbe.geodesicObservation(before,
				preparation.topology().stats(), normal ? callNanos : System.nanoTime() - started, normal ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
		}
	}

	static Map<String, Object> geodesicTotals(Map<String, Object> summary, List<Map<String, Object>> rows) {
		String[] fields = {"regionsBuilt", "landTests", "discoveryNanos", "multisourceNanos", "ownershipBuilds", "ownershipInclusiveNanos"};
		long[] totals = new long[fields.length];
		int observations = 0;
		for (String key : List.of("baselineResolveGeodesic", "startSelectionGeodesic")) {
			if (summary.get(key) instanceof Map<?, ?> values && accumulate(totals, fields, values, "")) observations++;
		}
		Set<String> resolves = new HashSet<>();
		for (Map<String, Object> row : rows) {
			if (row.get("resolveObservationId") instanceof String id && resolves.add(id)
				&& accumulate(totals, fields, row, "resolveGeodesic")) observations++;
			if (accumulate(totals, fields, row, "prepareGeodesic")) observations++;
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("status", observations == 0 ? "NOT_RUN" : "OBSERVED_DISJOINT_CALL_COUNTER_SUM");
		result.put("counterObservations", observations);
		result.put("distinctStartResolveObservations", resolves.size());
		for (int i = 0; i < fields.length; i++) result.put(fields[i], observations == 0 ? null : totals[i]);
		result.put("engineMillis", observations == 0 ? null : (totals[2] + (double) totals[3]) / 1_000_000.0);
		result.put("accounting", "baseline + selection + unique resolveObservationId + each compute; inclusive ownership time is not added to engine phases");
		return result;
	}

	private static boolean accumulate(long[] totals, String[] fields, Map<?, ?> observation, String prefix) {
		String first = prefix.isEmpty() ? fields[0] : prefix + Character.toUpperCase(fields[0].charAt(0)) + fields[0].substring(1);
		if (!(observation.get(first) instanceof Number)) return false;
		for (int i = 0; i < fields.length; i++) {
			String key = prefix.isEmpty() ? fields[i] : prefix + Character.toUpperCase(fields[i].charAt(0)) + fields[i].substring(1);
			if (!(observation.get(key) instanceof Number value)) throw new IllegalStateException("Incomplete geodesic observation: " + key);
			totals[i] = Math.addExact(totals[i], value.longValue());
		}
		return true;
	}

	static Selection select(HydrologyDomainDescriptor descriptor, Graph graph, TerrainSurfaceSampler terrain, Point requested,
		List<PreparationLattice> namedBoxes) {
		return select(descriptor, graph, terrain, requested, namedBoxes,
			new CanonicalLandmassResolver.SharedCache(descriptor.seed(), descriptor.presetFingerprint()));
	}

	static Selection select(HydrologyDomainDescriptor descriptor, Graph graph, TerrainSurfaceSampler terrain, Point requested,
		List<PreparationLattice> namedBoxes, CanonicalLandmassResolver.SharedCache topology) {
		requireCoarseDescriptor(descriptor);
		NeckAnalysis neck = necks(graph);
		var candidates = new Candidates(descriptor, terrain, namedBoxes, topology);
		var mandatory = new LinkedHashSet<Point>();
		if (!candidates.add(requested, "requested point", false)) throw new IllegalStateException("Requested point is not validated owned LAND inside the explicit corpus bounds");
		mandatory.add(requested);
		for (long node : graph.nodes()) candidates.add(point(node), "coarse component coverage", false);
		if (neck.selected() != null) {
			for (int index : new int[] {neck.selected().sideA(), neck.selected().sideB()}) {
				Point side = point(graph.nodes()[index]);
				if (!candidates.add(side, "opposite side of selected " + neck.selected().kind(), false)) throw new IllegalStateException("Graph neck side failed terrain/ownership validation");
				mandatory.add(side);
			}
		}
		List<Point> coarse = Arrays.stream(graph.nodes()).mapToObj(StageJ5IdentityCorpusProbe::point).toList();
		List<Point> anchors = spread(coarse, Math.min(24, coarse.size()));
		int[] offsets = {-127, -64, -16, -8, -1, 0, 1, 8, 16, 64, 127};
		for (Point anchor : anchors) for (int dx : offsets) for (int dz : offsets) {
			if (dx != 0 || dz != 0) candidates.add((long) anchor.x() + dx, (long) anchor.z() + dz, "fine LAND near spread coarse site", false);
		}
		List<Point> midpoints = graph.edges().stream().map(edge -> midpoint(point(graph.nodes()[edge.a()]), point(graph.nodes()[edge.b()]))).toList();
		var chosenMidpoints = new HashSet<>(spread(midpoints, Math.min(32, midpoints.size())));
		for (Edge edge : graph.edges()) {
			Point a = point(graph.nodes()[edge.a()]), b = point(graph.nodes()[edge.b()]);
			boolean neckEdge = neck.selected() != null && (edge.a() == neck.selected().cutNode() || edge.b() == neck.selected().cutNode());
			if (!neckEdge && !chosenMidpoints.contains(midpoint(a, b))) continue;
			int dx = Integer.signum(b.x() - a.x()), dz = Integer.signum(b.z() - a.z());
			for (int along : new int[] {16, 64, 128, 192, 240}) for (int across : new int[] {0, -16, 16, -32, 32, -64, 64, -128, 128}) {
				candidates.add((long) a.x() + dx * along - dz * across, (long) a.z() + dz * along + dx * across,
					"fine LAND between connected coarse sites " + a + " and " + b, true);
			}
		}
		// A one-site component still needs twenty distinct real fine-LAND points, not twenty copies of its coarse centre.
		for (int radius = 1; radius <= 128 && (candidates.values.size() < STARTS || candidates.fineCount() < 4); radius++) {
			for (Point anchor : anchors) {
				for (int offset = -radius; offset <= radius; offset++) {
					candidates.add((long) anchor.x() + offset, (long) anchor.z() - radius, "dense fine-LAND fallback", false);
					candidates.add((long) anchor.x() + offset, (long) anchor.z() + radius, "dense fine-LAND fallback", false);
					candidates.add((long) anchor.x() - radius, (long) anchor.z() + offset, "dense fine-LAND fallback", false);
					candidates.add((long) anchor.x() + radius, (long) anchor.z() + offset, "dense fine-LAND fallback", false);
				}
			}
		}
		var selected = new ArrayList<>(mandatory);
		while (selected.stream().filter(point -> candidates.values.get(point).fine).count() < 4) {
			Point next = farthest(candidates.values.keySet(), selected, point -> candidates.values.get(point).fine);
			if (next == null) throw new IllegalStateException("Cannot validate four distinct fine-LAND starts; candidates=" + candidates.values.size());
			selected.add(next);
		}
		if (graph.nodes().length > 1) {
			while (selected.stream().filter(point -> candidates.values.get(point).between).count() < 2) {
				Point next = farthest(candidates.values.keySet(), selected, point -> candidates.values.get(point).between);
				if (next == null) throw new IllegalStateException("Cannot validate two fine-LAND points between this component's connected coarse sites");
				selected.add(next);
			}
		}
		while (selected.size() < STARTS) {
			Point next = farthest(candidates.values.keySet(), selected, ignored -> true);
			if (next == null) throw new IllegalStateException("Only " + selected.size() + " distinct validated starts; twenty are required");
			selected.add(next);
		}
		var starts = new ArrayList<Start>();
		for (Point point : selected) {
			Candidate c = candidates.values.get(point);
			starts.add(new Start(starts.size(), point, List.copyOf(c.reasons), c.fine, c.between,
				HydrologyDomainDescriptor.unpackX(c.assigned), HydrologyDomainDescriptor.unpackZ(c.assigned)));
		}
		return new Selection(starts, neck, graph.nodes().length, graph.edges().size(), candidates.values.size(), candidates.rejected,
			"COARSE_ONLY: all starts pass actual terrain LAND, D11 canonical geodesic/whole-islet coarse assignment, descriptor sampling bounds, and every available named initial estimate. "
				+ "These selection bounds are not coverage verdicts. Between-coarse starts are off the coarse grid. Farthest-point fill is spatial coverage, not neck evidence. "
				+ "Single-site components still require twenty distinct starts but have no between-coarse requirement.");
	}

	static void requireCoarseDescriptor(HydrologyDomainDescriptor descriptor) {
		if (descriptor.canonicalKind().orElse(null) != LandmassKind.COARSE) {
			throw new IllegalArgumentException("COARSE_ONLY corpus requires the current coarse identity; got version "
				+ descriptor.algorithmVersion() + " at spacing " + descriptor.coarseSpacing() + ". Fine-only coverage belongs to its separate D7 tests.");
		}
	}

	static Map<String, Object> identityRule() {
		var rule = new LinkedHashMap<String, Object>(Map.of("eligibility", "COARSE_ONLY", "coarseIdentityVersion", LandmassKind.COARSE.identityVersion(),
			"fineOnlyIdentityVersion", LandmassKind.FINE_ONLY.identityVersion(), "coarseSpacing", COARSE,
			"coarseCandidateNeighbors", 8, "localFineNeighbors", 4, "localFineSpacing", CanonicalLandmassResolver.CONNECTION_SPACING,
			"localWindowRadiusBlocks", LOCAL_WINDOW_RADIUS, "edgeOracle", "CanonicalLandmassResolver.Connection.connected"));
		rule.put("ownershipRule", "D11_FIXED16_LAND_GEODESIC_SIGNED_SOURCE_TIES_WITH_D7_WHOLE_ISLETS");
		rule.put("telemetry", StageJ5CanonicalCensusProbe.geodesicCostSemantics());
		rule.put("resolveCostAccounting", "One resolve is repeated in both quality rows; sum only resolveCostAccounting=true or deduplicate resolveObservationId. Baseline and selection costs live in case summary.");
		return rule;
	}

	/** Uses the actual private fixed-resolution connection predicate; an implementation change must fail this probe loudly. */
	static Connection exactConnections(HydrologyDomainDescriptor descriptor, TerrainSurfaceSampler terrain) throws ReflectiveOperationException {
		requireCoarseDescriptor(descriptor);
		var radius = CanonicalLandmassResolver.class.getDeclaredField("WINDOW_RADIUS");
		radius.setAccessible(true);
		if (radius.getInt(null) != LOCAL_WINDOW_RADIUS) throw new IllegalStateException("D10 corpus requires the unchanged 768-block local window");
		Class<?> type = Class.forName(CanonicalLandmassResolver.class.getName() + "$Connection");
		var constructor = type.getDeclaredConstructor(IslandDomainResolver.Request.class);
		var method = type.getDeclaredMethod("connected", long.class, long.class);
		constructor.setAccessible(true);
		method.setAccessible(true);
		Object connection = constructor.newInstance(IslandDomainResolver.Request.create(descriptor.seed(), descriptor.presetFingerprint(),
			descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), terrain));
		return (a, b) -> {
			try {
				return (boolean) method.invoke(connection, a, b);
			} catch (InvocationTargetException wrapped) {
				Throwable cause = wrapped.getCause();
				if (cause instanceof RuntimeException runtime) throw runtime;
				if (cause instanceof Error error) throw error;
				throw new IllegalStateException("Canonical connection failed", cause);
			} catch (ReflectiveOperationException failure) {
				throw new IllegalStateException("Canonical connection reflection failed", failure);
			}
		};
	}

	static Graph graph(long[] mask, Connection connection) {
		Long[] ordered = Arrays.stream(mask).boxed().sorted(NearestCoarseLand::compareSigned).toArray(Long[]::new);
		long[] nodes = new long[ordered.length];
		var indices = new HashMap<Long, Integer>();
		var adjacency = new ArrayList<List<Integer>>();
		for (int i = 0; i < ordered.length; i++) {
			nodes[i] = ordered[i];
			if (indices.put(nodes[i], i) != null) throw new IllegalArgumentException("Duplicate coarse node");
			adjacency.add(new ArrayList<>());
		}
		var edges = new ArrayList<Edge>();
		for (int i = 0; i < nodes.length; i++) {
			int x = HydrologyDomainDescriptor.unpackX(nodes[i]), z = HydrologyDomainDescriptor.unpackZ(nodes[i]);
			// Visit each of the eight-neighbor undirected candidates once; adjacency alone never creates an edge.
			for (long neighbor : new long[] {HydrologyDomainDescriptor.pack(Math.addExact(x, 1), z), HydrologyDomainDescriptor.pack(x, Math.addExact(z, 1)),
				HydrologyDomainDescriptor.pack(Math.addExact(x, 1), Math.addExact(z, 1)), HydrologyDomainDescriptor.pack(Math.addExact(x, 1), Math.subtractExact(z, 1))}) {
				Integer j = indices.get(neighbor);
				if (j != null && connection.connected(nodes[i], nodes[j])) {
					adjacency.get(i).add(j);
					adjacency.get(j).add(i);
					edges.add(new Edge(i, j));
				}
			}
		}
		return new Graph(nodes, adjacency.stream().map(row -> row.stream().mapToInt(Integer::intValue).toArray()).toArray(int[][]::new), edges);
	}

	static NeckAnalysis necks(Graph graph) {
		int size = graph.nodes().length;
		if (size == 0) throw new IllegalArgumentException("Empty component graph");
		int[] discovery = new int[size], low = new int[size], parent = new int[size], subtree = new int[size], cursor = new int[size], stack = new int[size];
		Arrays.fill(parent, -1);
		int tick = 1, top = 0;
		stack[0] = 0;
		discovery[0] = low[0] = 1;
		subtree[0] = 1;
		while (top >= 0) {
			int node = stack[top];
			if (cursor[node] < graph.adjacency()[node].length) {
				int next = graph.adjacency()[node][cursor[node]++];
				if (discovery[next] == 0) {
					parent[next] = node;
					discovery[next] = low[next] = ++tick;
					subtree[next] = 1;
					stack[++top] = next;
				} else if (next != parent[node]) low[node] = Math.min(low[node], discovery[next]);
			} else {
				top--;
				if (parent[node] >= 0) {
					subtree[parent[node]] += subtree[node];
					low[parent[node]] = Math.min(low[parent[node]], low[node]);
				}
			}
		}
		if (tick != size) throw new IllegalStateException("Descriptor mask is disconnected under the actual fixed graph: " + tick + "/" + size);
		Neck selected = null;
		int articulations = 0;
		for (int node = 0; node < size; node++) {
			var parts = new ArrayList<Part>();
			int remaining = size - 1;
			for (int child : graph.adjacency()[node]) if (parent[child] == node && low[child] >= discovery[node]) {
				parts.add(new Part(child, subtree[child]));
				remaining -= subtree[child];
			}
			if (remaining > 0) parts.add(new Part(parent[node], remaining));
			if (parts.size() < 2) continue;
			articulations++;
			parts.sort(Comparator.comparingInt(Part::size).reversed().thenComparingInt(Part::node));
			Neck candidate = new Neck("ARTICULATION_VERTEX_CUT", node, parts.get(0).node(), parts.get(1).node(),
				parts.get(0).size(), parts.get(1).size(), 1, point(graph.nodes()[node]), point(graph.nodes()[parts.get(0).node()]),
				point(graph.nodes()[parts.get(1).node()]), "remove coarse node " + point(graph.nodes()[node]) + "; select two largest disconnected parts");
			if (selected == null || Math.min(candidate.sideASize(), candidate.sideBSize()) > Math.min(selected.sideASize(), selected.sideBSize())) selected = candidate;
		}
		List<Cut> cuts = axisCuts(graph);
		if (selected == null && size == 2 && graph.edges().size() == 1) {
			selected = new Neck("BRIDGE_EDGE_CUT", -1, 0, 1, 1, 1, 1, null, point(graph.nodes()[0]), point(graph.nodes()[1]),
				"the two-site component's single verified edge");
		}
		if (selected == null) {
			for (int i = 0; i < cuts.size(); i++) {
				Cut cut = cuts.get(i);
				int before = i - 1, after = i + 1;
				while (before >= 0 && cuts.get(before).axis().equals(cut.axis()) && cuts.get(before).width() == cut.width()) before--;
				while (after < cuts.size() && cuts.get(after).axis().equals(cut.axis()) && cuts.get(after).width() == cut.width()) after++;
				if (before < 0 || after == cuts.size() || !cuts.get(before).axis().equals(cut.axis()) || !cuts.get(after).axis().equals(cut.axis())
					|| cuts.get(before).width() <= cut.width() || cuts.get(after).width() <= cut.width()) continue;
				Neck candidate = new Neck("BALANCED_AXIS_WAIST", -1, cut.sideA(), cut.sideB(), cut.left(), size - cut.left(), cut.width(),
					null, point(graph.nodes()[cut.sideA()]), point(graph.nodes()[cut.sideB()]),
					cut.axis() + " grid cut after " + cut.coordinate() + "; >=10% of nodes on each side; strictly wider flanks "
						+ cuts.get(before).width() + "/" + cuts.get(after).width());
				if (selected == null || candidate.width() < selected.width() || candidate.width() == selected.width()
					&& Math.min(candidate.sideASize(), candidate.sideBSize()) > Math.min(selected.sideASize(), selected.sideBSize())) selected = candidate;
			}
		}
		return new NeckAnalysis(selected == null ? "NONE_FOUND" : "FOUND", articulations, selected, cuts,
			"Checked eight-neighbor coarse graph; every edge uses the actual four-neighbor 16-block local LAND proof. Articulation width-one cuts ranked by two-part balance; "
				+ "otherwise the narrowest strict two-sided axis-cut local minimum with >=10% of coarse nodes per side. Axis width counts crossing graph edges, not physical width. "
				+ "NONE_FOUND means none under these tests, not absence of every physical neck.");
	}

	private static List<Cut> axisCuts(Graph graph) {
		var cuts = new ArrayList<Cut>();
		int minimum = Math.max(2, Math.ceilDiv(graph.nodes().length, 10));
		for (String axis : List.of("x", "z")) {
			var populations = new TreeMap<Integer, Integer>();
			var crossing = new HashMap<Integer, List<Edge>>();
			for (long node : graph.nodes()) populations.merge(coordinate(node, axis), 1, Integer::sum);
			for (Edge edge : graph.edges()) {
				int a = coordinate(graph.nodes()[edge.a()], axis), b = coordinate(graph.nodes()[edge.b()], axis);
				if (a != b) crossing.computeIfAbsent(Math.min(a, b), ignored -> new ArrayList<>()).add(edge);
			}
			int left = 0;
			for (var entry : populations.entrySet()) {
				left += entry.getValue();
				List<Edge> edges = crossing.get(entry.getKey());
				if (left < minimum || graph.nodes().length - left < minimum || edges == null) continue;
				Edge middle = edges.get(edges.size() / 2);
				int a = coordinate(graph.nodes()[middle.a()], axis) <= entry.getKey() ? middle.a() : middle.b();
				int b = a == middle.a() ? middle.b() : middle.a();
				cuts.add(new Cut(axis, entry.getKey(), edges.size(), left, a, b));
			}
		}
		return cuts;
	}

	static List<String> descriptorDifferences(HydrologyDomainDescriptor a, HydrologyDomainDescriptor b) {
		var differences = new ArrayList<String>();
		if (!a.id().equals(b.id())) differences.add("id");
		if (a.seed() != b.seed()) differences.add("seed");
		if (!a.presetFingerprint().equals(b.presetFingerprint())) differences.add("presetFingerprint");
		if (a.algorithmVersion() != b.algorithmVersion()) differences.add("algorithmVersion");
		if (a.canonicalAnchorX() != b.canonicalAnchorX() || a.canonicalAnchorZ() != b.canonicalAnchorZ()) differences.add("canonicalAnchor");
		if (!a.landBounds().equals(b.landBounds())) differences.add("landBounds");
		if (!a.samplingBounds().equals(b.samplingBounds())) differences.add("samplingBounds");
		if (a.coarseSpacing() != b.coarseSpacing()) differences.add("coarseSpacing");
		if (a.refinementSpacing() != b.refinementSpacing()) differences.add("refinementSpacing");
		if (a.oceanGuardCells() != b.oceanGuardCells()) differences.add("oceanGuardCells");
		if (!Arrays.equals(a.coarseLandMask(), b.coarseLandMask())) differences.add("coarseLandMask");
		if (!Arrays.equals(a.coastline(), b.coastline())) differences.add("coastline");
		if (!Arrays.equals(a.outletBoundary(), b.outletBoundary())) differences.add("outletBoundary");
		if (a.contentHash() != b.contentHash()) differences.add("contentHash");
		return differences;
	}

	static List<Case> readSelection(JsonElement json) {
		if (!json.isJsonArray()) throw new IllegalArgumentException("Expected a selection JSON array");
		var result = new ArrayList<Case>();
		var ids = new HashSet<String>();
		for (JsonElement element : json.getAsJsonArray()) {
			if (!element.isJsonObject()) throw new IllegalArgumentException("Expected selection object at row " + result.size());
			JsonObject row = element.getAsJsonObject();
			Case entry = new Case(field(row, "caseId", false).getAsString(), field(row, "preset", false).getAsString(),
				field(row, "seed", true).getAsBigDecimal().longValueExact(), field(row, "x", true).getAsBigDecimal().intValueExact(),
				field(row, "z", true).getAsBigDecimal().intValueExact());
			if (!ids.add(entry.caseId())) throw new IllegalArgumentException("Duplicate caseId: " + entry.caseId());
			result.add(entry);
		}
		return List.copyOf(result);
	}

	private static final class Candidates {
		private final HydrologyDomainDescriptor descriptor;
		private final TerrainSurfaceSampler terrain;
		private final TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
		private final CanonicalLandmassResolver.Scope scope;
		private final Set<Long> own;
		private final List<PreparationLattice> boxes;
		private final Map<Point, Candidate> values = new LinkedHashMap<>();
		private final Map<String, Integer> rejected = new TreeMap<>();

		Candidates(HydrologyDomainDescriptor descriptor, TerrainSurfaceSampler terrain, List<PreparationLattice> boxes,
			CanonicalLandmassResolver.SharedCache topology) {
			this.descriptor = descriptor;
			this.terrain = terrain;
			this.boxes = boxes;
			this.own = Arrays.stream(descriptor.coarseLandMask()).boxed().collect(Collectors.toSet());
			this.scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(descriptor.seed(), descriptor.presetFingerprint(),
				descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), terrain), topology);
		}

		boolean add(long x, long z, String reason, boolean between) {
			if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE || z < Integer.MIN_VALUE || z > Integer.MAX_VALUE) return reject("coordinate range");
			return add(new Point((int) x, (int) z), reason, between);
		}
		boolean add(Point point, String reason, boolean between) {
			if (between && point.x() % COARSE == 0 && point.z() % COARSE == 0) return reject("between-coarse candidate is a coarse centre");
			Candidate existing = this.values.get(point);
			if (existing != null) {
				existing.reasons.add(reason);
				existing.between |= between;
				return true;
			}
			if (!this.descriptor.samplingBounds().contains(point.x(), point.z()) || this.boxes.stream().anyMatch(box ->
				point.x() < box.originX() || point.x() > box.maxX() || point.z() < box.originZ() || point.z() > box.maxZ())) return reject("outside explicit bounds");
			this.terrain.sample(point.x(), point.z(), this.sample);
			if (!this.sample.land()) return reject("not LAND");
			var classification = this.scope.classifyKnownLand(point.x(), point.z());
			if (classification instanceof CanonicalLandmassResolver.Incomplete incomplete) {
				throw new IllegalStateException("Incomplete canonical candidate ownership at " + point + ": " + incomplete.reason());
			}
			if (!(classification instanceof CanonicalLandmassResolver.CoarseOwned coarse)) return reject("not owned by a coarse landmass");
			long owner = coarse.coarseSite();
			if (!this.own.contains(owner)) return reject("foreign canonical geodesic/whole-islet owner");
			this.values.put(point, new Candidate(reason, point.x() % COARSE != 0 || point.z() % COARSE != 0, between, owner));
			return true;
		}
		private boolean reject(String reason) { this.rejected.merge(reason, 1, Integer::sum); return false; }
		long fineCount() { return this.values.values().stream().filter(candidate -> candidate.fine).count(); }
	}

	private static final class Candidate {
		private final Set<String> reasons = new LinkedHashSet<>();
		private final boolean fine;
		private boolean between;
		private final long assigned;
		Candidate(String reason, boolean fine, boolean between, long assigned) {
			this.reasons.add(reason);
			this.fine = fine;
			this.between = between;
			this.assigned = assigned;
		}
	}

	private static List<Point> spread(List<Point> points, int count) {
		var selected = new ArrayList<Point>();
		while (selected.size() < count) {
			Point next = farthest(points, selected, ignored -> true);
			if (next == null) break;
			selected.add(next);
		}
		return selected;
	}
	private static Point farthest(Iterable<Point> points, List<Point> selected, Predicate<Point> allowed) {
		Point best = null;
		long bestDistance = -1;
		for (Point point : points) {
			if (selected.contains(point) || !allowed.test(point)) continue;
			long distance = selected.stream().mapToLong(existing -> distance(point, existing)).min().orElse(Long.MAX_VALUE);
			if (distance > bestDistance || distance == bestDistance && (best == null || point.x() < best.x() || point.x() == best.x() && point.z() < best.z())) {
				best = point;
				bestDistance = distance;
			}
		}
		return best;
	}
	private static long distance(Point a, Point b) { long x = (long) a.x() - b.x(), z = (long) a.z() - b.z(); return x * x + z * z; }
	private static Point point(long node) { return new Point(Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), COARSE), Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), COARSE)); }
	private static Point midpoint(Point a, Point b) { return new Point((int) (((long) a.x() + b.x()) / 2), (int) (((long) a.z() + b.z()) / 2)); }
	private static int coordinate(long node, String axis) { return axis.equals("x") ? HydrologyDomainDescriptor.unpackX(node) : HydrologyDomainDescriptor.unpackZ(node); }
	private static PreparationWork work(int workers) { return PreparationWork.fixed(workers, Thread.NORM_PRIORITY - 1, () -> false); }
	private static String hex(long value) { return HexFormat.of().toHexDigits(value); }

	private static Map<String, Object> descriptorJson(HydrologyDomainDescriptor d) {
		var value = new LinkedHashMap<String, Object>();
		value.put("id", d.id().value()); value.put("seed", d.seed()); value.put("presetFingerprint", d.presetFingerprint().value());
		value.put("algorithmVersion", d.algorithmVersion()); value.put("canonicalAnchorX", d.canonicalAnchorX()); value.put("canonicalAnchorZ", d.canonicalAnchorZ());
		value.put("canonicalKind", d.canonicalKind().map(Enum::name).orElse("UNSUPPORTED"));
		value.put("landBounds", d.landBounds()); value.put("samplingBounds", d.samplingBounds()); value.put("coarseSpacing", d.coarseSpacing());
		value.put("refinementSpacing", d.refinementSpacing()); value.put("oceanGuardCells", d.oceanGuardCells()); value.put("contentHash", hex(d.contentHash()));
		value.put("coarseLandMaskHex", Arrays.stream(d.coarseLandMask()).mapToObj(StageJ5IdentityCorpusProbe::hex).toList());
		value.put("coastlineHex", Arrays.stream(d.coastline()).mapToObj(StageJ5IdentityCorpusProbe::hex).toList());
		value.put("outletBoundaryHex", Arrays.stream(d.outletBoundary()).mapToObj(StageJ5IdentityCorpusProbe::hex).toList());
		return value;
	}
	private static Map<String, Object> baseRow(Case input, Mode mode, Start start, String quality, int workers) {
		var row = new LinkedHashMap<String, Object>();
		row.put("caseId", input.caseId()); row.put("preset", input.preset()); row.put("seed", input.seed()); row.put("mode", mode.label);
		row.put("startIndex", start == null ? -1 : start.index()); row.put("x", start == null ? input.x() : start.point().x());
		row.put("z", start == null ? input.z() : start.point().z()); row.put("selectionReasons", start == null ? List.of() : start.reasons());
		row.put("quality", quality); row.put("workers", workers);
		StageJ5CanonicalCensusProbe.initializeGeodesicColumns(row);
		return row;
	}
	private static void outcome(Map<String, Object> row, Object outcome) {
		if (outcome instanceof LandmassPreparation.Refused refused) { row.put("outcome", "REFUSED"); row.put("refusal", refused); }
		else if (outcome instanceof LandmassPreparation.Cancelled cancelled) { row.put("outcome", "CANCELLED"); row.put("cancelledStage", cancelled.stage()); }
		else if (outcome instanceof LandmassPreparation.NotLand) row.put("outcome", "NOT_LAND");
		else if (outcome instanceof LandmassPreparation.UnownedLand unowned) {
			row.put("outcome", "UNOWNED_LAND");
			row.put("unownedComponentArea", unowned.closed() == null ? null : unowned.closed().areaBlocksSquared());
		}
		else throw new IllegalStateException("Unhandled outcome: " + outcome);
	}
	private static void exception(Map<String, Object> row, Throwable failure) {
		var stack = new StringWriter();
		failure.printStackTrace(new PrintWriter(stack));
		row.put("outcome", "EXCEPTION");
		row.put("exception", stack.toString());
	}
	private static void emit(Outputs sink, List<Map<String, Object>> observed, Map<String, Object> row) throws IOException {
		sink.row(row);
		observed.add(row);
		System.out.printf("J5_IDENTITY_ROW case=%s start=%s quality=%s workers=%s outcome=%s%n",
			row.get("caseId"), row.get("startIndex"), row.get("quality"), row.get("workers"), row.get("outcome"));
	}
	private static JsonPrimitive field(JsonObject row, String key, boolean number) {
		if (!(row.get(key) instanceof JsonPrimitive value) || !(number ? value.isNumber() : value.isString())) throw new IllegalArgumentException("Invalid field " + key);
		return value;
	}
	private static JsonElement readJson(Path path) throws IOException {
		try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { return JsonParser.parseReader(reader); }
	}
	private static void writeJson(Path path, Object value) throws IOException {
		try (var writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) { GSON.toJson(value, writer); }
	}
	static String csv(List<?> values) {
		return values.stream().map(value -> value == null ? "" : value instanceof String || value instanceof Number || value instanceof Boolean
			? value.toString() : GSON.toJson(value)).map(value -> value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\n') < 0 && value.indexOf('\r') < 0
				? value : '"' + value.replace("\"", "\"\"") + '"').collect(Collectors.joining(","));
	}
	private static final class Outputs implements AutoCloseable {
		private final BufferedWriter csv, jsonl;
		Outputs(Path root) throws IOException {
			this.jsonl = Files.newBufferedWriter(root.resolve("rows.jsonl"), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
			try {
				this.csv = Files.newBufferedWriter(root.resolve("rows.csv"), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
			} catch (IOException failure) {
				this.jsonl.close();
				throw failure;
			}
			this.csv.write(StageJ5IdentityCorpusProbe.csv(COLUMNS)); this.csv.newLine(); this.csv.flush();
		}
		void row(Map<String, Object> row) throws IOException {
			this.jsonl.write(GSON.toJson(row)); this.jsonl.newLine(); this.jsonl.flush();
			this.csv.write(StageJ5IdentityCorpusProbe.csv(COLUMNS.stream().map(row::get).toList())); this.csv.newLine(); this.csv.flush();
		}
		@Override public void close() throws IOException { try { this.jsonl.close(); } finally { this.csv.close(); } }
	}

	enum Mode {
		RESOLVE("resolve"), FULL("full"), BUDGET_PARITY("budget-parity");
		final String label;
		Mode(String label) { this.label = label; }
		static Mode parse(String text) { return Arrays.stream(values()).filter(mode -> mode.label.equals(text)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown mode " + text)); }
	}
	record Case(String caseId, String preset, long seed, int x, int z) {
		Case {
			if (caseId.isBlank() || !preset.equals("owner") && !preset.equals("default")) throw new IllegalArgumentException("Invalid case id or preset");
		}
	}
	record Point(int x, int z) {}
	record Start(int index, Point point, List<String> reasons, boolean fine, boolean betweenCoarse, int assignedCoarseX, int assignedCoarseZ) {}
	record Selection(List<Start> starts, NeckAnalysis neck, int coarseNodes, int verifiedEdges, int validCandidates, Map<String, Integer> rejectedCandidates, String scope) {}
	record Edge(int a, int b) {}
	record Graph(long[] nodes, int[][] adjacency, List<Edge> edges) {}
	record Neck(String kind, int cutNode, int sideA, int sideB, int sideASize, int sideBSize, int width,
		Point cutPoint, Point sideAPoint, Point sideBPoint, String criterion) {}
	record NeckAnalysis(String status, int articulationCount, Neck selected, List<Cut> axisCuts, String criterion) {}
	record Cut(String axis, int coordinate, int width, int left, int sideA, int sideB) {}
	private record Part(int node, int size) {}
	private record ResolutionRow(Map<String, Object> row, HydrologyDomainDescriptor descriptor) {}
	private record Hashes(String input, String stored, int startIndex) {}
	@FunctionalInterface interface Connection { boolean connected(long a, long b); }
}
