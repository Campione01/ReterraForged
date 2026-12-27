package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.*;

import static org.junit.jupiter.api.Assertions.*;

class HybridPublicationTest {
	@Test void exactTilesIncludeTheClosedShoreDiskAcrossNegativeCoordinates() {
		var a = new LakeShoreRefinement.WetColumn(-2, -2, 75, 74, 76, 0);
		var rows = List.of(a, a, new LakeShoreRefinement.WetColumn(3202, 2, 75, 74, 76, 0));
		var grid = HybridPublication.ShoreGrid.enclosing(rows, 2, 32, SolveControl.NONE);
		long[] bits = new long[grid.words()];
		grid.index(rows, 2, 32, bits, SolveControl.NONE);
		assertEquals(4, Arrays.stream(bits).map(Long::bitCount).sum());
		assertTrue(grid.contains(bits, -1, -1));
		assertTrue(grid.contains(bits, -1, 0));
		assertTrue(grid.contains(bits, 0, -1));
		assertTrue(grid.contains(bits, 100, 0));
		assertFalse(grid.contains(bits, 0, 0));
		assertFalse(grid.contains(bits, -2, 0));
		assertFalse(grid.contains(bits, 101, -1));
	}

	private static SolveControl cancelAfter(int checks) {
		return new SolveControl() {
			int remaining = checks;
			@Override public boolean cancelled() { return --remaining == 0; }
			@Override public void progress(String stage, double fraction) {}
		};
	}

	@Test void bothShorePassesPollAcrossDuplicateTileRuns() {
		var shore = Collections.nCopies(8193, new LakeShoreRefinement.WetColumn(0, 0, 75, 74, 76, 0));
		assertThrows(CancellationException.class, () -> HybridPublication.ShoreGrid.enclosing(shore, 2, 32, cancelAfter(2)));
		var grid = HybridPublication.ShoreGrid.enclosing(shore, 2, 32, SolveControl.NONE);
		assertEquals(1, grid.words());
		assertThrows(CancellationException.class, () -> grid.index(shore, 2, 32, new long[1], cancelAfter(2)));
	}

