package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/**
 * With terrain.general.crossFadeRegionBorders absent or false, the raw terrain and the full cell (rivers and climate) are
 * those of a7f24b2 on a sparse lattice of 4,096 positions over 19.6 x 18.7 km, for both hydrology modes and three seeds. The hashes were printed by
 * {@link #main} running on a7f24b2's classes; true changes every lattice.
 */
class RegionCrossFadeParityTest {
	static final int[] SEEDS = { 0, 42, -1371640137 };
	static final int SIDE = 64;
	static final int X0 = -9800;
	static final int Z0 = -9800;
	static final int STEP_X = 307;
	static final int STEP_Z = 293;

	// a7f24b2, field absent: "<preset>/<seed>/<mode>" -> lattice hash.
	static final Map<String, String> PINS = Map.ofEntries(
		Map.entry("default/0/FLAT", "5878ae1056caacd0c840efdfbdceea86af14b692d474ccf825ca914e2a1ac40a"),
		Map.entry("default/0/REALISTIC", "5878ae1056caacd0c840efdfbdceea86af14b692d474ccf825ca914e2a1ac40a"),
		Map.entry("default/42/FLAT", "0b221fc200b65dc960aa5a5bd297a599332a3e712eff579b6434c1ffd16de121"),
		Map.entry("default/42/REALISTIC", "0b221fc200b65dc960aa5a5bd297a599332a3e712eff579b6434c1ffd16de121"),
		Map.entry("default/-1371640137/FLAT", "48cc34a5bcbb862137af904e220c522bf1dafd76916794e546b1e50ab06d817f"),
		Map.entry("default/-1371640137/REALISTIC", "48cc34a5bcbb862137af904e220c522bf1dafd76916794e546b1e50ab06d817f"),
		Map.entry("owner/0/FLAT", "1bebf56abf82c872db75098d36e29cbf53bdb21f1e67c2ad056cab133756408e"),
		Map.entry("owner/0/REALISTIC", "1bebf56abf82c872db75098d36e29cbf53bdb21f1e67c2ad056cab133756408e"),
		Map.entry("owner/42/FLAT", "c0aa74797f66c5a6cd4e510add71267d865d752c5b9e43279e584d89e5cb129e"),
		Map.entry("owner/42/REALISTIC", "c0aa74797f66c5a6cd4e510add71267d865d752c5b9e43279e584d89e5cb129e"),
		Map.entry("owner/-1371640137/FLAT", "787051c65f2cb0241d890d650548b4c6ce6702f89453de049aaa6d865092f229"),
		Map.entry("owner/-1371640137/REALISTIC", "787051c65f2cb0241d890d650548b4c6ce6702f89453de049aaa6d865092f229")
	);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void absentAndFalseKeepTheDefaultPresetsTerrain() {
		check("default", RegionBorderFixtures.json(TestContexts.legacyTerrain(TestContexts.preset(), 16)));
	}

	@Test
	void absentAndFalseKeepTheOwnerPresetsTerrain() throws Exception {
		assumeTrue(RegionBorderFixtures.ownerPresetFile().isPresent(), RegionBorderFixtures.OWNER_PRESET + " is not set");
		check("owner", RegionBorderFixtures.ownerJson());
	}

	private static void check(String name, JsonObject base) {
		List<String> differences = new ArrayList<>();
		for (int seed : SEEDS) {
			for (HydrologyMode mode : List.of(HydrologyMode.FLAT, HydrologyMode.REALISTIC)) {
				String key = key(name, seed, mode);
				for (Boolean state : new Boolean[] { null, false }) {
					String actual = latticeHash(base, seed, mode, state);
					if (!PINS.get(key).equals(actual)) {
						differences.add(key + "/" + (state == null ? "absent" : "false") + " " + actual);
					}
				}
				// The lattice crosses region borders: the cross-fade, when on, changes it.
				if (PINS.get(key).equals(latticeHash(base, seed, mode, true))) {
					differences.add(key + "/true unchanged");
				}
			}
		}
		assertEquals(List.of(), differences, "terrain differs from a7f24b2");
	}

	static String key(String name, int seed, HydrologyMode mode) {
		return name + "/" + seed + "/" + mode.name();
	}

	static String latticeHash(JsonObject base, int seed, HydrologyMode mode, Boolean crossFade) {
		return latticeHash(RegionBorderFixtures.variant(base, mode, crossFade), seed);
	}

	static String latticeHash(Preset preset, int seed) {
		GeneratorContext context = RegionBorderFixtures.context(preset, seed);
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			MessageDigest md = RegionBorderFixtures.sha256();
			int[] raw = new int[RegionBorderFixtures.FIELDS];
			Cell cell = new Cell();
			for (int j = 0; j < SIDE; j++) {
				for (int i = 0; i < SIDE; i++) {
					int x = X0 + i * STEP_X;
					int z = Z0 + j * STEP_Z;
					RegionBorderFixtures.put(md, x);
					RegionBorderFixtures.put(md, z);
					heightmap.applyTerrain(cell.reset(), x, z);
					RegionBorderFixtures.take(cell, raw, 0);
					for (int value : raw) {
						RegionBorderFixtures.put(md, value);
					}
					heightmap.apply(cell.reset(), x, z, true);
					RegionBorderFixtures.put(md, RegionBorderFixtures.bits(cell.height));
					RegionBorderFixtures.put(md, RegionBorderFixtures.bits(cell.erosion));
					RegionBorderFixtures.put(md, RegionBorderFixtures.bits(cell.weirdness));
					RegionBorderFixtures.put(md, cell.terrain.getId());
					RegionBorderFixtures.put(md, RegionBorderFixtures.bits(cell.riverMask));
					RegionBorderFixtures.put(md, RegionBorderFixtures.bits(cell.temperature));
					RegionBorderFixtures.put(md, RegionBorderFixtures.bits(cell.moisture));
					RegionBorderFixtures.put(md, RegionBorderFixtures.bits(cell.macroBiomeId));
					RegionBorderFixtures.put(md, cell.biome == null ? -1 : cell.biome.ordinal());
				}
			}
			return HexFormat.of().formatHex(md.digest());
		} finally {
			context.close();
		}
	}

	/** Prints the lattice hashes, absent and false, for the pins; the reference preset is read from RTF_OWNER_PRESET. */
	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		List<String> names = new ArrayList<>(List.of("default"));
		if (RegionBorderFixtures.ownerPresetFile().isPresent()) {
			names.add("owner");
		}
		for (String name : names) {
			JsonObject base = name.equals("default") ? RegionBorderFixtures.json(TestContexts.preset()) : RegionBorderFixtures.ownerJson();
			for (int seed : SEEDS) {
				for (HydrologyMode mode : List.of(HydrologyMode.FLAT, HydrologyMode.REALISTIC)) {
					long start = System.nanoTime();
					String absent = latticeHash(base, seed, mode, null);
					String off = latticeHash(base, seed, mode, false);
					System.out.printf("PIN %s absent=%s false=%s %.1fs%n", key(name, seed, mode), absent, off, (System.nanoTime() - start) / 1e9);
				}
			}
		}
		System.exit(0);
	}
}
