package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Review B M2 and its delta MD1: the stored content of synthetic landmasses is pinned together with
 * {@link StoredFormFiles#PROD_ALGORITHM_VERSION}. Stored content that changes without a new version would let a store written by
 * an earlier build be recalled as if this build had written it; so a changed hash means: bump the version first, then move these
 * pins with it. The fixtures cover foreign land in the own region with its band, an unowned raw islet, a separate land region
 * across a strait, both of the first two together, a river over varying rain and erodibility, and another region's land at a
 * river mouth on the coarse named spacing 24, a lake that production's forcing re-levels (core revision 5a, delta 1), and the lab's
 * synthetic island 13, whose lakes production's forcing re-levels and whose lake beds it lifts above their level (delta 2 moved its
 * pin, not the first lake's): a change of the forcing's code changes stored content there, so the next delta trips this guard.
 * The read side is pinned the same way (the review's m-b): the reader's output over every column of a drawn stored form whose
 * streams and rock exercise its rules, since a store written by an earlier build is read by this build's reader.
 */
class StoredContentVersionGuardTest {
	private static final long SEED = 42L;
	private static final int PINNED_VERSION = 11, MOUTH_SPACING = 24, MOUTH_SKIPPED = 16;
	private record VersionPins(Map<String, String> stored, String read) {}

	private static final Map<Integer, VersionPins> PINS = Map.of(
		9, new VersionPins(Map.of(
			"foreign", "e20606baa1824653e81db4cb201080f96da6b51c149ecbd5e0240ce3a382bcc9",
			"separated", "1e1cc2e445eb4b90bf540272bf03a8e9e947793f78dee8c10887047a7abe4ebc",
			"unowned", "826f0eaf0f9a20e15a40e56a593a7fc3c64eefeba685c7d533b758c32bed3ca4",
			"foreignAndUnowned", "27b187b92fd66fb32f71edeb025e6174a1ab9b75d0d69d4e0198d6c6e830b309",
			"river", "be6e65c8a4d8ef6d779232ffdd0bb7959b2cd257c45ed63ef8198bed37395faa",
			"mouth", "ea431dd04193055d847f073339a33c4556106e25523f79570c7e47fdfc3dfd75",
			"lake", "d6b4e88fbfe9ad97c7ac578b07ef9e9bed00c97108beb2251b786a7756d865b6",
			"islandLakes", "8a28ce90ba40442d4587369d8ac09e127de8625ced3c22870f956638ca784cac"),
			"1f7be36865feac5e73008541f270851a259ef0e77af65f6b938b5943ab34ef23"),
		10, new VersionPins(Map.of(
			"foreign", "e20606baa1824653e81db4cb201080f96da6b51c149ecbd5e0240ce3a382bcc9",
			"separated", "1e1cc2e445eb4b90bf540272bf03a8e9e947793f78dee8c10887047a7abe4ebc",
			"unowned", "826f0eaf0f9a20e15a40e56a593a7fc3c64eefeba685c7d533b758c32bed3ca4",
			"foreignAndUnowned", "27b187b92fd66fb32f71edeb025e6174a1ab9b75d0d69d4e0198d6c6e830b309",
			"river", "be6e65c8a4d8ef6d779232ffdd0bb7959b2cd257c45ed63ef8198bed37395faa",
			"mouth", "ea431dd04193055d847f073339a33c4556106e25523f79570c7e47fdfc3dfd75",
			"lake", "79f43326a00b255e365e63fcd460877aa32f0cdba8c5dbfa4e94fc0cf06dd751",
			"islandLakes", "1df22debb4ff2eb3f92d0772bfa08d7327b69a9c31725983dd3db9d4b5ba5258"),
			"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6"),
		11, new VersionPins(Map.of(
			"foreign", "8413532e086fb3aa4166d5e727ffe1c4f66b8d556bbe65c1b9d53d434c5379d3",
			"separated", "1f1c781aacec714d313248a221848fa499079318c1618963729188194666f789",
			"unowned", "8149ea6516111f833390c6244fe958ab46523240c3d7de9a32b796a72fa9b6e8",
			"foreignAndUnowned", "1961da27251a6a49ac5739ad13feeb1880e9404cb17a1879885b528255c99da5",
			"river", "788f1e53b7a2e870e5ab1a05e2e856c07e0804ffbfde2f4160e8b8adcd220e26",
			"mouth", "f598e64b77cf18f360fc3489c1f63f1c00e64385649886c6d9c3c4307a4d8f0d",
			"lake", "1e25b03cf7eca764c1681a0ed6c9fccdd85968403c8bd20b3599ecac1cc6a42f",
			"islandLakes", "b182acd38be98c162441461670e1add31b77791c8258ca7e0941c1123f757423"),
			"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6"));
	private static final String RULE = "a change of stored content or of read output is a new PROD_ALGORITHM_VERSION, moved together with the pins";
	private static final Terrain[] BANDS = {TerrainType.BADLANDS, TerrainType.FLATS, TerrainType.HILLS, TerrainType.PLATEAU};

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	static boolean square(int x, int z) { return Math.abs(x) <= 48 && Math.abs(z) <= 48; }

	/** B's square joins A's through a detour beyond the 768-block window: one 16-grid region, two landmasses. */
	static boolean foreign(int x, int z) {
		return square(x, z) || x >= 208 && x <= 304 && Math.abs(z) <= 48 || x >= 32 && x <= 48 && z >= 0 && z <= 800
			|| z >= 784 && z <= 800 && x >= 32 && x <= 224 || x >= 208 && x <= 224 && z >= 0 && z <= 800;
	}

	/** A raw islet with no 16-grid sample (x 66..78 holds no multiple of 16), 18 blocks off A's coast. */
	static boolean islet(int x, int z) { return x >= 66 && x <= 78 && Math.abs(z) <= 6; }

	static boolean unowned(int x, int z) { return square(x, z) || islet(x, z); }

	/**
	 * The foreign fixture with A's fine land reaching x = -56 and, west of the 16-grid sea at x = -64, another region's island
	 * from x = -66: unowned land two lattice nodes from A's land, beside the foreign band in A's own region.
	 */
	static boolean foreignAndUnowned(int x, int z) {
		return foreign(x, z) || Math.abs(x) <= 56 && Math.abs(z) <= 48 || x >= -300 && x <= -66 && Math.abs(z) <= 40;
	}

	/** Another island, with its own coarse node (256, 0), 24 blocks across a strait: another land region. */
	static boolean separated(int x, int z) { return square(x, z) || x >= 72 && x <= 264 && Math.abs(z) <= 40; }

	/**
	 * Land falling east to a mouth at x = 248 on z = 0, in bands of four terrain types (erodibility 2.2, 1.3, 1.0, 0.6), across
	 * seed 42's climate, whose rain changes within this square (from 0.87 to 1.42 around (128, -128)).
	 */
	static boolean river(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		if (Math.abs(x) > 248 || Math.abs(z) > 248) {
			cell.height = water - .05F;
			return false;
		}
		cell.height = water + .01F + (248 - x) * .0003F + Math.abs(z) * .00025F;
		cell.terrain = BANDS[Math.min(3, Math.floorDiv(x + 248, 128))];
		return true;
	}

	/** Separated land boundary test's strait: landmass B, another region, touches A's mouth diagonally on spacing 24. */
	static boolean mouth(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		if (Math.abs(x) <= 124 && Math.abs(z) <= 124) {
			cell.height = water + .01F + (120 - x) * .0002F + Math.abs(z) * .0003F;
			return true;
		}
		boolean other = x >= 140 && x <= 420 && z >= 20 && z <= 420;
		cell.height = water + (other ? .05F : -.05F);
		return other;
	}

	// The heightmap's vertical scale for these synthetic surfaces: heights below are given in blocks.
	private static final float BLOCK = 1.5F / TestContexts.preset().world().properties.worldHeight;

	/**
	 * A dome island (radius 600, 70 blocks) with a bowl at (150, 0), 45 blocks deep, 140 across, deeper toward the dome and with a
	 * 20-block rim: a lake whose bed slopes, so production's additive rescale tilts its surface and LakeEvolution.relevel re-floods it.
	 */
	static boolean lake(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		double r = Math.sqrt((double) x * x + (double) z * z);
		double h = r < 600 ? 70.0 * (1.0 - r / 600.0) + 0.5 : -5.0;
		double d = Math.sqrt((x - 150.0) * (x - 150.0) + (double) z * z);
		if (r < 600 && d < 140) {
			double q = 1.0 - (d / 140.0) * (d / 140.0);
			h -= 45.0 * q * (1.0 - 0.6 * (x - 150.0) / 140.0);
		} else if (r < 600 && d < 180) {
			h += 20.0 * (1.0 - (d - 140.0) / 40.0);
		}
		cell.height = water + (float) (h * BLOCK);
		return h > 0;
	}

	private static final raccoonman.reterraforged.world.worldgen.hydrology.v2.SyntheticIsland ISLAND_13 =
		new raccoonman.reterraforged.world.worldgen.hydrology.v2.SyntheticIsland(13, 62.0, 0.0, 0.0, 2700.0);

	/** The lab's synthetic island 13 (base elevation in blocks), centred on (0, 0). */
	static boolean islandLakes(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		double h = ISLAND_13.height(x, z);
		cell.height = water + (float) ((h - 62.0) * BLOCK);
		return h > 62.0;
	}

	@Test
	void storedContentIsPinnedWithTheAlgorithmVersion() {
		Map<String, Solved> solved = new TreeMap<>();
		solved.put("foreign", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::foreign), 0));
		solved.put("unowned", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::unowned), 0));
		solved.put("separated", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::separated), 0));
		solved.put("foreignAndUnowned", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::foreignAndUnowned), 0));
		solved.put("river", stored(StoredContentVersionGuardTest::river, 0));
		solved.put("mouth", stored(StoredContentVersionGuardTest::mouth, MOUTH_SKIPPED));
		solved.put("lake", stored(StoredContentVersionGuardTest::lake, 0));
		solved.put("islandLakes", stored(StoredContentVersionGuardTest::islandLakes, 0));
		Map<String, String> actual = new TreeMap<>();
		solved.forEach((name, value) -> actual.put(name, value.hash()));
		if (!actual.equals(new TreeMap<>(PINS.get(PINNED_VERSION).stored())) || StoredFormFiles.PROD_ALGORITHM_VERSION != PINNED_VERSION) {
			fail(RULE + "; stored content changed: bump PROD_ALGORITHM_VERSION first, then move these pins with it (version "
				+ StoredFormFiles.PROD_ALGORITHM_VERSION + ", pinned " + PINNED_VERSION + "; stored " + actual + ")");
		}

		// What each fixture is there for.
		String plain = stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::square), 0).hash();
		var distinct = new HashSet<>(actual.values());
		distinct.add(plain);
		assertEquals(actual.size() + 1, distinct.size(), "each fixture's extra land reaches the solved lattice: " + actual + ", plain " + plain);
		var river = solved.get("river");
		assertTrue(river.rainRange() > 0f && river.erodibilityRange() > 0f, "the river crosses varying rain and erodibility: " + river);
		var mouth = solved.get("mouth");
		assertEquals(MOUTH_SPACING, mouth.spacing(), "the mouth fixture lands on the coarse named spacing");
		assertTrue(mouth.unownedNodes() > 0, "another region's land lies on the mouth's lattice: " + mouth);
		var both = solved.get("foreignAndUnowned");
		assertTrue(both.unownedNodes() > 0 && both.frozenOwned() > 0, "unowned land and a foreign band on one lattice: " + both);
		assertTrue(solved.get("lake").relevels() > 0, "production's forcing re-levels a lake of the lake fixture: " + solved.get("lake"));
		var island = solved.get("islandLakes");
		assertTrue(island.relevels() > 0 && island.lakeNodesDropped() > 0, "production's forcing re-levels lakes and lifts lake beds out of them: " + island);
	}

	@Test
	void readOutputIsPinnedWithTheAlgorithmVersion() throws Exception {
		Read read = read();
		if (!read.digest().equals(PINS.get(PINNED_VERSION).read()) || StoredFormFiles.PROD_ALGORITHM_VERSION != PINNED_VERSION) {
			fail(RULE + "; read output changed: bump PROD_ALGORITHM_VERSION first, then move these pins with it (version "
				+ StoredFormFiles.PROD_ALGORITHM_VERSION + ", pinned " + PINNED_VERSION + "; read " + read + ")");
		}
		// What the fixture is there for.
		assertTrue(read.lakeColumns() > 0 && read.shoreColumns() > 0, "the read crosses a lake and its shore: " + read);
		assertTrue(read.rockSideColumns() > 0, "valley sides stand on hard rock: " + read);
		assertTrue(read.raisedBesideReach() > 0, "blocks beside the steep reach below the tributary stand on a bank floor: " + read);
		assertTrue(read.sedimentColumns() > 0, "columns cross the deposited floor: " + read);
		assertTrue(read.bareChangedColumns() > 0, "the bare reader removes the laid deposit: " + read);
	}

	record Read(String digest, int columns, int lakeColumns, int shoreColumns, int rockSideColumns, int raisedBesideReach, int sedimentColumns, int bareChangedColumns) {}

	private static final String V2 = "raccoonman.reterraforged.world.worldgen.hydrology.v2.";

	static double readGround(int x, int z) {
		if (z < 350) return 160.0 + 25.0 * Math.sin(x / 37.0) * Math.cos(z / 23.0);
		return x < 480 ? 70.0 : 50.0;
	}

	/**
	 * The lab's flat stored form (128 x 128 nodes at 8 blocks, every node owned) with hard rock everywhere (180 of 255) and a lake
	 * (nodes 70 .. 90 x 55 .. 75, bed 90, level 100), read over every column. Its streams: the lab's D65 reach falling 3 per block
	 * along z = 500 with a tributary joining it at x = 112, over ground at 70 (the blocks beside the reach take the tributary's
	 * bank floor, bounded by the reach's level); the lab's two streams in and beside the lake's east shore, over ground at 50;
	 * and a valley stream along z = 200 through ground at 160 +- 25, whose sides stand as cliffs on the rock. The lab's drawing
	 * helpers are package-private in the frozen v2 fixtures and are called as they are.
	 */
	static Read read() throws ReflectiveOperationException, java.security.NoSuchAlgorithmException {
		Class<?> fixtures = Class.forName(V2 + "GateFixtures");
		Class<?> drawn = Class.forName(V2 + "GateFixtures$Drawn");
		Method flat = fixtures.getDeclaredMethod("flatForm", int.class, int[].class, double.class, float.class, String[].class);
		Method vectors = fixtures.getDeclaredMethod("drawnVectors", StoredForm.class, drawn.arrayType());
		Method at = drawn.getDeclaredMethod("at", double.class, double.class, double.class, double.class);
		Method to = drawn.getDeclaredMethod("to", double.class, double.class, double.class, double.class, double.class);
		var make = drawn.getDeclaredConstructor();
		for (var m : new java.lang.reflect.AccessibleObject[] { flat, vectors, at, to, make }) m.setAccessible(true);
		StoredForm f = (StoredForm) flat.invoke(null, 180, new int[] { 70, 55, 90, 75 }, 90.0, 100f, new String[0]);
		double[][][] lines = {
			{ { 100, 500, 260, 11 }, { 160, 500, 80, 11, 3 }, { 400, 500, 70, 11, 3 } },
			{ { 112, 545, 236, 6 }, { 112, 500, 224, 6, 3 } },
			{ { 718.5, 450, 105, 4 }, { 718.5, 590, 105, 4, 4 } },
			{ { 726, 430, 95, 4 }, { 726, 610, 95, 4, 4 } },
			{ { 60, 200, 120, 8 }, { 960, 200, 110, 8, 4 } } };
		Object streams = Array.newInstance(drawn, lines.length);
		for (int k = 0; k < lines.length; k++) {
			Object d = make.newInstance();
			double[] a = lines[k][0];
			at.invoke(d, a[0], a[1], a[2], a[3]);
			for (int i = 1; i < lines[k].length; i++) {
				double[] b = lines[k][i];
				to.invoke(d, b[0], b[1], b[2], b[3], b[4]);
			}
			Array.set(streams, k, d);
		}
		StoredForm.Tile flatTile = f.tiles[0];
		short[] dz = flatTile.dz.clone();
		short[] top = flatTile.zFinal.clone();
		byte[] cover = new byte[dz.length], sediment = new byte[dz.length];
		float[] laid = new float[dz.length];
		// An isolated deposit on dry ground, away from the lake and the streams.
		for (int z = 70; z <= 78; z++) {
			for (int x = 20; x <= 28; x++) {
				int i = (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
				dz[i] = (short) Math.round(3.0 / StoredForm.DZ_QUANTUM);
				top[i] = (short) Math.round(73.0 / StoredForm.Z_QUANTUM);
				cover[i] = 24;
				sediment[i] = StoredForm.DEPOSIT | StoredForm.RAISED;
				laid[i] = 3.1875f;
			}
		}
		f.tiles[0] = new StoredForm.Tile(0, 0, dz, top, flatTile.flags, flatTile.lake, flatTile.rock, cover, sediment, laid);
		FluvialReader on = new FluvialReader(f.header, f.source(), (ChannelVectors) vectors.invoke(null, f, streams));
		int extent = (int) Math.round((f.header.width - 1) * f.header.spacing);
		MessageDigest digest = MessageDigest.getInstance("SHA-256");
		ByteBuffer row = ByteBuffer.allocate((extent + 1) * 90 + (extent + 1) * Double.BYTES);
		Method sampleBare = FluvialReader.class.getDeclaredMethod("sampleBare", int.class, int.class, double.class, BlockSample.class);
		sampleBare.setAccessible(true);
		BlockSample s = new BlockSample(), bare = new BlockSample();
		byte[] previous = new byte[extent + 1];
		byte[] current = new byte[extent + 1];
		boolean[] dryCurrent = new boolean[extent + 1];
		int columns = 0, lake = 0, shore = 0, rockSide = 0, raised = 0, deposits = 0, bareChanged = 0;
		for (int z = 0; z <= extent; z++) {
			row.clear();
			for (int x = 0; x <= extent; x++) {
				double base = readGround(x, z);
				on.sample(x, z, base, s);
				row.put((byte) ((s.owned ? 1 : 0) | (s.absolute ? 2 : 0))).put(s.landform).putInt(s.stream).putInt(s.lake);
				row.putDouble(s.height).putDouble(s.correction).putDouble(s.water).putDouble(s.bed).putDouble(s.channelWidth)
					.putDouble(s.relative).putDouble(s.floor).putDouble(s.distanceToWater).putDouble(s.sideCut).putDouble(s.alluvium);
				sampleBare.invoke(on, x, z, base, bare);
				row.putDouble(bare.height);
				if (s.landform == BlockSample.DEPOSIT && bare.height != s.height) bareChanged++;
				columns++;
				current[x] = s.landform;
				dryCurrent[x] = Double.isNaN(s.water);
				if (s.landform == BlockSample.LAKE) lake++;
				if (s.landform == BlockSample.DEPOSIT && s.alluvium > 0.0) deposits++;
				if (s.sideCut > 0.0 && on.sideHardness(x, z) > 0.0) rockSide++;
				if (dryCurrent[x] && z >= 501 && z <= 510 && x >= 114 && x <= 150 && s.height > base) raised++;
			}
			for (int x = 1; x < extent; x++) {
				boolean besideLake = current[x - 1] == BlockSample.LAKE || current[x + 1] == BlockSample.LAKE || z > 0 && previous[x] == BlockSample.LAKE;
				if (dryCurrent[x] && besideLake) shore++;
			}
			digest.update(row.array(), 0, row.position());
			byte[] t = previous;
			previous = current;
			current = t;
		}
		return new Read(HexFormat.of().formatHex(digest.digest()), columns, lake, shore, rockSide, raised, deposits, bareChanged);
	}

	record Solved(String hash, int spacing, float rainRange, float erodibilityRange, int unownedNodes, int frozenOwned, int relevels,
		int lakeNodesDropped) {}

	/**
	 * {@code finer} 0 keeps the DRAFT budget. Otherwise the named budget is one node short of that spacing's first lattice over the
	 * landmass's sampling seeds (read from a refusal at a one-node budget), so the ladder skips it and every finer spacing, and the
	 * next coarser one may still grow.
	 */
	private static Solved stored(CanonicalWorldFixture.Surface surface, int finer) {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 2L << 30, surface, new AtomicInteger());
		var work = PreparationWork.fixed(2, Thread.NORM_PRIORITY - 1, () -> false);
		var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(new BlockPos(0, 64, 0), work));
		var plan = assertInstanceOf(LandmassPreparation.Plan.class, preparation.plan(resolved.descriptor(), new LandmassPreparation.Named(FluvialQuality.DRAFT)));
		if (finer != 0) {
			preparation.namedBudgetForTest(1);
			var seeds = assertInstanceOf(LandmassPreparation.Refused.class, preparation.compute(plan, work)).budget().samplingBounds();
			preparation.namedBudgetForTest(PreparationLattice.coverageCandidate(seeds, Integer.MAX_VALUE, finer).orElseThrow().nodes() - 1);
		}
		var input = new AtomicReference<HydrologyInput>();
		var detailedHash = new AtomicReference<String>();
		var relevels = new AtomicInteger();
		var dropped = new AtomicInteger();
		preparation.solveInputForTest(sampled -> {
			input.set(sampled);
			// Collect statistics on the same frozen input while its exact block source is still open.
			// The diagnostic solve owns its progress callbacks.
			var diagnostic = new HydrologyInput(sampled.originX, sampled.originZ, sampled.spacing, sampled.width, sampled.height,
				sampled.seaLevel, sampled.baseElevation, sampled.nodeKind, sampled.owned, sampled.erodibility, sampled.rain,
				sampled.erosion, sampled.network, sampled.read, null, sampled.threadFactory, sampled.boundaryMode).withBlockBase(sampled.blockBase);
			var detailed = HydrologySolver.solveDetailed(diagnostic, true).result;
			detailedHash.set(detailed.contentHash);
			relevels.set((Integer) ((Map<?, ?>) detailed.statistics.get("13_lakeExits")).get("relevels"));
			dropped.set((Integer) ((Map<?, ?>) detailed.statistics.get("14_lakeBeds")).get("droppedAtRelevel"));
		});
		var outcome = preparation.compute(plan, work);
		if (!(outcome instanceof LandmassPreparation.Computed computed)) throw new AssertionError("not computed: " + outcome);
		HydrologyInput solved = input.get();
		float rainLow = Float.MAX_VALUE, rainHigh = -Float.MAX_VALUE, rockLow = Float.MAX_VALUE, rockHigh = -Float.MAX_VALUE;
		int unowned = 0;
		for (int n = 0; n < solved.nodeKind.length; n++) {
			if (solved.nodeKind[n] == HydrologyInput.UNOWNED_LAND) unowned++;
			if (solved.nodeKind[n] != HydrologyInput.LAND || solved.owned[n] == 0) continue;
			rainLow = Math.min(rainLow, solved.rain[n]);
			rainHigh = Math.max(rainHigh, solved.rain[n]);
			rockLow = Math.min(rockLow, solved.erodibility[n]);
			rockHigh = Math.max(rockHigh, solved.erodibility[n]);
		}
		int frozen = (Integer) ((Map<?, ?>) computed.coreResult().statistics.get("12_partition")).get("frozenOwnedLandNodes");
		assertEquals(computed.storedFormHash().value(), detailedHash.get());
		return new Solved(computed.storedFormHash().value(), computed.lattice().spacing(), rainHigh - rainLow, rockHigh - rockLow, unowned, frozen,
			relevels.get(), dropped.get());
	}
}
