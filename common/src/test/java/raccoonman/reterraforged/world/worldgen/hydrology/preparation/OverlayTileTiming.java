package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;

/**
 * Manual, report only: tile generation cost with the REALISTIC overlay, for comparing two builds on the same tiles in fresh JVMs.
 * <ul>
 * <li>{@code prepare <preset.json> <seed> <fresh store>}: prepares the island (BALANCED, 16 workers) with the build on the class path
 * and writes {@code <store>/manifest.key}.</li>
 * <li>{@code select <preset.json> <seed> <store> <tiles file>}: writes the tile sets: "dense", the 64 tiles with the most channel
 * cells, and "grid", every 16th tile in x and in z over the island's owned box.</li>
 * <li>{@code time <preset.json> <seed> <store> <tiles file>}: generates two warm-up tiles, then each set once, and prints the process
 * CPU and wall time per set.</li>
 * </ul>
 */
public final class OverlayTileTiming {
	private static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;

	private OverlayTileTiming() {
	}

	public static void main(String[] args) throws Exception {
		String mode = args[0];
		Path presetFile = Path.of(args[1]);
		long seed = Long.parseLong(args[2]);
		Path store = Path.of(args[3]).toAbsolutePath().normalize();
		TestContexts.bootstrapMinecraft();
		Preset preset = preset(presetFile);
		if (mode.equals("prepare")) {
			if (Files.exists(store)) throw new IllegalArgumentException("Store exists: " + store);
			var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), seed);
			var result = new FluvialPreparationService(Files.createDirectories(store), 16).prepare(request, () -> false, ignored -> {});
			Files.writeString(result.storeRoot().resolve("manifest.key"), result.manifestKey().fingerprint().value(), StandardCharsets.US_ASCII);
			System.out.println("TILE_TIMING prepared " + result.islands().getFirst().storedFormHash().value() + " root " + result.storeRoot());
			return;
		}
		ArtifactKey key = new ArtifactKey(ArtifactKind.MANIFEST, WorldFluvialManifest.V3.SEMANTIC_VERSION,
			ArtifactFingerprint.parse(Files.readString(store.resolve("manifest.key"), StandardCharsets.US_ASCII).strip()));
		var opened = FluvialRepository.open(store, key, FluvialRepository.Identity.of(preset, seed), 512);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) seed, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, opened.overlay());
		Path tiles = Path.of(args[4]);
		if (mode.equals("select")) {
			var island = opened.manifest().island(0);
			int x0 = Math.floorDiv(island.ownedMinX(), TILE_BLOCKS), x1 = Math.floorDiv(island.ownedMaxX(), TILE_BLOCKS);
			int z0 = Math.floorDiv(island.ownedMinZ(), TILE_BLOCKS), z1 = Math.floorDiv(island.ownedMaxZ(), TILE_BLOCKS);
			List<long[]> counted = new ArrayList<>();
			List<String> lines = new ArrayList<>();
			for (int tz = z0; tz <= z1; tz += 4) {
				for (int tx = x0; tx <= x1; tx += 4) {
					int channels = 0;
					var cell = new Cell();
					for (int z = 4; z < TILE_BLOCKS; z += 8) {
						for (int x = 4; x < TILE_BLOCKS; x += 8) {
							context.generator.getHeightmap().applyTerrain(cell.reset(), tx * TILE_BLOCKS + x, tz * TILE_BLOCKS + z);
							if (opened.overlay().owns(tx * TILE_BLOCKS + x, tz * TILE_BLOCKS + z)) {
								opened.overlay().compose(cell, tx * TILE_BLOCKS + x, tz * TILE_BLOCKS + z);
								if (cell.fluvialLandform == FluvialLandform.CHANNEL) channels++;
							}
						}
					}
					counted.add(new long[] { channels, tx, tz });
					if ((tx - x0) % 16 == 0 && (tz - z0) % 16 == 0 && opened.overlay().owns(tx * TILE_BLOCKS + TILE_BLOCKS / 2, tz * TILE_BLOCKS + TILE_BLOCKS / 2)) {
						lines.add("grid " + tx + " " + tz);
					}
				}
			}
			counted.sort(Comparator.comparingLong((long[] c) -> -c[0]).thenComparingLong(c -> c[1]).thenComparingLong(c -> c[2]));
			for (int i = 0; i < Math.min(64, counted.size()); i++) lines.add("dense " + counted.get(i)[1] + " " + counted.get(i)[2] + " " + counted.get(i)[0]);
			Files.write(tiles, lines, StandardCharsets.US_ASCII);
			System.out.println("TILE_TIMING selected " + lines.size() + " tiles; densest " + counted.getFirst()[0] + " channel samples");
			return;
		}
		List<int[]> dense = new ArrayList<>(), grid = new ArrayList<>();
		for (String line : Files.readAllLines(tiles, StandardCharsets.US_ASCII)) {
			String[] parts = line.split(" ");
			(parts[0].equals("dense") ? dense : grid).add(new int[] { Integer.parseInt(parts[1]), Integer.parseInt(parts[2]) });
		}
		var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
		for (int[] t : dense.subList(0, 2)) context.generator.generate(t[0] + 1000, t[1]).join().close();
		for (var set : List.of(new Object[] { "dense", dense }, new Object[] { "grid", grid })) {
			@SuppressWarnings("unchecked") List<int[]> list = (List<int[]>) set[1];
			long cpu = os.getProcessCpuTime(), wall = System.nanoTime();
			long checksum = 0;
			for (int[] t : list) {
				try (Tile tile = context.generator.generate(t[0], t[1]).join()) {
					long[] sum = { checksum };
					tile.iterate((cell, x, z) -> sum[0] = sum[0] * 31 + Float.floatToRawIntBits(cell.height));
					checksum = sum[0];
				}
			}
			System.out.printf(Locale.ROOT, "TILE_TIMING set=%s tiles=%d processCpuMs=%.1f wallMs=%.1f (wall under load) checksum=%016x%n", set[0], list.size(),
				(os.getProcessCpuTime() - cpu) / 1e6, (System.nanoTime() - wall) / 1e6, checksum);
		}
		context.close();
		System.exit(0);
	}

	private static Preset preset(Path file) throws Exception {
		Preset preset;
		try (var reader = Files.newBufferedReader(file)) {
			preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		return preset;
	}
}
