package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static java.lang.Double.doubleToRawLongBits;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileFilterWitness;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore.Verdict;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShoreTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Synthetic only. Join the actual seed jobs before the first ordered read. Never
 * replay a retained wet column to infer which other columns were refused. */
class FoundationShoreReceiptTest {
	private record Point(int x, int z) {}
	private record Read(Point at, long bits) {}
	private record Outcome(List<Point> seeds, List<Read> visits, byte[] bytes, String refusal) {}
	private record Decision(int component, Point at, int lake, long plane, int size, Verdict verdict) {}

	@Test void completeHistorySurvivesTheSeamAndFindsTheFirstUnfundedRequest(@TempDir Path dir) throws Exception {
		TestContexts.bootstrapMinecraft();
		for (int limit : new int[]{17, 16}) {
			var baseline = run(limit, null, dir);
			var receipt = new Receipt(limit);
			var observed = run(limit, receipt, Files.createDirectory(dir.resolve("shore-" + limit)));
			assertEquals(baseline.seeds, observed.seeds);
			assertEquals(baseline.visits, observed.visits, "ordered coordinates and raw height bits");
			assertEquals(baseline.refusal, observed.refusal);
			assertArrayEquals(baseline.bytes, observed.bytes);
			receipt.verify(observed);
			if (limit == 17) {
				// Mutant: omit the middle rejected column even though the final wet bytes are unchanged.
				var incomplete = receipt.members.stream().filter(m -> !m.at.equals(new Point(31, 10))).toList();
				var caught = assertThrows(AssertionError.class, () -> receipt.checkComplete(incomplete));
				assertTrue(caught.getMessage().contains("missing member (31,10)"));
				System.out.println("N6_MUTANT\tdropRejectedMember\t31\t10\t" + caught.getMessage());
			}
		}
	}