	@Test void failedConstructionReturnsReservedAndAllocatedPartsSeparately() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var account = new BlockCompositionAssembly.Lease() {
			long capacity, live;
			int released, retired;
			@Override public void reserveRequired(String part, long bytes) { capacity += bytes; }
			@Override public void allocated(String part, long bytes) {
				if (part.equals("publication-consumed")) throw new IllegalStateException("base grant");
				live += bytes;
			}
			@Override public void releaseReserved(String part, long bytes) { released++; capacity -= bytes; }
			@Override public void retire(String part, long bytes) { retired++; live -= bytes; capacity -= bytes; }
		};
		try (var reader = reader()) {
			assertThrows(CancellationException.class,
				() -> new HybridPublication(terrain, marks(), reader, 32, account, cancelAfter(1)));
			assertEquals(1, account.released);
			assertEquals(0, account.capacity);
			assertEquals(0, account.retired);
			var refused = assertThrows(IllegalStateException.class,
				() -> new HybridPublication(terrain, marks(), reader, 32, account, SolveControl.NONE));
			assertEquals("base grant", refused.getMessage());
			assertEquals(2, account.released);
			assertEquals(1, account.retired);
			assertEquals(0, account.capacity);
			assertEquals(0, account.live);
		} finally {
			terrain.close();
		}
	}

	private static FluvialOverlay marks() {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) { cell.erosionMask = x == 0; }
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
	}

	private static Source source() {
		return new Source() {
			@Override public Site exactSample(int x, int z) {
				return new Site(x, z, new Sample(1, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
			}
			@Override public Coverage coverage(Bounds b) { return new Coverage(b.area(), 0, 0, 0); }
			@Override public Crossing crossing(Leaf a, Leaf b) { throw new AssertionError(); }
		};
	}

	/** Land up to x = 19, then sea, and from z = 28 on another island's land. */
	private static final class Coast implements Source, AdaptiveSamplingRows {
		static Kind kind(int x, int z) { return z >= 28 ? Kind.FOREIGN : x < 20 ? Kind.OWNED : Kind.SEA; }

		@Override public Site exactSample(int x, int z) {
			return new Site(x, z, new Sample(1, 1), kind(x, z), Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
		}
		@Override public Coverage coverage(Bounds b) { throw new AssertionError(); }
		@Override public Crossing crossing(Leaf a, Leaf b) { throw new AssertionError(); }
		@Override public RowParallel samplingRows() { throw new AssertionError(); }
		@Override public void samplingRuns(Bounds box, RunVisitor visitor) {
			for (int z = box.z0(); z < box.z1(); z++) {
				for (int from = box.x0(), x = from; x < box.x1(); from = x) {
					Kind kind = kind(from, z);
					while (x < box.x1() && kind(x, z) == kind) x++;
					visitor.accept(z, from, x, kind);
				}
			}
		}
	}

	@Test void phacellePatchesUseTheWholeFilterHalo() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset().copy();
		var filters = preset.filters();
		filters.erosion.phacelle = new raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Phacelle();
		filters.smoothing.iterations = 1;
		filters.smoothing.smoothingRadius = 1.8F;
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1, 7);
		try (var reader = reader(); var pool = new RowParallel(1);
			 var scan = new NativePublicationSurvey(terrain, marks(), layout, new Coast(), ignored -> false, pool, SolveControl.NONE, n -> true)) {
			scan.enableHybrid(terrain, reader, true);
			scan.certifiedOwnership();
			scan.stage("PLAN");
			scan.request(18, 19);
			scan.prepare();
			scan.stage("DRY_MATERIAL");
			try (var tile = terrain.generator.generatePlacementBase(0, 0, marks(), () -> {})) {
				for (int z : new int[]{19, 20}) {
					double expected = tile.getCellRaw(16 + 18, 16 + z).height * (double) terrain.levels.worldHeight;
					assertEquals(expected, scan.height(18, z));
				}
				assertFalse(scan.finiteHeight(18, 21), "the seventh row reaches foreign terrain");
			}
		} finally {
			terrain.close();
		}
	}

	@Test void aTileAtTheCoastIsReadColumnByColumn() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		int[] columns = {19, 5, 20, 5, 25, 5, 5, 25, 5, 26, 25, 26, 5, 28, 19, 6, 62, 5};
		try (var reader = reader(); var pool = new RowParallel(4);
			 var inland = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true, pool, SolveControl.NONE, n -> true)) {
			inland.enableHybrid(terrain, reader);
			for (boolean coast : new boolean[]{false, true}) for (boolean bounded : new boolean[]{false, true}) {
				var memory = new PublicationMemory() {
					@Override public boolean reserve(long bytes) { return true; }
					@Override public long surveyLimit() { return bounded ? 0 : Long.MAX_VALUE; }
				};
				try (var scan = new NativePublicationSurvey(terrain, marks(), layout, new Coast(), ignored -> false, pool, SolveControl.NONE,
						memory)) {
					scan.enableHybrid(terrain, reader, coast);
					assertEquals(coast, scan.levelBanks());
					scan.certifiedOwnership();
					scan.stage("PLAN");
					scan.request(18, 5);
					scan.prepare();
					scan.stage("DRY_MATERIAL");
					Runnable read = () -> {
						var probe = new PublicationSurvey.Probe();
						for (int i = 0; i < columns.length; i += 2) {
							int x = columns[i], z = columns[i + 1];
							// Two blocks from the other island, and from the end of the stored lattice, nothing is certain.
							boolean known = coast && z < 26 && x < 62, land = known && x < 20;
							String at = "coast " + coast + " bounded " + bounded + " " + x + " " + z;
							assertEquals(land, scan.finiteHeight(x, z), at);
							assertEquals(land ? inland.height(x, z) : Double.NaN, scan.candidateHeight(x, z, probe), at);
							if (i > 2) assertEquals(known ? inland.height(x, z) : Double.NaN, scan.height(x, z), at);
						}
					};
					if (bounded) scan.materialBatch(columns, columns.length, read);
					else read.run();
					assertEquals(bounded, scan.batchProfiles());
					if (coast && !bounded) {
						try (var rays = (LightFiniteEvidence) scan.rayEvidence(1024, 1024, () -> fail("nothing needs the room"))) {
							for (int i = 0; i < columns.length; i += 2) rays.probe(0, columns[i], columns[i + 1]);
							rays.settle();
							for (int i = 0; i < columns.length; i += 2) {
								int x = columns[i], z = columns[i + 1];
								var expected = z < 26 && x < 20 ? PublicationSurvey.Finite.PROVED : PublicationSurvey.Finite.UNPROVEN;
								assertEquals(expected, rays.known(x, z), "without a render at " + x + " " + z);
							}
						}
					}
					scan.stage("MATERIAL");
					var facts = scan.finish(BlockFacts.EMPTY, new NativeQ4Placement(terrain.levels));
					assertEquals(coast ? 2 : 0, facts.columns().size(), "land that was used, never the sea");
					if (coast) assertTrue(facts.column(5, 25) != null && facts.column(19, 6) != null);
				}
			}
		} finally {
			terrain.close();
		}
	}

	private static FluvialReader reader() {
		byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
			new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0], -64, -64, 4, 4, new int[17], new int[0]);
		var form = new StoredForm(new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63, new ReadParameters()),
			new StoredForm.Tile[]{tile}, channels);
		return new FluvialReader(form);
	}

	private static NativePublicationSurvey coldSurvey(GeneratorContext terrain, RowParallel pool) {
		var memory = new PublicationMemory() {
			@Override public boolean reserve(long bytes) { return true; }
			@Override public long surveyLimit() { return 0; }
		};
		String property = "rtf.fluvial.memoryMetrics", prior = System.setProperty(property, "true");
		try {
			return new NativePublicationSurvey(terrain, marks(), new NativeAdaptivePlacementBase.Layout(1, 1, 1),
				source(), ignored -> true, pool, SolveControl.NONE, memory);
		} finally {
			if (prior == null) System.clearProperty(property);
			else System.setProperty(property, prior);
		}
	}

	@Test @ResourceLock(Resources.SYSTEM_PROPERTIES)
	void aColdEditRendersOnlyMissingLightEdges() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		try (var reader = new FluvialReader(ExactProfileAssemblyTest.shoreChannel()); var pool = new RowParallel(2);
			 var scan = coldSurvey(terrain, pool)) {
			scan.enableHybrid(terrain, reader);
			scan.stage("PLAN");
			scan.request(100, 16);
			scan.prepare();
			assertTrue(scan.batchProfiles());
			scan.stage("DRY_MATERIAL");
			var isolated = ExactProfileAssemblyTest.isolatedEdit(scan, 112, 16);
			assertTrue(isolated.column(112, 16).overridesPlacement());
			var cold = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(0, cold.get("dryPagePeakBytes").getAsLong());
			assertEquals(0, cold.get("pageAllocations").getAsInt());
			assertEquals(0, cold.get("requests").getAsInt());

			// Only the west edge crosses the tile boundary. The second edit shares it and lacks its south neighbour.
			ExactProfileAssemblyTest.isolatedEdit(scan, 96, 16);
			scan.publishEdge(94, 16, HybridPublication.EAST | HybridPublication.SOUTH, true);
			var mixed = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(0, mixed.get("generated").getAsInt());
			assertEquals(2, mixed.get("storedColumns").getAsInt());
			assertEquals(2, mixed.get("requests").getAsInt());
			var extra = scan.finish(BlockFacts.EMPTY, new NativeQ4Placement(terrain.levels));
			assertEquals(2, extra.columns().size());
			assertNotNull(extra.column(95, 16));
			assertNotNull(extra.column(94, 17));
		} finally {
			terrain.close();
		}
	}

	@Test @ResourceLock(Resources.SYSTEM_PROPERTIES)
	void aColdProfileIncludesTheDryBanksOfTheFirstFullTile() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z, cell, water) -> {
			cell.height = 0.5F;
			return true;
		}, new AtomicInteger());
		var form = ExactProfileAssemblyTest.shoreChannel();
		try (var reader = new FluvialReader(form); var pool = new RowParallel(2); var scan = coldSurvey(terrain, pool)) {
			scan.enableHybrid(terrain, reader);
			ExactProfileAssemblyTest.measureShoreChannel(form, scan);
			assertTrue(scan.batchProfiles());
			var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			var measure = metrics.getAsJsonObject("stages").getAsJsonObject("MEASURE");
			assertEquals(2, measure.get("generated").getAsInt());
			assertEquals(2, measure.get("pageAllocations").getAsInt());
			assertEquals(0, metrics.get("lookupLoads").getAsInt());
		} finally {
			terrain.close();
		}
	}

	@Test void masksAndTheLargerRendererAreIncludedInBothPageBudgets() {
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 2);
		long mask = BlockCompositionAssembly.Lease.array(8L * 256);
		long dry = BlockCompositionAssembly.dryBufferBytes();
		long tile = 32L << 20;
		long normal = NativePublicationSurvey.requiredBytes(layout, tile, 100, 2000, 0, dry, false);
		assertEquals(normal + (100 + 3073) * mask,
			NativePublicationSurvey.requiredBytes(layout, tile, 100, 2000, 0, dry, true));
		var lane = NativePublicationSurvey.nativeLane(0, layout);
		long extra = LightPublicationBase.workspaceBytes(128) + lane.cacheBytes() - lane.totalBytes();
		assertTrue(extra > 0);
		assertEquals(NativePublicationSurvey.boundedBytes(layout, 0, false) + (3073 + 16) * mask + extra,
			NativePublicationSurvey.boundedBytes(layout, 0, true));
	}

	@Test void theLastLightMaskDecidesWhetherThePlanFits() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		long tile = NativeAdaptivePlacementBase.tileWorkspaceBytes(terrain, layout);
		long page = 768 + 16 * 12 + 64 + BlockCompositionAssembly.Lease.array(8L * 16);
		long window = NativePublicationSurvey.boundedBytes(layout, tile, true);
		long exact = window - 12_800 - 768 - 16 * (page + 4096) + 2 * (page + 5 * 4);
		try (var reader = reader(); var pool = new RowParallel(1)) {
			for (long limit : new long[]{exact, exact - 1}) {
				var memory = new PublicationMemory() {
					@Override public long surveyLimit() { return limit; }
					@Override public boolean reserve(long bytes) { return true; }
				};
				try (var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true,
						pool, SolveControl.NONE, memory)) {
					scan.enableHybrid(terrain, reader);
					scan.request(8, 8);
					scan.request(8, 8);
					scan.request(40, 8);
					assertEquals(limit < exact, scan.batchProfiles());
				}
			}
		} finally {
			terrain.close();
		}
	}

	@Test void bindingCannotSpendNamedPartsOnThePrimaryPlanOrReplay() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		class Account implements PublicationMemory, BlockCompositionAssembly.Lease {
			long limit = Long.MAX_VALUE;
			int submitted;
			@Override public boolean reserve(long bytes) { return true; }
			@Override public long surveyLimit() { return limit; }
			@Override public void outputCounts(BlockCompositionAssembly.OutputCounts counts) {
				submitted++;
				limit = 128L << 20; // Includes the material and consumed-column budgets.
			}
		}
		try (var reader = reader(); var pool = new RowParallel(1)) {
			for (boolean early : new boolean[]{true, false}) {
				var account = new Account();
				try (var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true,
						pool, SolveControl.NONE, account)) {
					scan.enableHybrid(terrain, reader);
					var geometry = new BlockCompositionAssembly.Geometry(2, 1, 2);
					if (early) scan.outputCounts(geometry);
					for (int i = 0; i < 100; i++) scan.request(i * 32 + 8, 8);
					assertEquals(early, scan.batchProfiles());
					if (early) assertFalse(scan.reserve(1), "a full batch already owns the lookup window");
					else scan.outputCounts(new BlockCompositionAssembly.Planned(geometry, 100));
					assertEquals(early ? 1 : 0, account.submitted, "an oversized resident plan cannot upgrade");
				}
			}
		} finally {
			terrain.close();
		}
	}

	@Test void aPeekFindsThePlannedPagesAndOnlyWithinItsCallbackThoseOfAMaterialBatch() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var account = new LightFiniteEvidenceTest.Account();
		try (var reader = reader(); var pool = new RowParallel(4);
			 var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true, pool, SolveControl.NONE, account)) {
			scan.enableHybrid(terrain, reader);
			scan.stage("PLAN");
			for (int x = 0; x < 8; x++) scan.request(x, 3);
			scan.prepare();
			scan.stage("DRY_MATERIAL");
			int[] batch = new int[2 * 24];
			for (int i = 0; i < 24; i++) {
				// Four requested columns and the last one's contact, three others of the same tile, and sixteen of a tile
				// that only the batch renders.
				batch[2 * i] = i < 8 ? i + 4 : i + 40;
				batch[2 * i + 1] = 3;
			}
			Runnable never = () -> fail("the account has room for both");
			try (var heights = scan.heldHeights(1024, 1024, never)) {
				assertNull(scan.heldHeights(1, 1, never), "one at a time");
				double[] peeked = new double[24];
				scan.materialBatch(batch, batch.length, () -> {
					heights.rows().forLanes(heights.lanes(), 24, (lane, i) -> peeked[i] = heights.peek(batch[2 * i], 3));
					for (int i = 0; i < 24; i++) {
						assertTrue(Double.isFinite(peeked[i]));
						assertEquals(Double.doubleToRawLongBits(scan.height(batch[2 * i], 3)), Double.doubleToRawLongBits(peeked[i]));
					}
					assertTrue(Double.isNaN(heights.peek(100, 100)));
				});
				assertEquals(peeked[0], heights.peek(4, 3));
				assertEquals(peeked[4], heights.peek(8, 3), "a contact is part of the plan");
				assertTrue(Double.isNaN(heights.peek(9, 3)) && Double.isNaN(heights.peek(50, 3)), "the batch is gone");
			}
			// A batch settles the credit when it ends, whichever side of it the heights are opened and closed on.
			scan.stage("DRY_MATERIAL");
			assertTrue(scan.reserve(1L << 24));
			scan.releaseReplay();
			long whole = LightFiniteEvidenceTest.credit(scan, account);
			var across = new PublicationSurvey.HeldHeights[1];
			scan.materialBatch(batch, batch.length, () -> scan.heldHeights(1024, 1024, never).close());
			scan.materialBatch(batch, batch.length, () -> across[0] = scan.heldHeights(1024, 1024, never));
			scan.materialBatch(batch, batch.length, across[0]::close);
			scan.stage("MATERIAL");
			assertEquals(whole, LightFiniteEvidenceTest.credit(scan, account));
			assertNull(scan.heldHeights(whole, 1, never), "only unused credit pays for them");
		} finally {
			terrain.close();
		}
	}

	/** An island account with a fixed limit in bytes. It reclaims no more of the unused optional grants than a part needs. */
	private static final class Limited implements PublicationMemory, NativePublicationSurvey.PartAdmission {
		long limit = Long.MAX_VALUE, survey, parts;

		long room() { return this.limit - this.survey - this.parts; }

		@Override public boolean reserve(long bytes) { return this.reserve(bytes, true); }
		@Override public boolean reserve(long bytes, boolean required) {
			if (bytes > this.room()) return false;
			this.survey += bytes;
			return true;
		}
		@Override public AdmissionCollector.Reading measure(long bytes) { return new AdmissionCollector.Reading(0, false); }
		@Override public void reserveRequired(String part, long bytes) { this.reserveRequired(part, bytes, 0); }
		@Override public long reserveRequired(String part, long bytes, long returnable) {
			long reclaimed = Math.max(0, bytes - this.room());
			if (reclaimed > returnable) {
				throw new LandmassPreparation.HeapRefusal(part, "", new LandmassPreparation.Budget(1), bytes, this.room(), true);
			}
			this.parts += bytes;
			this.survey -= reclaimed;
			return reclaimed;
		}
		@Override public void retire(String part, long bytes) { this.parts -= bytes; }
	}

	/** A part request, after a replay that needs one byte more than the credit beside a loan. */
	private static void partAfterReplay(GeneratorContext terrain, FluvialReader reader, RowParallel pool, long room, long part,
			boolean lend) {
		var account = new Limited();
		try (var scan = new NativePublicationSurvey(terrain, marks(), new NativeAdaptivePlacementBase.Layout(1, 1, 1), source(),
				ignored -> true, pool, SolveControl.NONE, account)) {
			scan.enableHybrid(terrain, reader);
			scan.stage("PLAN");
			scan.request(8, 8);
			scan.prepare();
			scan.stage("MEASURE");
			account.limit = account.survey + account.parts;
			long credit = 0;
			for (long bytes = 1L << 40; bytes > 0; bytes >>= 1) if (scan.reserve(bytes)) credit += bytes;
			scan.releaseReplay();
			account.limit += room;
			var withdrawn = new AtomicInteger();
			long loan = 1024 + pool.threads() * 1024L;
			var heights = lend ? scan.heldHeights(1024, 1024, withdrawn::incrementAndGet) : null;
			assertEquals(lend, heights != null);
			assertTrue(scan.reserve(credit - loan + 1));
			boolean fits = room >= NativePublicationSurvey.grant(1);
			assertEquals(lend && !fits ? 1 : 0, withdrawn.get(), "room for an optional grant leaves the loan alone");
			if (part <= room) scan.reserveRequired("stations", part);
			else assertThrows(LandmassPreparation.HeapRefusal.class, () -> scan.reserveRequired("stations", part));
			assertEquals(lend ? 1 : 0, withdrawn.get());
			if (part <= room) assertEquals(room - part, account.room(), "no optional grant is left");
			if (lend) heights.close();
			scan.releaseReplay();
			long left = 0;
			for (long bytes = 1L << 40; bytes > 0; bytes >>= 1) if (scan.reserve(bytes)) left += bytes;
			assertEquals(credit + (part > room && fits ? room : 0), left);
		}
	}

	@Test void heldHeightsAreGivenBackBeforeTheyCostAPartItsRoom() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		try (var reader = reader(); var pool = new RowParallel(4)) {
			long grant = NativePublicationSurvey.grant(1);
			for (long room : new long[]{grant - 1, grant}) {
				for (long part : new long[]{room, room + 1}) {
					partAfterReplay(terrain, reader, pool, room, part, false);
					partAfterReplay(terrain, reader, pool, room, part, true);
				}
			}
		} finally {
			terrain.close();
		}
	}

	private record Finish(byte[] rows, long fromLanes) {}

	/** The end of a publication with one edited column, which excludes the shorter way through descriptions(). */
	private static Finish finish(GeneratorContext terrain, FluvialReader reader, int workers, boolean unusedCredit) throws IOException {
		var account = new Limited();
		try (var pool = new RowParallel(workers);
			 var scan = new NativePublicationSurvey(terrain, marks(), new NativeAdaptivePlacementBase.Layout(1, 1, 1), source(),
				ignored -> true, pool, SolveControl.NONE, account)) {
			scan.enableHybrid(terrain, reader);
			scan.stage("PLAN");
			for (int x = 1; x <= 40; x++) scan.request(x, 1);
			scan.prepare();
			scan.stage("MEASURE");
			for (int x = 1; x <= 40; x++) assertTrue(Double.isFinite(scan.height(x, 1)));
			scan.stage("MATERIAL");
			if (!unusedCredit) {
				account.limit = account.survey + account.parts;
				for (long bytes = 1L << 40; bytes > 0; bytes >>= 1) scan.reserve(bytes);
				account.limit = Long.MAX_VALUE;
			}
			var quantizer = new NativeQ4Placement(terrain.levels);
			var edited = BlockFacts.of(List.of(new BlockFacts.Column(3, 1, 80, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
				Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false, Round6Contracts.NO_KEY, null, List.of())));
			String property = "rtf.fluvial.publicationMetrics", prior = System.getProperty(property);
			var error = System.err;
			var log = new ByteArrayOutputStream();
			BlockFacts facts;
			try (var capture = new PrintStream(log, true, StandardCharsets.UTF_8)) {
				System.setProperty(property, "true");
				System.setErr(capture);
				assertNull(scan.descriptions(edited, quantizer));
				facts = scan.finish(edited, quantizer);
			} finally {
				System.setErr(error);
				if (prior == null) System.clearProperty(property);
				else System.setProperty(property, prior);
			}
			assertEquals(40, facts.columns().size());
			String line = "RTF_MERGE_LANES additions=";
			return new Finish(PackedBlockFactsTest.encoded(facts), log.toString(StandardCharsets.UTF_8).lines()
				.filter(s -> s.startsWith(line)).mapToLong(s -> Long.parseLong(s.substring(line.length()))).sum());
		}
	}

	@Test @ResourceLock(Resources.SYSTEM_ERR)
	void theFinalMergeTakesItsLevelsFromTheWorkersWhereCreditIsUnused() throws IOException {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		try (var reader = reader()) {
			var alone = finish(terrain, reader, 1, true);
			assertEquals(0, alone.fromLanes);
			var workers = finish(terrain, reader, 4, true);
			assertEquals(39, workers.fromLanes, "every column but the edited one is an addition");
			assertArrayEquals(alone.rows, workers.rows);
			var poor = finish(terrain, reader, 4, false);
			assertEquals(0, poor.fromLanes);
			assertArrayEquals(alone.rows, poor.rows);
		} finally {
			terrain.close();
		}
	}

	private record HybridOutput(long[] heights, byte[] rows) {}

	@Test void packetBoundariesAndUnrelatedProbesNeverChangeTheConsumedUnion() throws IOException {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		try (var reader = reader()) {
			var original = replay(terrain, reader, 1, false, false, false);
			for (boolean split : new boolean[]{false, true}) {
				var bounded = replay(terrain, reader, 16, true, split, false);
				assertArrayEquals(original.heights, bounded.heights);
				assertArrayEquals(original.rows, bounded.rows);
			}
			// Mutant: the extra dry probe was read as a numeric placement.
			var poisoned = replay(terrain, reader, 1, false, false, true);
			assertArrayEquals(original.heights, poisoned.heights);
			assertFalse(Arrays.equals(original.rows, poisoned.rows));
		} finally {
			terrain.close();
		}
	}

	private static HybridOutput replay(GeneratorContext terrain, FluvialReader reader, int workers,
			boolean bounded, boolean split, boolean mutant) throws IOException {
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var memory = new PublicationMemory() {
			@Override public boolean reserve(long bytes) { return true; }
			@Override public long surveyLimit() { return bounded ? 0 : Long.MAX_VALUE; }
		};
		var key = FilterFiniteProofTest.testKey(layout);
		try (var epoch = new ChangeSet.Lease(key.surface().revision()); var pool = new RowParallel(workers);
			 var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true,
				 pool, SolveControl.NONE, memory)) {
			scan.observePages();
			scan.enableHybrid(terrain, reader);
			scan.bindFinite(epoch, key.surface(), key.ownership(), 1);
			int[] packet = {-1, 1, 1, 1, 33, 1, 2, 1};
			scan.stage("PLAN");
			for (int i = 0; i < packet.length; i += 2) scan.request(packet[i], packet[i + 1]);
			assertEquals(bounded, scan.batchProfiles());
			scan.prepare();
			scan.stage("MEASURE");
			long[] heights = new long[6];
			var probe = new PublicationSurvey.Probe();
			Runnable first = () -> {
				heights[0] = Double.doubleToRawLongBits(scan.height(-1, 1));
				heights[1] = Double.doubleToRawLongBits(scan.height(0, 1));
				heights[2] = Double.doubleToRawLongBits(scan.candidateHeight(1, 1, probe));
				scan.consumeCandidate(1, 1, probe.pending);
			};
			Runnable second = () -> {
				heights[3] = Double.doubleToRawLongBits(scan.height(33, 1));
				heights[4] = Double.doubleToRawLongBits(scan.candidateHeight(2, 1, probe));
			};
			if (!bounded) {
				first.run();
				second.run();
			} else if (split) {
				scan.materialBatch(packet, 4, first);
				scan.materialBatch(Arrays.copyOfRange(packet, 4, 8), 4, second);
			} else scan.materialBatch(packet, 8, () -> { first.run(); second.run(); });
			scan.stage("RESOLVE");
			assertTrue(scan.finiteHeight(45, 6));
			if (mutant) scan.height(45, 6);
			else if (split || !bounded) {
				// Displace the first patch and every bounded lookup without consuming them.
				for (int i = 1; i <= 65; i++) assertTrue(Double.isFinite(scan.probeHeight(45 + i * 16, 6)));
				assertTrue(Double.isFinite(scan.probeHeight(45, 6)));
			}
			assertEquals(0, scan.finiteCounts().requests(), "the empty shore set dispatches only LIGHT");
			heights[5] = Double.doubleToRawLongBits(scan.height(45, 7));
			scan.stage("MATERIAL");
			var facts = scan.finish(BlockFacts.EMPTY, new NativeQ4Placement(terrain.levels));
			assertNull(facts.column(0, 1), "protected");
			assertNull(facts.column(2, 1), "unsettled candidate");
			assertEquals(mutant, facts.column(45, 6) != null);
			assertEquals(mutant ? 5 : 4, facts.columns().size());
			var events = scan.drainPages(PublicationHandoffTest.sample(epoch, "MATERIAL"));
			assertEquals(facts.columns().size(), events.costs().composeOnly());
			assertEquals(0, events.volumes().filteredRequests());
			assertEquals(0, events.volumes().exactTileRequests());
			return new HybridOutput(heights, PackedBlockFactsTest.encoded(facts));
		}
	}

	@Test void onlyNumericConsumptionBecomesAStoredPlacement() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		try (var reader = reader(); var pool = new RowParallel(1);
			 var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true, pool, SolveControl.NONE, n -> true)) {
			scan.enableHybrid(terrain, reader);
			scan.request(1, 1);
			scan.prepare();
			assertTrue(scan.finiteHeight(2, 1));
			assertTrue(scan.finiteHeight(45, 6));
			var probe = new PublicationSurvey.Probe();
			assertEquals(scan.candidateHeight(2, 1, probe), probe.pending);
			assertEquals(scan.candidateHeight(1, 2, probe), probe.pending);
			scan.consumeCandidate(1, 2, probe.pending);
			scan.candidateHeight(0, 1, probe);
			assertTrue(Double.isNaN(probe.pending));
			assertTrue(Double.isFinite(scan.height(0, 1)));
			var q = new NativeQ4Placement(terrain.levels);
			int expected = q.solidTopY(scan.height(1, 1));
			assertTrue(Double.isFinite(scan.height(45, 7)));
			var result = scan.finish(BlockFacts.EMPTY, q);
			assertEquals(3, result.columns().size());
			assertNotNull(result.column(1, 2));
			assertEquals(expected, result.column(1, 1).solidTopY());
			assertNotNull(result.column(45, 7));
			assertNull(result.column(2, 1));
			assertNull(result.column(0, 1));
			assertNull(result.column(45, 6));
		} finally {
			terrain.close();
		}
	}
}
