package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.CoarsePoint;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DeltaColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * A landmass whose one large river comes to the head of a shallow bay, prepared in both modes with its delta and without. Everything is
 * looked at block by block through the reader.
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class RiverDeltaSolveTest {
	private static final long SEED = 42L;
	private static final String SWITCH = "rtf.fluvial.deltas";
	/** Heights below are given in blocks. */
	private static final float BLOCK = 1.5F / TestContexts.preset().world().properties.worldHeight;
	/** The bay cuts into the east side of the land. The river falls east along z = 0 to its head. */
	private static final int WEST = -800, EAST = 800, HALF_LENGTH = 600, BAY_HEAD = 100, BAY_HALF = 350;
	/** Steep slopes beside the river and a shallow sea before it: it brings much and has little to fill. Blocks, and blocks per block. */
	private static final double SEA_DEPTH = 0.8, FALL_EAST = 0.15, FALL_TO_RIVER = 0.5;
	/** A node of the lattice in the bay, two nodes before the coast, between the points by which landmasses are found. Blocks. */
	private static final int SPECK_X = 112, SPECK_Z = 8, SPECK_HALF = 4;
	private static final double SPECK_HEIGHT = 0.4;
	/** Half of the sediment of the last of thirty parts of the landscape's age. */
	private static final double DEPOSITED_SHARE = 0.5 / 30.0;
	/** Land lies beside an arm when it begins this near to the edge of its water: blocks, and a share of half its width. */
	private static final double BESIDE_BLOCKS = 5.0, BESIDE_SHARE = 0.24;

	/** @param with the delta solved with one worker, {@code parallel} the same with sixteen, {@code without} a solve that builds none */
	private record Solved(HydrologyInput input, LandmassPreparation.Computed with, LandmassPreparation.Computed parallel,
		LandmassPreparation.Computed without) {}

	private static Solved full, quick;

	@BeforeAll
	static void solve() {
		TestContexts.bootstrapMinecraft();
		full = solve(ComputationProfile.STANDARD);
		quick = solve(ComputationProfile.FAST);
	}

	private static Solved solved(String mode) { return mode.equals("full") ? full : quick; }

	private static ComputationProfile profile(String mode) { return mode.equals("full") ? ComputationProfile.STANDARD : ComputationProfile.FAST; }

	static boolean bay(int x, int z, Cell cell, float water) {
		boolean land = x >= WEST && x <= EAST && Math.abs(z) <= HALF_LENGTH && (x <= BAY_HEAD || Math.abs(z) >= BAY_HALF);
		double height = land ? 1.0 + FALL_EAST * Math.max(0, BAY_HEAD - x) + FALL_TO_RIVER * Math.abs(z) : -SEA_DEPTH;
		cell.height = water + (float) (height * BLOCK);
		return land;
	}

	private static Preset preset() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().landscapeAge = FluvialErosionSettings.LANDSCAPE_AGE_MAX;
		return preset;
	}

	private static Solved solve(ComputationProfile profile) {
		var input = new AtomicReference<HydrologyInput>();
		var one = compute(profile, 1, RiverDeltaSolveTest::bay, input);
		var parallel = compute(profile, 16, RiverDeltaSolveTest::bay, input);
		return new Solved(input.get(), one, parallel, withoutDeltas(profile, RiverDeltaSolveTest::bay, input));
	}

	private static LandmassPreparation.Computed withoutDeltas(ComputationProfile profile, CanonicalWorldFixture.Surface terrain,
		AtomicReference<HydrologyInput> input) {
		String given = System.getProperty(SWITCH);
		try {
			System.setProperty(SWITCH, "false");
			return compute(profile, 16, terrain, input);
		} finally {
			if (given == null) System.clearProperty(SWITCH);
			else System.setProperty(SWITCH, given);
		}
	}

	private static LandmassPreparation.Computed compute(ComputationProfile profile, int workers, CanonicalWorldFixture.Surface terrain,
		AtomicReference<HydrologyInput> input) {
		var preparation = CanonicalWorldFixture.preparation(preset(), SEED, () -> 2L << 30, terrain, new AtomicInteger());
		var work = PreparationWork.fixed(workers, Thread.NORM_PRIORITY - 1, () -> false);
		var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(new BlockPos(0, 64, 0), work));
		var plan = assertInstanceOf(LandmassPreparation.Plan.class,
			preparation.plan(resolved.descriptor(), new LandmassPreparation.Named(FluvialQuality.DRAFT), profile));
		preparation.solveInputForTest(input::set);
		return assertInstanceOf(LandmassPreparation.Computed.class, preparation.compute(plan, work));
	}

	/** The columns around the delta, with it and without. */
	private static final class Window {
		final int x0, z0, width, height;
		/** Ground or bed, and the level of the water or NaN. */
		final double[] before, after, waterBefore, waterAfter;
		final byte[] formBefore, formAfter;
		final BitSet ownedBefore = new BitSet(), cells = new BitSet();
		/** Raw ground, and the width of the arm that a column belongs to, blocks. */
		final double[] raw, armWidth;
		final double sea;

		Window(Solved solved) {
			var in = solved.input;
			StoredForm with = solved.with.coreResult().stored, without = solved.without.coreResult().stored;
			int[] at = with.vectors.deltas.cells();
			int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
			for (int c = 0; c < at.length; c += 2) {
				minX = Math.min(minX, at[c]);
				maxX = Math.max(maxX, at[c]);
				minZ = Math.min(minZ, at[c + 1]);
				maxZ = Math.max(maxZ, at[c + 1]);
			}
			x0 = (minX - 2) * DeltaColumns.CELL;
			z0 = (minZ - 2) * DeltaColumns.CELL;
			width = (maxX - minX + 5) * DeltaColumns.CELL;
			height = (maxZ - minZ + 5) * DeltaColumns.CELL;
			int n = width * height;
			before = new double[n];
			after = new double[n];
			raw = new double[n];
			armWidth = new double[n];
			waterBefore = new double[n];
			waterAfter = new double[n];
			formBefore = new byte[n];
			formAfter = new byte[n];
			sea = in.seaLevel;
			for (int c = 0; c < at.length; c += 2) {
				for (int k = 0; k < DeltaColumns.CELL; k++) {
					int from = index(at[c] * DeltaColumns.CELL, at[c + 1] * DeltaColumns.CELL + k);
					cells.set(from, from + DeltaColumns.CELL);
				}
			}
			var sample = new BlockSample();
			try (var old = new FluvialReader(without); var now = new FluvialReader(with)) {
				for (int k = 0; k < n; k++) {
					int x = x0 + k % width, z = z0 + k / width;
					raw[k] = ground(in, x, z);
					old.sample(x, z, raw[k], sample);
					ownedBefore.set(k, sample.owned);
					before[k] = sample.owned ? sample.height : raw[k];
					waterBefore[k] = sample.owned ? sample.water : raw[k] < sea ? sea : Double.NaN;
					formBefore[k] = sample.landform;
					now.sample(x, z, raw[k], sample);
					after[k] = sample.owned ? sample.height : raw[k];
					waterAfter[k] = sample.owned ? sample.water : raw[k] < sea ? sea : Double.NaN;
					formAfter[k] = sample.landform;
					armWidth[k] = sample.channelWidth;
				}
			}
		}

		int index(int x, int z) { return (z - z0) * width + x - x0; }

		boolean wet(int at) { return Double.isFinite(waterAfter[at]); }

		/** All columns that are joined to these through the sides of columns of the same sort. */
		BitSet flood(BitSet from, java.util.function.IntPredicate sort) {
			var reached = new BitSet();
			var queue = new ArrayDeque<Integer>();
			from.stream().filter(sort).forEach(at -> {
				reached.set(at);
				queue.add(at);
			});
			while (!queue.isEmpty()) {
				for (int next : beside(queue.remove())) {
					if (next < 0 || next >= after.length || reached.get(next) || !sort.test(next)) continue;
					reached.set(next);
					queue.add(next);
				}
			}
			return reached;
		}

		/** The columns at the four sides of one. Those outside of the window have no valid index. */
		private int[] beside(int at) {
			int x = at % width;
			return new int[] {x > 0 ? at - 1 : -1, x < width - 1 ? at + 1 : -1, at - width, at + width};
		}

		/** The outermost columns of the arms: no column of an arm within its width lies more steps down from the river. */
		BitSet armEnds() {
			int[] steps = new int[after.length];
			var queue = new ArrayDeque<Integer>();
			for (int at = 0; at < steps.length; at++) if (formAfter[at] == BlockSample.CHANNEL) queue.add(at);
			while (!queue.isEmpty()) {
				int at = queue.remove();
				for (int next : beside(at)) {
					if (next < 0 || next >= steps.length || steps[next] > 0 || formAfter[next] != BlockSample.DELTA_ARM) continue;
					steps[next] = steps[at] + 1;
					queue.add(next);
				}
			}
			var ends = new BitSet();
			for (int at = 0; at < steps.length; at++) if (steps[at] > 0 && outermost(steps, at)) ends.set(at);
			return ends;
		}

		private boolean outermost(int[] steps, int at) {
			int near = (int) Math.ceil(armWidth[at]), x = at % width, z = at / width;
			for (int j = Math.max(0, z - near); j <= Math.min(height - 1, z + near); j++) {
				for (int i = Math.max(0, x - near); i <= Math.min(width - 1, x + near); i++) if (steps[j * width + i] > steps[at]) return false;
			}
			return true;
		}

		/** Whether some straight line through a column has land on both sides of it, no more than so many blocks apart. */
		boolean betweenLand(int at, double most) {
			for (int degrees = 0; degrees < 180; degrees += 5) {
				double dx = Math.cos(Math.toRadians(degrees)), dz = Math.sin(Math.toRadians(degrees));
				if (toLand(at, dx, dz, most) + toLand(at, -dx, -dz, most) <= most) return true;
			}
			return false;
		}

		private double toLand(int at, double dx, double dz, double most) {
			for (double blocks = 0.5; blocks <= most; blocks += 0.5) {
				int x = (int) Math.floor(at % width + 0.5 + blocks * dx), z = (int) Math.floor(at / width + 0.5 + blocks * dz);
				if (x < 0 || z < 0 || x >= width || z >= height) break;
				if (!wet(z * width + x)) return blocks;
			}
			return Double.POSITIVE_INFINITY;
		}
	}

	/** Raw ground between the nodes of the lattice, blocks. */
	private static double ground(HydrologyInput in, int x, int z) {
		double u = (x - in.originX) / in.spacing, v = (z - in.originZ) / in.spacing;
		int i = (int) u, j = (int) v, at = j * in.width + i;
		double a = u - i, b = v - j;
		return (1 - b) * ((1 - a) * in.baseElevation[at] + a * in.baseElevation[at + 1])
			+ b * ((1 - a) * in.baseElevation[at + in.width] + a * in.baseElevation[at + in.width + 1]);
	}

	/** The report of the one delta. */
	private static Map<?, ?> delta(LandmassPreparation.Computed computed) {
		var report = (Map<?, ?>) computed.coreResult().statistics.get("19_riverDeltas");
		assertEquals(1, report.get("DELTA"), () -> "one river builds a delta: " + report);
		return (Map<?, ?>) ((List<?>) report.get("deltas")).getFirst();
	}

	@ParameterizedTest
	@ValueSource(strings = {"full", "quick"})
	void everyArmComesFromTheRiverAndReachesTheSea(String mode) {
		var solved = solved(mode);
		var report = delta(solved.with);
		assertEquals("NONE", report.get("result"), () -> "the delta fails: " + report);
		int mouths = (Integer) report.get("mouths");
		assertTrue(mouths >= 2, () -> "the river does not divide: " + report);

		var window = new Window(solved);
		int n = window.after.length;
		var sea = new BitSet();
		for (int at = 0; at < n; at++) if (!window.cells.get(at) && window.formBefore[at] != BlockSample.CHANNEL && window.raw[at] < window.sea) sea.set(at);
		var open = window.flood(sea, window::wet);
		int arms = 0, river = 0;
		var coast = new BitSet();
		for (int at = 0; at < n; at++) {
			if (window.formAfter[at] == BlockSample.DELTA_ARM) {
				arms++;
				assertTrue(open.get(at), "an arm is closed");
			}
			if (window.formAfter[at] == BlockSample.CHANNEL && open.get(at)) river++;
			if (Double.isNaN(window.waterBefore[at])) coast.set(at);
		}
		int columns = arms, joined = river;
		assertTrue(columns > 500, () -> "only " + columns + " columns of arms");
		assertTrue(joined > 100, () -> "only " + joined + " columns of the river are joined to its arms");

		// An arm ends where the land beside it ends. One block more on either side for the grid.
		var ends = window.armEnds();
		assertTrue(ends.cardinality() >= mouths, () -> ends.cardinality() + " ends of " + mouths + " mouths");
		ends.stream().forEach(at -> {
			double half = window.armWidth[at] / 2;
			assertTrue(window.betweenLand(at, 2 * (half + BESIDE_BLOCKS + BESIDE_SHARE * half + 1)), () -> "an arm runs on without land at "
				+ (window.x0 + at % window.width) + ", " + (window.z0 + at / window.width));
		});

		// Between two arms that run from the river to the sea lies land that no longer touches the coast.
		var main = window.flood(coast, at -> !window.wet(at));
		var rest = new BitSet();
		for (int at = 0; at < n; at++) if (window.formAfter[at] == BlockSample.DELTA && !main.get(at)) rest.set(at);
		int islands = 0;
		for (int at = rest.nextSetBit(0); at >= 0; at = rest.nextSetBit(at)) {
			var first = new BitSet();
			first.set(at);
			var island = window.flood(first, rest::get);
			if (island.cardinality() >= 50) islands++;
			rest.andNot(island);
		}
		int pieces = islands;
		assertTrue(pieces >= mouths - 1, () -> pieces + " islands between " + mouths + " mouths");
	}

	/** One node of land that belongs to no landmass stands in the sea on the line of the river: the water around it is part of the delta. */
	@ParameterizedTest
	@ValueSource(strings = {"full", "quick"})
	void aSpeckOfLandBeforeTheMouthLeavesNoHoleInTheDelta(String mode) {
		CanonicalWorldFixture.Surface terrain = (x, z, cell, water) -> {
			boolean land = bay(x, z, cell, water);
			if (Math.abs(x - SPECK_X) >= SPECK_HALF || Math.abs(z - SPECK_Z) >= SPECK_HALF) return land;
			cell.height = water + (float) (SPECK_HEIGHT * BLOCK);
			return true;
		};
		var input = new AtomicReference<HydrologyInput>();
		var with = compute(profile(mode), 16, terrain, input);
		var solved = new Solved(input.get(), with, with, withoutDeltas(profile(mode), terrain, input));
		var in = solved.input;
		int speck = (int) ((SPECK_Z - in.originZ) / in.spacing) * in.width + (int) ((SPECK_X - in.originX) / in.spacing);
		assertEquals(HydrologyInput.UNOWNED_LAND, in.nodeKind[speck], "the speck belongs to nobody");

		var report = delta(with);
		assertEquals("NONE", report.get("result"), () -> "the delta fails: " + report);
		var window = new Window(solved);
		var river = new BitSet();
		int arms = 0, water = 0;
		for (int at = 0; at < window.after.length; at++) if (window.formAfter[at] == BlockSample.CHANNEL) river.set(at);
		var joined = window.flood(river, at -> window.formAfter[at] == BlockSample.CHANNEL || window.formAfter[at] == BlockSample.DELTA_ARM);
		for (int at = 0; at < window.after.length; at++) {
			byte form = window.formAfter[at];
			if (form == BlockSample.DELTA_ARM) {
				arms++;
				assertTrue(joined.get(at), "an arm is cut off from its river");
			}
			int x = window.x0 + at % window.width, z = window.z0 + at / window.width;
			if (window.raw[at] >= window.sea || Math.abs(x - SPECK_X) >= in.spacing / 2 || Math.abs(z - SPECK_Z) >= in.spacing / 2) continue;
			water++;
			assertTrue(form == BlockSample.DELTA_ARM || form == BlockSample.DELTA, "raw sea beside the speck");
		}
		int columns = arms, looked = water;
		assertTrue(columns > 500, () -> "only " + columns + " columns of arms");
		assertTrue(looked > 0, "no water beside the speck");
	}

	@ParameterizedTest
	@ValueSource(strings = {"full", "quick"})
	void theSeaIsFilledWithTheSedimentAndNothingElseChanges(String mode) {
		var solved = solved(mode);
		var report = delta(solved.with);
		var window = new Window(solved);
		double laid = 0.0;
		int land = 0;
		for (int at = 0; at < window.after.length; at++) {
			if (!window.cells.get(at)) {
				assertEquals(window.before[at], window.after[at], "a column beside the delta");
				assertEquals(window.waterBefore[at], window.waterAfter[at], "the water beside the delta");
				continue;
			}
			if (window.waterBefore[at] == window.sea && window.raw[at] < window.sea) laid += Math.max(0.0, window.after[at] - window.before[at]);
			if (window.formAfter[at] == BlockSample.DELTA) {
				land++;
				assertTrue(window.after[at] >= window.sea && window.after[at] < window.sea + 4, "new land lies low");
			}
		}
		long volume = (Long) report.get("volume");
		double blocks = laid;
		int columns = land;
		assertTrue(columns > 2_000, () -> "only " + columns + " columns of new land");
		assertTrue(Math.abs(blocks - volume) <= 0.015 * volume, () -> blocks + " blocks laid down of " + volume);

		// All that the river can have brought is what is missing from the land. The stored heights are rounded.
		var tiles = solved.without.coreResult().stored;
		double lost = 0.0, rounded = 0.0, cell = solved.input.spacing * solved.input.spacing;
		for (int node = 0; node < solved.input.nodeKind.length; node++) {
			if (solved.input.nodeKind[node] != HydrologyInput.LAND) continue;
			int i = node % solved.input.width, j = node / solved.input.width;
			var tile = tiles.tiles[j / StoredForm.TILE * tiles.header.tilesX + i / StoredForm.TILE];
			if (tile == null) continue;
			double change = tile.dz[(j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO];
			lost += Math.max(0.0, -change * StoredForm.DZ_QUANTUM) * cell;
			rounded += StoredForm.DZ_QUANTUM / 2 * cell;
		}
		double most = DEPOSITED_SHARE * (lost + rounded);
		assertTrue(volume <= most && volume > most / 3, () -> "a sediment of " + volume + " blocks, at most " + most + " for the whole land");
	}

	/** The bounds in the delta's code may only save work. One that no longer fits the noise it stands for can pass every other test here. */
	@ParameterizedTest
	@CsvSource({
		"full, 8b007240593f5446a9f5c0d9e444bb5a9c967a49e44f04f7fa43d33105f6aa60",
		"quick, 55ccde4ddc7f3391f1ac5bd46d84e919b866b7e57ad579dbebb621689a94e27b"})
	void theDeltaIsTheSameToTheByte(String mode, String storedFormHash) {
		assertEquals(storedFormHash, solved(mode).with.storedFormHash().value());
	}

	@ParameterizedTest
	@ValueSource(strings = {"full", "quick"})
	void theNumberOfWorkersChangesNothingAndOnlyADeltaIsNamedInTheHeader(String mode) {
		var solved = solved(mode);
		assertEquals(solved.with.storedFormHash(), solved.parallel.storedFormHash());
		StoredForm with = solved.with.coreResult().stored, without = solved.without.coreResult().stored;
		assertTrue(with.header.read.riverDeltas && with.header.read.asMap().containsKey("riverDeltas"));
		assertFalse(without.header.read.riverDeltas || without.header.read.asMap().containsKey("riverDeltas"));
		assertEquals(null, without.vectors.deltas);
		assertArrayEquals(without.vectors.x, with.vectors.x, "the rivers keep their courses");
		assertArrayEquals(without.vectors.z, with.vectors.z);
		assertArrayEquals(without.vectors.width, with.vectors.width);
	}

	@ParameterizedTest
	@ValueSource(strings = {"full", "quick"})
	void theFilesAndThePreviewShowTheSameDelta(String mode, @TempDir Path directory) throws Exception {
		var solved = solved(mode);
		var with = solved.with.coreResult().stored;
		var codecs = HydrologyArtifactCodecs.production();
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE);
		var identity = ArtifactFingerprint.hashUtf8("river delta");
		int units = solved.with.unitsPerNormalized();
		var written = StoredFormFiles.write(store, SEED, identity, identity, "1".repeat(32), units, identity, with, solved.with.storedFormHash(),
			HydrologyParallelism.direct(), () -> false, profile(mode));
		var read = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, written.raster(), written.vectors());
		assertEquals(solved.with.storedFormHash().value(), ContentHash.of(read));
		assertEquals(with.vectors.deltas, read.vectors.deltas);
		var plain = solved.without.coreResult().stored;
		assertThrows(IllegalArgumentException.class, () -> new StoredForm(with.header, with.tiles, plain.vectors));
		assertThrows(IllegalArgumentException.class, () -> new StoredForm(plain.header, plain.tiles, with.vectors));

		var terrain = CanonicalWorldFixture.context(preset(), SEED, RiverDeltaSolveTest::bay, new AtomicInteger());
		try (var raster = RasterContainer.open(store.directory().resolve(written.raster().fileName()), written.raster(), codecs, ArtifactLimits.PREVIEW)) {
			var tiles = new RasterTileCache(raster, 2);
			var decoded = StoredFormFiles.readReaderData(store, written.raster(), written.vectors(), raster.header(), with.header);
			var island = new RealisticFluvialOverlay.Island(decoded.reader(tiles), (int) with.header.originX, (int) with.header.originZ,
				(int) (with.header.originX + (with.header.width - 1) * with.header.spacing),
				(int) (with.header.originZ + (with.header.height - 1) * with.header.spacing), new long[0], tiles);
			try (var preview = new ReadyPreviewBase(terrain, new RealisticFluvialOverlay(List.of(island), units), () -> true)) {
				var window = new Window(solved);
				var point = new CoarsePoint();
				int land = 0, arms = 0;
				for (int at = 0; at < window.after.length; at++) {
					byte form = window.formAfter[at];
					if (form != BlockSample.DELTA && form != BlockSample.DELTA_ARM) continue;
					assertTrue(preview.sampleCoarse(window.x0 + at % window.width, window.z0 + at / window.width, point));
					assertEquals(window.after[at], point.height());
					assertEquals(form == BlockSample.DELTA ? WetKind.DRY : WetKind.RIVER, point.wet());
					if (form == BlockSample.DELTA) land++;
					else arms++;
				}
				assertTrue(land > 2_000 && arms > 500);
			}
		} finally {
			terrain.close();
		}
	}
}
