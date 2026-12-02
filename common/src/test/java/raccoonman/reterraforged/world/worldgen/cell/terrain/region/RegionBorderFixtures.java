package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/**
 * Presets, contexts and cell hashes of the region-border cross-fade tests. The flag is set through the preset JSON, so these
 * classes also compile against a7f24b2, where the same code produced the pinned hashes.
 */
final class RegionBorderFixtures {
	static final String FLAG = "crossFadeRegionBorders";
	/** The reference preset is not part of the repository; tests that need it run when this variable names the file. */
	static final String OWNER_PRESET = "RTF_OWNER_PRESET";
	static final int TILE_FACTOR = 3;
	static final int BORDER_CHUNKS = 2;
	static final int BATCH_COUNT = 2;
	static final int FIELDS = 9;

	private RegionBorderFixtures() {}

	static Optional<Path> ownerPresetFile() {
		String value = System.getenv(OWNER_PRESET);
		return value == null || value.isBlank() ? Optional.empty() : Optional.of(Path.of(value));
	}

	static JsonObject ownerJson() throws IOException {
		Path file = ownerPresetFile().orElseThrow();
		JsonObject json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
		if (general(json).has(FLAG)) {
			throw new IllegalStateException("The reference preset must leave " + FLAG + " unset");
		}
		return json;
	}

	static JsonObject json(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
	}

	static JsonObject general(JsonObject preset) {
		return preset.getAsJsonObject("terrain").getAsJsonObject("general");
	}

	/** The base preset in the given hydrology mode, with the flag left out when {@code crossFade} is null. */
	static Preset currentVariant(JsonObject base, HydrologyMode mode, Boolean crossFade) {
		JsonObject json = base.deepCopy();
		json.getAsJsonObject("rivers").addProperty("hydrologyMode", mode.getSerializedName());
		if (crossFade != null) {
			general(json).addProperty(FLAG, crossFade);
		}
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		if (preset.rivers().hydrologyMode != mode) {
			throw new IllegalStateException("Hydrology mode " + mode + " did not decode");
		}
		return preset;
	}

	static Preset variant(JsonObject base, HydrologyMode mode, Boolean crossFade) {
		Preset preset = currentVariant(base, mode, crossFade);
		// The pinned grids predate the new defaults. Change the cross-fade flag on the same archived terrain.
		TestContexts.legacyTerrain(preset, preset.world().properties.shoreDepth);
		if (!base.getAsJsonObject("island").has("generationMode")) {
			preset.island().generationMode = IslandGenerationMode.LEGACY;
		}
		return preset;
	}

	static GeneratorContext context(Preset preset, int seed) {
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, TILE_FACTOR, BORDER_CHUNKS, BATCH_COUNT, null);
	}

	/** The raw terrain fields the lab hashed, in its order. */
	static void take(Cell cell, int[] into, int offset) {
		into[offset] = bits(cell.height);
		into[offset + 1] = bits(cell.erosion);
		into[offset + 2] = bits(cell.weirdness);
		into[offset + 3] = cell.terrain.getId();
		into[offset + 4] = bits(cell.continentEdge);
		into[offset + 5] = bits(cell.terrainRegionId);
		into[offset + 6] = bits(cell.terrainRegionEdge);
		into[offset + 7] = bits(cell.terrainRegionCenterX);
		into[offset + 8] = bits(cell.terrainRegionCenterZ);
	}

	/** Raw {@link Heightmap#applyTerrain} fields on a {@code side} x {@code side} unit lattice, row by row. */
	static int[] rawGrid(Heightmap heightmap, int x0, int z0, int side) {
		int[] grid = new int[side * side * FIELDS];
		Cell cell = new Cell();
		for (int dz = 0; dz < side; dz++) {
			for (int dx = 0; dx < side; dx++) {
				heightmap.applyTerrain(cell.reset(), x0 + dx, z0 + dz);
				take(cell, grid, (dz * side + dx) * FIELDS);
			}
		}
		return grid;
	}

	/** The lab's window hash: per point x, z and the nine fields, little-endian. */
	static String rawHash(int[] grid, int x0, int z0, int side) {
		MessageDigest md = sha256();
		for (int dz = 0; dz < side; dz++) {
			for (int dx = 0; dx < side; dx++) {
				put(md, x0 + dx);
				put(md, z0 + dz);
				int offset = (dz * side + dx) * FIELDS;
				for (int f = 0; f < FIELDS; f++) {
					put(md, grid[offset + f]);
				}
			}
		}
		return HexFormat.of().formatHex(md.digest());
	}

	static void put(MessageDigest md, int bits) {
		md.update((byte) bits);
		md.update((byte) (bits >>> 8));
		md.update((byte) (bits >>> 16));
		md.update((byte) (bits >>> 24));
	}

	static int bits(float value) {
		return Float.floatToRawIntBits(value);
	}

	static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}
}