	private static Outcome run(int limit, Receipt receipt, Path directory) throws Exception {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var fixed = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell c, float x, float z) { c.erosionMask = true; }
			@Override public boolean compose(Cell c, float x, float z) { throw new AssertionError("pre-compose only"); }
		};
		var source = new AdaptiveDrainage.Source() {
			@Override public AdaptiveDrainage.Site exactSample(int x, int z) {
				// Gap at the tail of the first component, then an unavailable start.
				if (x == 32 && z == 11 || x == 38 && z == 10) return null;
				return NativePublicationSurveyTest.OWNED.exactSample(x, z);
			}
			@Override public AdaptiveDrainage.Coverage coverage(AdaptiveDrainage.Bounds bounds) { throw new AssertionError(); }
			@Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf a, AdaptiveDrainage.Leaf b) {
				throw new AssertionError();
			}
		};
		var seeds = new ArrayList<Point>();
		var visits = new ArrayList<Read>();
		SolveControl control = receipt == null ? SolveControl.NONE : receipt;
		Outcome outcome;
		try (var prices = receipt == null ? null : new UnitPriceTrace(BlockCompositionAssembly.Lease.none(),
				receipt.identity, layout, 2, "fast", directory);
			 var rows = new RowParallel(2);
			 var survey = new NativePublicationSurvey(terrain, fixed, layout, source, box -> true, rows,
				 control, n -> true, prices == null ? null : prices.view("SHORE_BATCH"))) {
			if (receipt != null) {
				prices.event(receipt.scope);
				survey.observePages();
			}
			var plan = survey.shoreline();
			var ordered = new AdaptiveLakeShore.SeedPlan() {
				@Override public void seed(int x, int z, double plane) {
					assertEquals(80, plane);
					seeds.add(new Point(x, z));
					plan.seed(x, z, plane);
				}
				@Override public void renderSeeds() {
					plan.renderSeeds();
					if (receipt != null) receipt.completed(survey);
				}
				@Override public double height(int x, int z) {
					double value = plan.height(x, z);
					visits.add(new Read(new Point(x, z), doubleToRawLongBits(value)));
					return value;
				}
			};
			try {
				byte[] bytes = AdaptiveLakeShoreTest.syntheticShore(ordered, limit, control);
				outcome = new Outcome(seeds, visits, bytes, null);
			} catch (AdaptiveDrainage.Refusal refused) {
				assertEquals(AdaptiveDrainage.Reason.NODE_LIMIT, refused.reason());
				outcome = new Outcome(seeds, visits, null, refused.getMessage());
			}
		} finally {
			terrain.close();
		}
		if (receipt != null) receipt.joinDigests(directory.resolve("unitprice-tiles.tsv"));
		return outcome;
	}

	private static final class Receipt implements SolveControl, AdaptiveLakeShore.Witness {
		final EpochKey epoch = new EpochKey("synthetic-shore", 30, 30);
		final String identity = "42\tsynthetic-shore\tflat-mask\t" + StoredFormFiles.PROD_ALGORITHM_VERSION;
		final String scope;
		final int limit;
		final Map<Integer, Long> generations = new HashMap<>();
		final Map<Long, Integer> hits = new HashMap<>();
		final List<Point> candidates = new ArrayList<>();
		final List<Read> samples = new ArrayList<>();
		final List<Decision> members = new ArrayList<>();
		final Map<Point, Integer> eligible = new LinkedHashMap<>();
		final HashSet<Point> protectedDry = new HashSet<>();
		final List<Point> missing = new ArrayList<>();
		final List<String> history = new ArrayList<>();
		long left;
		int component;
		Point pending;

		Receipt(int limit) {
			this.limit = limit;
			this.scope = "f-20261220/N6/" + epoch.domain() + "/request-" + limit + "/epoch-" + epoch.epoch()
				+ "-of-" + epoch.age() + "/attempt-1/SHORE_BATCH/view-1";
		}

		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) {}

		@Override public void begin(FluvialReader reader, AdaptiveLakeShore.LatticeSupport support, long budget) {
			assertTrue(history.isEmpty());
			assertNull(reader.adaptiveFacts().lakeShore());
			assertEquals(limit, budget);
			left = budget;
			int anchor = 9 * reader.header().width + 30;
			assertEquals(0, support.lakeAt(anchor));
			assertEquals(80, support.plane(0));
			assertTrue(support.holdsDry(anchor + reader.header().width - 1));
			history.add("begin\t0\tNA\tNA\tNA\t" + left + "\tlake=0 plane=80 unrefined=true");
		}

		// Only the two admitted PLAN pages can answer this fixture. Snapshot E3's
		// generation after the barrier, never guess it from the worker completion order.
		void completed(NativePublicationSurvey survey) {
			assertEquals(1, history.size());
			try {
				var pages = (Map<?, ?>) TileFilterWitness.field(survey, "pages");
				for (Object value : pages.values()) {
					var page = (NativePublicationSurvey.Page) value;
					assertTrue(page.ready && page.allFinite && !page.rejected && page.failure == null);
					assertNull(page.lightBits);
					assertEquals(0, page.z);
					assertEquals(32 * 32, page.columns);
					assertEquals(page.generation, ((Number) TileFilterWitness.field(page.price, "number")).longValue());
					assertNull(generations.put(page.x, page.generation));
				}
				assertEquals(Map.of(0, 1L, 1, 2L), generations);
			} catch (ReflectiveOperationException failure) {
				throw new AssertionError(failure);
			}
		}

		private long generation(Point at) {
			assertEquals(0, Math.floorDiv(at.z, 32));
			return generations.get(Math.floorDiv(at.x, 32));
		}

		private void event(String kind, Point at, String detail) {
			history.add(kind + "\t" + component + "\t" + at.x + "\t" + at.z + "\t" + generation(at)
				+ "\t" + left + "\t" + detail);
		}

		@Override public void candidate(int x, int z, int lake, boolean seen, long remaining) {
			assertNull(pending);
			assertEquals(left, remaining);
			assertEquals(0, lake);
			var at = new Point(x, z);
			assertEquals(eligible.containsKey(at), seen);
			if (!seen) component++;
			candidates.add(at);
			event("candidate", at, "lake=" + lake + " seen=" + seen);
		}

		@Override public void request(int x, int z, long before) {
			assertNull(pending);
			assertEquals(left, before);
			pending = new Point(x, z);
			event("request", pending, left == 0 ? "NODE_LIMIT" : "before debit");
		}

		@Override public void observed(int x, int z, Site site, BlockSample sample) {
			var at = new Point(x, z);
			assertEquals(pending, at);
			pending = null;
			assertTrue(left > 0);
			left--;
			if (site == null) {
				assertNull(sample);
				missing.add(at);
				samples.add(new Read(at, doubleToRawLongBits(Double.NaN)));
				event("observed", at, "missing=true consumed=false");
				return;
			}
			assertTrue(sample.owned);
			samples.add(new Read(at, doubleToRawLongBits(site.base())));
			hits.merge(generation(at), 1, Integer::sum);
			if (site.protectedDry()) protectedDry.add(at);
			if (site.recoveryLake() >= 0) {
				assertTrue(Double.isNaN(sample.water) && !site.protectedDry());
				assertEquals(0, site.recoveryLake());
				assertNull(eligible.put(at, component));
			}
			// BlockSample is borrowed. Copy all inputs to the perimeter decision here.
			event("observed", at, "missing=false protectedDry=" + site.protectedDry() + " recovery=" + site.recoveryLake()
				+ " lake=" + sample.lake + " landform=" + sample.landform + " base=" + Double.toHexString(site.base())
				+ " height=" + Double.toHexString(sample.height) + " relative=" + Double.toHexString(sample.relative)
				+ " water=" + Double.toHexString(sample.water));
		}

		@Override public void member(int x, int z, int lake, double level, int size, Verdict verdict) {
			assertNull(pending);
			var at = new Point(x, z);
			members.add(new Decision(component, at, lake, doubleToRawLongBits(level), size, verdict));
			event("member", at, "lake=" + lake + " plane=" + level + " size=" + size + " verdict=" + verdict);
		}

		void checkComplete(List<Decision> rows) {
			// Reconstruct membership from the observed eligible columns, not the wet output.
			var found = new HashSet<Point>();
			for (var row : rows) {
				assertTrue(found.add(row.at));
				assertEquals(eligible.get(row.at).intValue(), row.component);
				assertEquals(0, row.lake);
				assertEquals(doubleToRawLongBits(80), row.plane);
				assertEquals(row.component == 1 ? Verdict.OPEN : Verdict.CLOSED, row.verdict);
			}
			for (var at : eligible.keySet()) {
				assertTrue(found.contains(at), "missing member (" + at.x + "," + at.z + ")");
			}
			assertEquals(List.copyOf(eligible.keySet()), rows.stream().map(Decision::at).toList());
			for (var row : rows) {
				assertEquals(eligible.values().stream().filter(c -> c == row.component).count(), row.size);
			}
		}

		void verify(Outcome outcome) {
			assertEquals(List.of(new Point(30, 10), new Point(31, 10), new Point(32, 10),
				new Point(36, 10), new Point(38, 10)), candidates);
			assertEquals(outcome.seeds, candidates);
			assertEquals(outcome.visits, samples);
			assertEquals(limit, samples.size());
			assertEquals(0, left);
			assertEquals(3, component);
			assertEquals(List.of(30, 31, 32, 36), eligible.keySet().stream().map(Point::x).toList());
			assertTrue(protectedDry.contains(new Point(29, 10)));
			assertEquals(new Point(32, 11), missing.getFirst());
			checkComplete(members);
			if (limit == 17) {
				assertNull(pending);
				assertNull(outcome.refusal);
				assertEquals(new Point(38, 10), missing.getLast());
				assertEquals(52, outcome.bytes.length);
			} else {
				assertNotNull(outcome.refusal);
				assertEquals(new Point(38, 10), pending);
				assertEquals(1, missing.size());
				assertNull(outcome.bytes);
			}
			for (int i = 0; i < history.size(); i++) System.out.println("N6_EVENT\t" + scope + "\t" + i + "\t" + history.get(i));
			System.out.println("N6_RESULT\t" + scope + "\t" + (outcome.bytes == null ? outcome.refusal
				: HexFormat.of().formatHex(outcome.bytes)));
		}

		void joinDigests(Path path) throws IOException {
			var rows = Files.readAllLines(path);
			assertEquals(3, rows.size());
			var header = List.of(rows.getFirst().split("\\t"));
			var seen = new HashSet<Long>();
			for (var row : rows.subList(1, rows.size())) {
				// F5 input, marks, finished height and FULL output. No timing columns.
				String[] f = row.split("\\t", header.indexOf("reads") + 2);
				assertEquals(identity, String.join("\t", Arrays.copyOf(f, 4)));
				assertEquals("SHORE_BATCH", f[header.indexOf("view")]);
				assertEquals("1", f[header.indexOf("attempt")]);
				assertEquals("1", f[header.indexOf("version")]);
				assertEquals("SHORE", f[header.indexOf("stage")]);
				assertEquals("PLAN", f[header.indexOf("path")]);
				assertEquals("fast", f[header.indexOf("kernel")]);
				assertEquals("FULL", f[header.indexOf("product")]);
				long id = Long.parseLong(f[header.indexOf("id")]);
				assertTrue(seen.add(id));
				assertEquals(generations.get(Integer.parseInt(f[header.indexOf("tileX")])).longValue(), id);
				assertEquals("0", f[header.indexOf("tileZ")]);
				assertEquals("32", f[header.indexOf("side")]);
				assertEquals("16", f[header.indexOf("apron")]);
				assertEquals("1:" + scope, f[header.indexOf("event")]);
				assertEquals(hits.get(id).intValue(), Integer.parseInt(f[header.indexOf("used")]));
				assertEquals(f[header.indexOf("used")], f[header.indexOf("reads")],
					"one numeric read per available site");
				for (String field : List.of("inputHash", "markHash", "heightHash", "outputHash")) {
					assertTrue(f[header.indexOf(field)].matches("[0-9a-f]{64}"), field);
				}
				System.out.println("N6_FULL\t" + scope + "\t" + id + "\t"
					+ String.join("\t", Arrays.copyOf(f, header.indexOf("outputHash") + 1)));
			}
		}
	}
}
