package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

import com.google.gson.JsonParser;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LightFiniteEvidence.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationSurvey.Finite;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationSurvey.RayEvidence;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SectionRaysTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

import static org.junit.jupiter.api.Assertions.*;

class LightFiniteEvidenceTest {
	private static final int SIDE = 128, HALO = LightPublicationBase.HALO;

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static final FluvialOverlay MARKS = new FluvialOverlay() {
		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) { cell.erosionMask = Math.floorMod((int) x, 37) == 0; }
		@Override public boolean compose(Cell cell, float x, float z) { return fail("pre-compose only"); }
	};

	private static GeneratorContext world(float radius) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentSkipping = 0;
		preset.island().enableArchipelago = false;
		preset.terrain().general.crossFadeRegionBorders = false;
		preset.filters().smoothing = new FilterSettings.Smoothing(2, radius, 0.20017183F);
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 2, null);
	}

	/** A tile of the native world with both land and water on a 16-block grid. */
	private static int[] shoreTile(Heightmap map) {
		var cell = new Cell.GeometrySample();
		for (int tz = -64; tz < 64; tz++) for (int tx = -64; tx < 64; tx++) {
			int dry = 0;
			for (int i = 0; i < 64; i++) {
				map.applyLatticeTerrain(cell.reset(), tx * SIDE + 16 * (i & 7), tz * SIDE + 16 * (i >> 3));
				if (cell.height > map.levels().water) dry++;
			}
			if (dry >= 24 && dry <= 48) return new int[]{tx, tz};
		}
		return fail("no native shore");
	}

	@Test
	void everyProvedColumnIsAFiniteDryPlacementOfTheRealRenderer() {
		var context = world(1.8F);
		try {
			var map = context.generator.getHeightmap();
			int[] at = shoreTile(map);
			int left = at[0] * SIDE, top = at[1] * SIDE;
			var base = new LightPublicationBase(context, MARKS, SIDE);
			assertTrue(base.convex());
			var page = new NativePublicationSurvey.Page(at[0], at[1], 0, SIDE * SIDE / Long.SIZE);
			Arrays.fill(page.bits, -1L);
			page.columns = page.count();
			page.values = new float[page.columns];
			page.lightBits = new long[page.bits.length];
			base.generate(page, () -> {});
			int stride = SIDE + 2 * HALO;
			float[] raw = new float[stride * stride];
			var cell = new Cell.GeometrySample();
			for (int i = 0; i < raw.length; i++) {
				map.applyLatticeTerrain(cell.reset(), left - HALO + i % stride, top - HALO + i / stride);
				raw[i] = cell.height;
			}
			byte[] first = null;
			for (int lanes : new int[]{1, 16}) {
				var known = new byte[SIDE * SIDE];
				int proved = 0;
				var room = new AtomicLong();
				try (var rows = new RowParallel(lanes);
					 var evidence = evidence(map, new Bounds(left - 32, top - 32, left + SIDE + 32, top + SIDE + 32), rows, lanes,
						(x, z) -> x == at[0] && z == at[1] ? Tile.LIGHT : x < at[0] ? Tile.COMPLETE : Tile.ORDERED, room)) {
					Runnable decide = () -> {
						rows.forTasks(lanes, lane -> {
							for (int i = lane; i < SIDE * SIDE; i += lanes) evidence.probe(lane, left + i % SIDE, top + i / SIDE);
							evidence.probe(lane, left - 1, top);
							evidence.probe(lane, left + SIDE, top);
							evidence.row(lane, false);
						});
						evidence.settle();
					};
					assertTrue(evidence.ready());
					decide.run();
					// Decided twice, with the storage taken away in between.
					evidence.release();
					long dropped = room.get();
					assertTrue(dropped > 0);
					for (int i = 0; i < known.length; i++) {
						assertEquals(Finite.UNPROVEN, evidence.known(left + i % SIDE, top + i / SIDE));
					}
					room.set(dropped - 1);
					assertFalse(evidence.ready(), "no room");
					room.set(dropped);
					assertTrue(evidence.ready());
					assertEquals(0, room.get());
					decide.run();
					assertEquals(Finite.PROVED, evidence.known(left - 1, top));
					assertEquals(Finite.UNPROVEN, evidence.known(left + SIDE, top));
					assertEquals(Finite.UNPROVEN, evidence.known(left - SIDE, top - SIDE), "outside the frame");
					for (int i = 0; i < known.length; i++) {
						var state = evidence.known(left + i % SIDE, top + i / SIDE);
						assertNotEquals(Finite.UNKNOWN, state);
						known[i] = (byte) state.ordinal();
						if (state != Finite.PROVED) continue;
						proved++;
						int centre = (i / SIDE + HALO) * stride + i % SIDE + HALO;
						for (int dz = -HALO; dz <= HALO; dz++) for (int dx = -HALO; dx <= HALO; dx++) {
							float height = raw[centre + dz * stride + dx];
							assertTrue(height >= map.levels().water + LightPublicationBase.CLEARANCE && height <= LightPublicationBase.CEILING);
						}
						assertTrue(Float.isFinite(page.values[i]) && page.values[i] >= map.levels().water);
					}
					assertTrue(evidence.counts().bounded() > 0, "the certified bounds decide most squares");
				}
				assertTrue(proved > 1024 && proved < SIDE * SIDE, "proved " + proved);
				try (var rows = new RowParallel(lanes);
					 var evidence = evidence(map, new Bounds(left - 32, top - 32, left + SIDE + 32, top + SIDE + 32), rows, lanes,
						(x, z) -> Tile.COAST, room)) {
					for (int i = 0; i < known.length; i++) evidence.probe(0, left + i % SIDE, top + i / SIDE);
					evidence.settle();
					for (int i = 0; i < known.length; i++) {
						int x = left + i % SIDE, z = top + i / SIDE;
						boolean dry = known[i] == Finite.PROVED.ordinal();
						assertEquals(dry ? Finite.UNKNOWN : Finite.UNPROVEN, evidence.probe(0, x, z), "no worker asks for a certificate");
						assertEquals(dry && Math.floorMod(x, 3) != 0 ? Finite.PROVED : Finite.UNPROVEN, evidence.known(x, z));
					}
				}
				if (first == null) first = known;
				assertArrayEquals(first, known);
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aPassThatCanLeaveTheRangeOfItsInputsProvesNothing() {
		// Below the square root of two the corner weights are negative.
		var context = world(1.2F);
		try {
			assertFalse(new LightPublicationBase(context, MARKS, 16).convex());
		} finally {
			context.close();
		}
	}

	@FunctionalInterface
	private interface Tiles { Tile at(int x, int z); }

	private static LightFiniteEvidence evidence(Heightmap map, Bounds frame, RowParallel rows, int lanes, Tiles tiles, AtomicLong room) {
		return new LightFiniteEvidence(map, LightFiniteEvidence.Grid.of(frame, SIDE), rows, SolveControl.NONE, lanes,
			new LightFiniteEvidence.Owner() {
				@Override public void current() {}
				@Override public Tile tile(int x, int z) { return tiles.at(x, z); }
				@Override public boolean land(int x, int z) { return Math.floorMod(x, 3) != 0; }
				@Override public void requests(long light, long complete) {}
				@Override public void read(int x, int z) {}
				@Override public void released(long bytes) { room.addAndGet(bytes); }
				@Override public boolean restore(long bytes) {
					if (room.get() < bytes) return false;
					room.addAndGet(-bytes);
					return true;
				}
				@Override public void closed(LightFiniteEvidence evidence) {}
			});
	}

	/** Two workers until the first row is entered, then none. The coordinator's wait admits one. */
	private static final class PausedOnce implements LiveSolveControl, IntConsumer {
		private final Thread coordinator = Thread.currentThread();
		private final AtomicInteger running = new AtomicInteger(), rows = new AtomicInteger();
		private volatile int allowance = 2, before = -1;

		@Override public void accept(int change) {
			int now = this.running.addAndGet(change);
			if (change < 0) return;
			this.rows.incrementAndGet();
			if (this.before < 0) this.allowance = 0;
			else assertEquals(1, now, "the smaller allowance");
		}

		@Override public int checkpoint(boolean await) {
			if (await && this.allowance == 0) {
				assertSame(this.coordinator, Thread.currentThread());
				assertEquals(0, this.running.get(), "a pause starts after the last task");
				this.before = this.rows.get();
				this.allowance = 1;
			}
			return this.allowance;
		}

		@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) {}
	}

	@Test
	void sectionRowsGiveWayToAPauseAndASmallerAllowanceOnTheProductionPool() {
		var expected = SectionRaysTest.columns(null, SolveControl.NONE, ignored -> {});
		var control = new PausedOnce();
		var progress = new NativeCensusProgress(SharedRowBatches.factory(control, null), control,
			new PreparationLattice(-128, -128, 16, 33, 33, true));
		progress.begin();
		try (var rows = new RowParallel(2, progress, control)) {
			assertEquals(expected, SectionRaysTest.columns(rows, control, control));
		}
		assertTrue(control.before > 0 && 3 * control.before < control.rows.get(),
			"rows before the pause " + control.before + " of " + control.rows.get());
	}

	private static FluvialReader reader() {
		byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
			new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0], -64, -64, 4, 4, new int[17], new int[0]);
		return new FluvialReader(new StoredForm(new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63,
			new ReadParameters()), new StoredForm.Tile[]{tile}, channels));
	}

	private record Reads(List<Boolean> finite, long requests, long distinctTiles, long granted) {}

	/** Rows start west of the certified tiles, in the water, or on land. */
	private static int start(int z) {
		return switch (Math.floorMod(z, 3)) {
			case 0 -> -60;
			case 1 -> -30;
			default -> -12;
		};
	}

	/** Rows of columns through one hybrid survey, in order or with the evidence as SectionRays uses it. */
	private static Reads rays(GeneratorContext terrain, FluvialReader reader, RowParallel pool, boolean parallel) {
		var granted = new AtomicLong();
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		try (var scan = new NativePublicationSurvey(terrain, MARKS, layout, NativePublicationSurveyTest.OWNED,
				tile -> tile.x0() >= -64, pool, SolveControl.NONE, bytes -> {
					granted.addAndGet(bytes);
					return true;
				})) {
			scan.enableHybrid(terrain, reader);
			scan.stage("PLAN");
			for (int z = 0; z < 32; z++) for (int x = 0; x < 32; x++) scan.request(x, z);
			scan.prepare();
			scan.stage("RESOLVE");
			Runnable kept = () -> fail("nothing needs the room");
			assertNull(scan.rayEvidence(0, 0, kept), "a domain without the ownership guarantee");
			if (parallel) scan.certifiedOwnership();
			var finite = new ArrayList<Boolean>();
			long held = granted.get();
			RayEvidence evidence = scan.rayEvidence(1024, 1024, kept);
			assertEquals(held, granted.get(), "the drained renderer pays for the evidence");
			assertEquals(parallel, evidence != null);
			if (evidence != null) {
				int lanes = evidence.lanes();
				assertEquals(pool.threads(), lanes);
				for (int pass = 0; pass < 2; pass++) {
					var open = evidence;
					evidence.rows().forTasks(lanes, lane -> {
						for (int z = -30 + lane; z < 60; z += open.lanes()) {
							for (int x = start(z); x < 60; x++) open.probe(lane, x, z);
							open.row(lane, false);
						}
					});
					if (pass == 0) evidence.settle();
				}
			}
			int provedRows = 0;
			for (int z = -30; z < 60; z++) {
				boolean proved = evidence != null;
				for (int x = start(z); proved && x < 60; x++) proved = evidence.probe(0, x, z) == Finite.PROVED;
				if (evidence != null) evidence.row(0, proved);
				if (proved) provedRows++;
				for (int x = start(z); x < 60; x++) finite.add(proved || scan.finiteHeight(x, z));
			}
			assertEquals(evidence != null, provedRows > 0 && provedRows < 90);
			if (evidence != null) {
				evidence.close();
				for (int i = 0; i < 3; i++) scan.rayEvidence(1024, 1024, kept).close();
				assertEquals(held, granted.get(), "the borrowed credit has returned");
			}
			var counters = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			return new Reads(finite, counters.get("requests").getAsLong(), counters.get("distinctTiles").getAsLong(), granted.get());
		}
	}

	/** Grants everything until it is closed. Then only credit that the survey already holds can pay. */
	static final class Account implements PublicationMemory {
		private boolean closed;

		@Override public boolean reserve(long bytes) { return !this.closed; }
		@Override public AdmissionCollector.Reading measure(long bytes) { return new AdmissionCollector.Reading(0, false); }
	}

	/** Unspent credit in bytes, while there is no replay. */
	static long credit(NativePublicationSurvey scan, Account account) {
		boolean closed = account.closed;
		account.closed = true;
		long held = 0;
		for (long bytes = 1L << 40; bytes > 0; bytes >>= 1) if (scan.reserve(bytes)) held += bytes;
		scan.releaseReplay();
		account.closed = closed;
		return held;
	}

	/**
	 * One FULL render when the replay leaves this many bytes beyond the renderer, without evidence (loan 0) or with it on that
	 * same credit. Null when refused.
	 */
	private static Boolean fullRender(GeneratorContext terrain, FluvialReader reader, RowParallel pool, long left, long loan,
			long squares) {
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var lane = NativePublicationSurvey.nativeLane(terrain, layout);
		long render = lane.totalBytes() - lane.cacheBytes();
		var key = FilterFiniteProofTest.testKey(layout);
		var account = new Account();
		try (var epoch = new ChangeSet.Lease(key.surface().revision());
			 var scan = new NativePublicationSurvey(terrain, MARKS, layout, NativePublicationSurveyTest.OWNED, tile -> true, pool,
				SolveControl.NONE, account)) {
			scan.enableHybrid(terrain, reader);
			scan.bindFinite(epoch, key.surface(), key.ownership(), 1);
			scan.certifiedOwnership();
			scan.stage("PLAN");
			scan.request(-40, 8);
			scan.prepare();
			scan.stage("RESOLVE");
			assertTrue(scan.reserve(1L << 24));
			scan.releaseReplay();
			account.closed = true;
			long whole = credit(scan, account);
			var withdrawn = new AtomicInteger();
			var evidence = loan == 0 ? null : scan.rayEvidence(1024, 1024, withdrawn::incrementAndGet);
			assertEquals(loan, whole - credit(scan, account));
			if (evidence != null) {
				evidence.probe(0, -20, 8);
				evidence.row(0, false);
				evidence.settle();
			}
			assertTrue(scan.reserve(whole - render - left), "the replay takes the rest");
			Boolean finite;
			try {
				finite = scan.finiteHeight(40, 9);
				assertEquals(1, scan.finiteCounts().fallbacks(), "a FULL tile was rendered");
			} catch (IllegalStateException refused) {
				assertEquals(account.refusal(NativePublicationSurvey.grant(-left)).getMessage(), refused.getMessage());
				finite = null;
			}
			if (evidence != null) {
				boolean kept = left >= loan - squares;
				assertEquals(kept ? 0 : 1, withdrawn.get(), "taken back only when the squares are not enough");
				assertEquals(kept, evidence.ready());
				evidence.close();
			}
			scan.releaseReplay();
			assertEquals(whole, credit(scan, account));
			return finite;
		}
	}

	@Test
	void aFullRenderIsRefusedOnlyWhereItIsWithoutTheEvidence() {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		try (var reader = SectionRaysTest.lakeShoreReader(40, 8); var pool = new RowParallel(4)) {
			var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
			var grid = LightFiniteEvidence.Grid.of(new Bounds(-64, -64, 64, 64), layout.blocks().size());
			long squares = grid.squareBytes();
			long loan = 1024 + grid.tileBytes() + squares + pool.threads() * (1024 + LightFiniteEvidence.Grid.laneBytes());
			// The whole loan fits, the squares have to go, they are just enough, and one byte less. Then the limits without evidence.
			for (long left : new long[]{loan, loan - 1, loan - squares, loan - squares - 1, 0, -1}) {
				Boolean expected = left < 0 ? null : true;
				assertEquals(expected, fullRender(terrain, reader, pool, left, 0, squares), "without evidence " + left);
				assertEquals(expected, fullRender(terrain, reader, pool, left, loan, squares), "with evidence " + left);
			}
		} finally {
			terrain.close();
		}
	}

	@Test
	void aHybridSurveyAnswersAndCountsTheSameWithoutRenderingAPatch() {
		String property = "rtf.fluvial.memoryMetrics", old = System.getProperty(property);
		System.setProperty(property, "true");
		// Land east of x = -20, so rows cross an ordered shore, certified tiles and the one complete page.
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> x >= -20 || z > 10, new AtomicInteger());
		try (var reader = reader(); var pool = new RowParallel(4)) {
			var ordered = rays(terrain, reader, pool, false);
			assertTrue(ordered.finite.contains(true) && ordered.finite.contains(false));
			assertEquals(ordered, rays(terrain, reader, pool, true));
		} finally {
			terrain.close();
			if (old == null) System.clearProperty(property);
			else System.setProperty(property, old);
		}
	}
}
