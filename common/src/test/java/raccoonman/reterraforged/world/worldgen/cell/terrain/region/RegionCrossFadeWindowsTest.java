package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/**
 * The lab's eleven 129 x 129 raw windows on the reference preset at seed 42 (183,051 positions, 360,448 cardinal edges): absent and
 * false give a7f24b2's hashes, true gives the hashes of the lab's E2-FAST shadow classes in both hydrology modes, and true adds no
 * step of more than 8 blocks between neighbouring blocks. The hashes are the lab's (tie3b turn32 bench run-fast-1, raw-modes.tsv).
 */
class RegionCrossFadeWindowsTest {
	static final int SEED = 42;
	static final int SIDE = 129;
	static final float DROP = 8.0F;

	record Window(String name, int tileX, int tileZ, String off, String on) {
		int x0() {
			return this.tileX * 128;
		}

		int z0() {
			return this.tileZ * 128;
		}
	}

	static final List<Window> WINDOWS = List.of(
		new Window("east-border-1", 98, 145, "5c174e9a7bc283952607d453c1758e282b12dcce5b6d5d1fdffe49df67086dc3", "eb2556714c897a2030b59b504f247799e05eb64c6d8d8ffd060161bcef5fbe22"),
		new Window("east-border-2", 121, 104, "e5d8a14b4b321de24bbc5b9ab2042a88dc83d5ecdb263d07b12a966b2caf7fc5", "d2d4ca872cc0f5ac2e340c9cb806a31ac17f7f528c678ae4b20cbd7ad93653f0"),
		new Window("east-junction-1", 138, 77, "091f6a83b0101fd44e3202a932f39a8499fd71581fba4d2c59e2c7d9c55593bc", "04f887887488cf58995909f955bba2b0594d57c84357b877db9b03d771640d40"),
		new Window("east-junction-2", 152, 133, "c4222bfca1b52fa822f9c7b753c7ebbcc49202f69f142c5c923f4af2b8b9d2c6", "8ca79722e89b494241e1f6fe5fdeb2514b7fc2a09f38b7bfa3c26f07f2d4fa90"),
		new Window("east-interior", 170, 149, "ce0535fd732843a8df0c28815ce9c55a29b7c13530b76fe46b526b1b0c12772a", "ce0535fd732843a8df0c28815ce9c55a29b7c13530b76fe46b526b1b0c12772a"),
		new Window("west-border-1", 19, 30, "33533e522a1c6b56395b644a696fe75ef2832b014514f26491c91bad0a77fd37", "6d34d9bd24278ddc75f23b227151fba46c80a435846b1259c96abdd99368f472"),
		new Window("west-border-2", 61, 70, "6f1cdf8c3b6937d036af7ce61f5e8a758133ab0a420d1e9fd1824904c09ebaca", "98b3fc7d434d6ab6b6282e25f0b21cabfead43fdc1dab1416c8b2ee5ce2d1754"),
		new Window("west-junction-1", 24, 53, "e9960bf08a21486271cca1d64020e53b7d6f69a5617ec93aa2a8320768a190a3", "1a5d6b5f9afa26ff6f5b0d87c4a976b89315050efe02e62800a2b2d79c2b3a8d"),
		new Window("west-junction-2", 40, 57, "3e05246b523fdf1b250e4b24e98b794569990aef424e26629efbdc2da463d8ac", "7a85a282b4f4fafc2fbb35f5419d7f2270200d11b1fa50b06de4d5f752df97c9"),
		new Window("west-interior", 61, 61, "c474f7b45ac3e3a1b2461c8636377eb1155ebd9e1182cc7956da74118c6f0598", "c474f7b45ac3e3a1b2461c8636377eb1155ebd9e1182cc7956da74118c6f0598"),
		new Window("tie3-terrace", 31, 101, "6921d37a44c24cfbc05f55cbc9b529e86ca273229b97aff0436cbed815c51007", "4d529575d724053e92f611698182cee403f9cfc9eeeabd731cae242abcdaa1c1")
	);

	private static final Map<String, Map<String, String>> HASHES = new LinkedHashMap<>();
	private static final List<int[]> OFF = new ArrayList<>();
	private static final List<int[]> ON = new ArrayList<>();
	private static int units;

	@BeforeAll
	static void sample() throws Exception {
		if (RegionBorderFixtures.ownerPresetFile().isEmpty()) {
			return;
		}
		TestContexts.bootstrapMinecraft();
		JsonObject owner = RegionBorderFixtures.ownerJson();
		for (HydrologyMode mode : List.of(HydrologyMode.REALISTIC, HydrologyMode.FLAT)) {
			for (Boolean state : new Boolean[] { null, false, true }) {
				String arm = mode.name() + "/" + (state == null ? "absent" : state);
				boolean keep = mode == HydrologyMode.REALISTIC && (state == null || state);
				GeneratorContext context = RegionBorderFixtures.context(RegionBorderFixtures.variant(owner, mode, state), SEED);
				try {
					Heightmap heightmap = context.generator.getHeightmap();
					units = heightmap.levels().worldHeight;
					Map<String, String> hashes = new LinkedHashMap<>();
					for (Window window : WINDOWS) {
						int[] grid = RegionBorderFixtures.rawGrid(heightmap, window.x0(), window.z0(), SIDE);
						hashes.put(window.name(), RegionBorderFixtures.rawHash(grid, window.x0(), window.z0(), SIDE));
						if (keep) {
							(state == null ? OFF : ON).add(grid);
						}
					}
					HASHES.put(arm, hashes);
				} finally {
					context.close();
				}
			}
		}
	}

