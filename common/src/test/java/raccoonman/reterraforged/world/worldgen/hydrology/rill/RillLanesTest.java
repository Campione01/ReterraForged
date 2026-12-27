package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataOutputStream;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ProductionBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Survey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Routes fitted ahead on worker lanes give the plan, the metrics and the first failure of a single thread. */
class RillLanesTest {
	private static final long AMPLE_BYTES = 1L << 30;

	@ParameterizedTest
	@ValueSource(ints = {1, 2, 16})
	void lanesGiveTheSingleThreadsPlan(int workers) throws Exception {
		var island = new Island(SolveControl.NONE);
		var serialSites = new AtomicInteger();
		var expected = island.plan(counted(island::site, serialSites), null, new ArrayList<>());
		var metrics = expected.metrics();
		assertTrue(metrics.fittedSources() > 30 && metrics.fittedSources() < metrics.eligibleSources(), metrics::toString);
		assertTrue(metrics.fittedChains() > 0 && metrics.fittedChains() < metrics.candidateChains(), metrics::toString);
		// Each group has a regular spill and a lower tarn spill. Both can now use the receiving river's
		// level banks, so every outlet must fit. The lake chains still exercise refusals.
		int repeats = Island.STRIPS / Island.KINDS.length;
		assertEquals(2 * repeats, metrics.requiredOutlets(), metrics::toString);
		assertEquals(metrics.requiredOutlets(), metrics.fittedOutlets(), metrics::toString);
		assertTrue(expected.plan().hasSpecialRoles(), "a tarn spillway was fitted");

		var coordinatorSites = new AtomicInteger();
		var laneSites = new AtomicInteger();
		var grants = new ArrayList<Long>();
		try (var rows = new RowParallel(workers, null, SolveControl.NONE)) {
			var lanes = new RillLanes(rows, () -> counted(island::site, laneSites), AMPLE_BYTES);
			assertEquals(expected, island.plan(counted(island::site, coordinatorSites), lanes, grants));
		}
		if (workers == 1) {
			assertEquals(0, laneSites.get());
			assertEquals(serialSites.get(), coordinatorSites.get());
		} else {
			// Sources in neighbouring rows compete for the same ground, so the second of a pair is fitted again.
			assertTrue(coordinatorSites.get() > 0 && coordinatorSites.get() < serialSites.get() / 2, coordinatorSites::toString);
			assertTrue(laneSites.get() + coordinatorSites.get() > serialSites.get());
		}
		assertEquals(island.coarseBytes() + expected.plan().bytes(), grants.getLast().longValue());
		// Pin the serial plan including the newly connected outlets. All three lane counts must first match it in full.
		assertEquals("b400773e36a337bc7d2336206fb4da7fa7aeaeeabb565a48311371128e497dda", digest(expected), metrics::toString);
	}

	@Test
	void lanesStayInsideTheBytesTheCallerHolds() {
		var island = new Island(SolveControl.NONE);
		var expected = island.plan(island::site, null, new ArrayList<>());
		long serialPeak = island.coarseBytes() + TarnSpillway.searchBytes(Island.SPACING)
			+ RillPlan.actualBuilderBytes(expected.plan().columns().size());
		for (long held : new long[] {0, serialPeak, AMPLE_BYTES}) {
			var laneSites = new AtomicInteger();
			var grants = new ArrayList<Long>();
			try (var rows = new RowParallel(8, null, SolveControl.NONE)) {
				var lanes = new RillLanes(rows, () -> counted(island::site, laneSites), held);
				assertEquals(expected, island.plan(island::site, lanes, grants));
			}
			assertEquals(held > 0, laneSites.get() > 0);
			long peak = grants.stream().mapToLong(Long::longValue).max().orElseThrow();
			assertTrue(peak <= Math.max(held, serialPeak), peak + " bytes against " + held);
		}
	}

	@Test
	void theFirstFailureInPlanningOrderIsReported() {
		var island = new Island(SolveControl.NONE);
		// Both failures lie on the first survey rows of a source: the later route may meet its own first.
		Survey broken = (x, z) -> {
			int strip = island.strip(z);
			if (island.kind(strip) == Island.SOURCE && strip > 20 && x < Island.HEAD_X - 3) throw new IllegalStateException("strip " + strip);
			return island.site(x, z);
		};
		var serial = assertThrows(IllegalStateException.class, () -> island.plan(broken, null, new ArrayList<>()));
		var grants = new ArrayList<Long>();
		try (var rows = new RowParallel(8, null, SolveControl.NONE)) {
			var lanes = new RillLanes(rows, () -> broken, AMPLE_BYTES);
			var ahead = assertThrows(IllegalStateException.class, () -> island.plan(broken, lanes, grants));
			assertEquals(serial.getMessage(), ahead.getMessage());
		}
		assertEquals(0L, grants.getLast().longValue());
	}