	@Test
	void absentAndFalseKeepA7f24b2OnTheLabWindows() {
		assumeTrue(RegionBorderFixtures.ownerPresetFile().isPresent(), RegionBorderFixtures.OWNER_PRESET + " is not set");
		List<String> differences = new ArrayList<>();
		for (String arm : List.of("REALISTIC/absent", "REALISTIC/false", "FLAT/absent", "FLAT/false")) {
			for (Window window : WINDOWS) {
				if (!window.off().equals(HASHES.get(arm).get(window.name()))) {
					differences.add(arm + " " + window.name());
				}
			}
		}
		assertEquals(List.of(), differences);
	}

	@Test
	void trueMatchesTheLabFastShadowOnTheLabWindows() {
		assumeTrue(RegionBorderFixtures.ownerPresetFile().isPresent(), RegionBorderFixtures.OWNER_PRESET + " is not set");
		List<String> differences = new ArrayList<>();
		for (String arm : List.of("REALISTIC/true", "FLAT/true")) {
			for (Window window : WINDOWS) {
				if (!window.on().equals(HASHES.get(arm).get(window.name()))) {
					differences.add(arm + " " + window.name());
				}
			}
		}
		assertEquals(List.of(), differences);
	}

	@Test
	void trueAddsNoStepOfMoreThanEightBlocks() {
		assumeTrue(RegionBorderFixtures.ownerPresetFile().isPresent(), RegionBorderFixtures.OWNER_PRESET + " is not set");
		long edges = 0;
		long changed = 0;
		List<String> added = new ArrayList<>();
		List<String> regionFields = new ArrayList<>();
		List<String> fullWeight = new ArrayList<>();
		for (int w = 0; w < WINDOWS.size(); w++) {
			Window window = WINDOWS.get(w);
			int[] off = OFF.get(w);
			int[] on = ON.get(w);
			for (int dz = 0; dz < SIDE; dz++) {
				for (int dx = 0; dx < SIDE; dx++) {
					int i = (dz * SIDE + dx) * RegionBorderFixtures.FIELDS;
					if (off[i] != on[i]) {
						changed++;
					}
					for (int f = 5; f < RegionBorderFixtures.FIELDS; f++) {
						if (off[i + f] != on[i + f]) {
							regionFields.add(window.name() + " " + (window.x0() + dx) + "," + (window.z0() + dz));
							break;
						}
					}
					if (off[i + 6] == RegionBorderFixtures.bits(1.0F)) {
						for (int f = 0; f < RegionBorderFixtures.FIELDS; f++) {
							if (off[i + f] != on[i + f]) {
								fullWeight.add(window.name() + " " + (window.x0() + dx) + "," + (window.z0() + dz));
								break;
							}
						}
					}
					if (dx == SIDE - 1 || dz == SIDE - 1) {
						continue;
					}
					for (int[] step : new int[][] { { 1, 0 }, { 0, 1 } }) {
						int j = ((dz + step[1]) * SIDE + dx + step[0]) * RegionBorderFixtures.FIELDS;
						edges++;
						float before = drop(off[i], off[j]);
						float after = drop(on[i], on[j]);
						if (after > DROP && !(before > DROP)) {
							added.add(String.format("%s %d,%d>%d,%d %.4f (was %.4f)", window.name(), window.x0() + dx, window.z0() + dz,
								window.x0() + dx + step[0], window.z0() + dz + step[1], after, before));
						}
					}
				}
			}
		}
		assertEquals(360_448, edges);
		assertTrue(changed > 0, "true changed no sampled height");
		assertEquals(List.of(), regionFields, "true changed the region identity, edge or centre");
		assertEquals(List.of(), fullWeight, "true changed full-weight region interiors");
		assertEquals(List.of(), added, "new steps over " + DROP + " blocks");
	}

	private static float drop(int heightA, int heightB) {
		return Math.abs(Float.intBitsToFloat(heightA) * units - Float.intBitsToFloat(heightB) * units);
	}

	/** Prints each arm's window hashes; run on a7f24b2 the absent arms must print the lab's off hashes. */
	public static void main(String[] args) throws Exception {
		sample();
		for (var arm : HASHES.entrySet()) {
			for (Window window : WINDOWS) {
				String hash = arm.getValue().get(window.name());
				System.out.printf("WINDOW %s %s %s off=%s on=%s%n", arm.getKey(), window.name(), hash, hash.equals(window.off()), hash.equals(window.on()));
			}
		}
		System.exit(0);
	}
}