	@Test
	void aCancelledSolveStopsTheLanes() {
		var cancelled = new AtomicBoolean();
		var island = new Island(new SolveControl() {
			@Override public boolean cancelled() { return cancelled.get(); }
			@Override public void progress(String stage, double fraction) {}
		});
		var grants = new ArrayList<Long>();
		try (var rows = new RowParallel(4, null, island.input.control)) {
			var lanes = new RillLanes(rows, () -> (x, z) -> {
				cancelled.set(true);
				return island.site(x, z);
			}, AMPLE_BYTES);
			assertThrows(CancellationException.class, () -> island.plan(island::site, lanes, grants));
		}
		assertTrue(cancelled.get(), "a lane was surveying");
		assertEquals(0L, grants.getLast().longValue());
	}

	@Test
	void aPauseEndsTheLanesAfterTheirRoute() {
		var allowance = new Allowance(0);
		var parkedReaders = new ArrayList<Reader>();
		allowance.parked = () -> allowance.readers.forEach(reader -> {
			parkedReaders.add(reader);
			reader.retired = true;
		});
		allowance.plan();
		assertTrue(parkedReaders.size() >= 2, "two lanes were running");
		// Each lane may finish its route, and one more when it had asked just before the pause. A route crosses two strips at most.
		int strips = parkedReaders.stream().mapToInt(reader -> reader.stripsAtRetirement).sum();
		assertTrue(strips <= 4 * parkedReaders.size(), strips + " strips surveyed by " + parkedReaders.size() + " lanes before the pause took effect");
		assertTrue(parkedReaders.stream().noneMatch(reader -> reader.usedLater), "a lane kept its working state through the pause");
	}

	@Test
	void aLowerAllowanceEndsTheLanesBeyondIt() {
		var allowance = new Allowance(1);
		allowance.plan();
		// More than two routes: the lane went on after the allowance had fallen to one.
		var staying = allowance.readers.stream().filter(reader -> reader.strips.size() > 4).sorted((a, b) -> Integer.compare(a.firstSite, b.firstSite)).toList();
		assertTrue(staying.size() >= 2, "several windows were fitted");
		for (int i = 1; i < staying.size(); i++) {
			assertTrue(staying.get(i - 1).lastSite < staying.get(i).firstSite, "two lanes stayed at work under an allowance of one");
		}
	}

	/** Four workers until two lanes are surveying, then the given number. A paused coordinator is admitted with four again. */
	private static final class Allowance implements LiveSolveControl {
		private static final int WORKERS = 4;
		final List<Reader> readers = Collections.synchronizedList(new ArrayList<>());
		final AtomicInteger sites = new AtomicInteger();
		final CountDownLatch surveying = new CountDownLatch(2);
		final AtomicBoolean changed = new AtomicBoolean();
		final int later;
		volatile int workers = WORKERS;
		Runnable parked = () -> {};

		Allowance(int later) { this.later = later; }

		void plan() {
			var expected = new Island(SolveControl.NONE);
			var island = new Island(this);
			try (var rows = new RowParallel(WORKERS, ProductionBatches.of(this), this)) {
				var lanes = new RillLanes(rows, () -> new Reader(this, island), AMPLE_BYTES);
				assertEquals(expected.plan(expected::site, null, new ArrayList<>()), island.plan(island::site, lanes, new ArrayList<>()));
			}
			assertEquals(this.later == 0 ? WORKERS : this.later, this.workers, "the allowance has changed");
		}

		@Override public int checkpoint(boolean await) {
			if (await && this.workers == 0) {
				this.parked.run();
				this.workers = WORKERS;
			}
			return this.workers;
		}

		@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) {}
	}

	/** The survey of one lane. It notes the strips it was asked about and when. */
	private static final class Reader implements Survey {
		private final Allowance allowance;
		private final Island island;
		final Set<Integer> strips = new HashSet<>();
		int firstSite, lastSite;
		int stripsAtRetirement;
		volatile boolean retired, usedLater;

		Reader(Allowance allowance, Island island) {
			this.allowance = allowance;
			this.island = island;
			allowance.readers.add(this);
		}

		@Override public Site at(int x, int z) {
			if (this.retired) this.usedLater = true;
			this.lastSite = this.allowance.sites.incrementAndGet();
			if (this.strips.isEmpty()) {
				this.firstSite = this.lastSite;
				this.allowance.surveying.countDown();
				this.awaitSecondLane();
				if (this.allowance.changed.compareAndSet(false, true)) this.allowance.workers = this.allowance.later;
			}
			this.strips.add(this.island.strip(z));
			if (!this.retired) this.stripsAtRetirement = this.strips.size();
			return this.island.site(x, z);
		}

		private void awaitSecondLane() {
			try {
				assertTrue(TestDeadlines.await(this.allowance.surveying, 10, TimeUnit.SECONDS), "a second lane");
			} catch (InterruptedException stopped) {
				Thread.currentThread().interrupt();
				throw new CancellationException("the lane was stopped");
			}
		}
	}

	private static Survey counted(Survey survey, AtomicInteger sites) {
		return (x, z) -> {
			sites.incrementAndGet();
			return survey.at(x, z);
		};
	}

	private static String digest(RillPlanner.Result result) throws Exception {
		var digest = MessageDigest.getInstance("SHA-256");
		try (var stream = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
			for (var c : result.plan().columns()) {
				stream.writeInt(c.x());
				stream.writeInt(c.z());
				stream.writeInt(c.bedY());
				stream.writeInt(c.waterY());
				stream.writeByte(c.role().ordinal());
			}
			stream.writeUTF(result.metrics().toString());
			stream.writeUTF(result.witnesses().toString());
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	/** Strips of rough ground, each with one river head, lake or tarn draining east. */
	private static final class Island {
		static final int SPACING = 8, WIDTH = 40, STRIPS = 170, STRIP_ROWS = 4;
		static final int SOURCE = 0, PAIR = 1, CHAIN = 2, OUTLET = 3, TARN_CHAIN = 4, TARN_OUTLET = 5;
		private static final int HEAD = 16, HEAD_X = HEAD * SPACING;
		private static final int[] KINDS = {SOURCE, PAIR, SOURCE, CHAIN, SOURCE, OUTLET, PAIR, TARN_CHAIN, SOURCE, TARN_OUTLET};
		final HydrologyInput input;
		final ErosionState state;
		final FlowRouting routing;
		final ChannelNetwork network;
		private final int[] streamAtRow, upperAtStrip, lowerAtStrip;

		Island(SolveControl control) {
			var lattice = new Lattice(WIDTH, STRIPS * STRIP_ROWS + 4, SPACING);
			float[] height = new float[lattice.size], driver = new float[lattice.size], rain = new float[lattice.size];
			byte[] kind = new byte[lattice.size], owned = new byte[lattice.size];
			Arrays.fill(height, 82);
			Arrays.fill(driver, 1);
			Arrays.fill(rain, 1);
			Arrays.fill(kind, HydrologyInput.LAND);
			Arrays.fill(owned, (byte) 1);
			var parameters = new ChannelNetwork.Parameters().set("areaChannel", "400");
			parameters.wiggle = 0;
			this.state = new ErosionState(lattice, height, owned, driver, rain, 62);
			this.routing = new FlowRouting(lattice);
			Arrays.fill(this.routing.receiver, -1);
			Arrays.fill(this.routing.direction, (byte) -1);
			this.upperAtStrip = new int[STRIPS];
			this.lowerAtStrip = new int[STRIPS];
			for (int strip = 0; strip < STRIPS; strip++) {
				int row = this.row(strip);
				switch (this.kind(strip)) {
					case SOURCE -> this.source(row);
					case PAIR -> {
						this.source(row);
						this.source(row + 1);
					}
					default -> this.lake(strip, row, driver);
				}
			}
			this.input = new HydrologyInput(0, 0, SPACING, WIDTH, lattice.height, 62, height, kind, owned, driver, rain,
				ErosionParameters.builder().build(), parameters, new ReadParameters(), control);
			try (var rows = new RowParallel(1)) {
				this.routing.buildStack(this.state, rows);
			}
			this.network = ChannelNetwork.extract(this.state, this.routing, parameters, 0, 0);
			this.streamAtRow = new int[lattice.height];
			for (int i = 0; i < this.network.streams.size(); i++) this.streamAtRow[this.network.streams.get(i).nodes[0] / WIDTH] = i;
		}

		int kind(int strip) { return KINDS[strip % KINDS.length]; }
		int strip(int z) { return Math.clamp(Math.floorDiv(z - 2 * SPACING, STRIP_ROWS * SPACING), 0, STRIPS - 1); }
		/** Tarns lie below the freeboard that the ordinary lake pass asks for. */
		private int fall(int strip) { return this.kind(strip) >= TARN_CHAIN ? 26 : 0; }
		private int row(int strip) { return strip * STRIP_ROWS + 3; }

		private void source(int row) {
			for (int x = 1; x < WIDTH - 1; x++) {
				int node = row * WIDTH + x;
				this.state.z[node] = 81 + (HEAD - x) * 2;
				this.routing.area[node] = x < HEAD ? 180 + x * 8 : 400 + x * 20;
				this.east(node);
			}
			this.state.makeFixedOutlet(row * WIDTH + WIDTH - 1, 62);
		}

		private void lake(int strip, int row, float[] driver) {
			boolean outlet = this.kind(strip) == OUTLET || this.kind(strip) == TARN_OUTLET;
			int fall = this.fall(strip);
			int donor = row * WIDTH + 5;
			int upper = this.state.addLake(100 - fall, donor + 1);
			this.upperAtStrip[strip] = upper;
			this.state.lakeId.set(donor, upper);
			this.state.flags[donor] |= NodeFlags.LAKE;
			this.state.flags[donor + 1] |= NodeFlags.LAKE_OUTLET;
			this.east(donor);
			for (int x = 6; x < 9; x++) this.east(row * WIDTH + x);
			if (fall != 0) driver[donor] = Drivers.MOUNTAIN;
			if (outlet) {
				for (int x = 9; x < WIDTH - 1; x++) {
					int node = row * WIDTH + x;
					this.state.z[node] = 95 - fall - (x - 9);
					this.routing.area[node] = 410 + x;
					this.east(node);
				}
				this.state.makeFixedOutlet(row * WIDTH + WIDTH - 1, 62);
			} else {
				int lower = this.state.addLake(92 - fall, -1);
				this.lowerAtStrip[strip] = lower;
				this.state.lakeId.set(row * WIDTH + 9, lower);
				this.state.flags[row * WIDTH + 9] |= NodeFlags.LAKE;
				if (fall != 0) driver[row * WIDTH + 9] = Drivers.MOUNTAIN;
			}
		}

		private void east(int node) {
			this.routing.receiver[node] = node + 1;
			this.routing.direction[node] = 0;
		}

		Site site(int x, int z) {
			int strip = this.strip(z), kind = this.kind(strip), row = this.row(strip);
			int across = z - row * SPACING;
			if (kind == PAIR && across > SPACING / 2) {
				row++;
				across -= SPACING;
			}
			across = Math.abs(across);
			double rough = 1.6 * noise(strip, x / 7.0, z / 7.0) + noise(strip + 7919, x / 3.0, z / 3.0);
			double bank = across * 0.45;
			if (kind == SOURCE || kind == PAIR) {
				if (x >= HEAD_X && across <= 1) return new Site(78, 80, -1, this.streamAtRow[row], true);
				return dry(80.6 + Math.max(0, HEAD_X - x) * 0.28 + bank + (strip % 4 == 0 ? 2.5 : 0.7) * rough);
			}
			boolean outlet = kind == OUTLET || kind == TARN_OUTLET;
			int fall = this.fall(strip);
			if (x >= 32 && x <= 43 && across <= 3) return new Site(96 - fall, 100 - fall, this.upperAtStrip[strip], -1, true);
			if (x >= 68 && across <= 2) return new Site(89 - fall, 92 - fall, outlet ? -1 : this.lowerAtStrip[strip], outlet ? this.streamAtRow[row] : -1, true);
			double grade = x < 44 ? 101 + (44 - x) * 0.1 : 101 - (x - 44) * 8.5 / 24;
			return dry(grade - fall + across * 0.8 + (strip % 20 < 10 ? 0.4 : 1.5) * rough);
		}

		private static Site dry(double height) {
			return new Site((int) Math.floor(height), Site.NO_WATER, -1, -1, true);
		}

		private static double noise(int seed, double x, double z) {
			int x0 = (int) Math.floor(x), z0 = (int) Math.floor(z);
			double fx = x - x0, fz = z - z0;
			double north = corner(seed, x0, z0) * (1 - fx) + corner(seed, x0 + 1, z0) * fx;
			double south = corner(seed, x0, z0 + 1) * (1 - fx) + corner(seed, x0 + 1, z0 + 1) * fx;
			return north * (1 - fz) + south * fz;
		}

		private static double corner(int seed, int x, int z) {
			long mixed = seed * 0x9e3779b97f4a7c15L ^ x * 0xc2b2ae3d27d4eb4fL ^ z * 0x165667b19e3779f9L;
			mixed = (mixed ^ mixed >>> 31) * 0xbf58476d1ce4e5b9L;
			return ((mixed ^ mixed >>> 29) & 0xffff) / 32767.5 - 1;
		}

		long coarseBytes() {
			return RillPlanner.coarseBytes(this.state.flags.length, SPACING);
		}

		RillPlanner.Result plan(Survey survey, RillLanes lanes, List<Long> grants) {
			return RillPlanner.planForPreparation(this.input, this.state, this.routing, this.network, survey, grants::add, lanes);
		}
	}
}
