package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Manual before/after run of the real CPU preparation service on the Stage G DRAFT/FAST corpus. */
public final class StageHSeedParity {
	private static final long MINIMUM_FREE = 3L << 30;
	private static final String HEADER = "preset,seed,quality,outcome,ready_islands,manifest_key,domain_ids,stored_form_hashes,"
		+ "input_content_hashes,lattice_geometry,owned_boxes,river_map_counts,land_nodes,excluded_nodes,owned_nodes,growth_steps,"
		+ "units_per_normalized,sea_level_blocks,border_x,border_z,required_mib,available_mib,recommended_quality,detail,retained_store_bytes";

	private StageHSeedParity() {}

	public static void main(String[] args) throws Exception {
		if (args.length < 4 || args.length > 9 || args.length == 8) throw usage();
		String mode = args[3];
		if (!List.of("baseline", "final").contains(mode)) throw usage();
		int workers = args.length >= 5 ? Integer.parseInt(args[4]) : 16;
		String selection = args.length >= 6 ? args[5] : "both";
		String quality = args.length >= 7 ? args[6] : "both";
		int first = args.length == 9 ? Integer.parseInt(args[7]) : 0;
		int last = args.length == 9 ? Integer.parseInt(args[8]) : 49;
		if (workers < 1 || workers > 16 || !List.of("default", "owner", "both").contains(selection)
			|| !List.of("DRAFT", "FAST", "both").contains(quality) || first < 0 || last > 49 || first > last) throw usage();
		Method growth = growthAccessor(mode);
		var requestedCsv = Path.of(args[1]).toAbsolutePath().normalize();
		var scratch = Path.of(args[2]).toRealPath();
		if (requestedCsv.getParent() == null || scratch.getParent() == null || !Files.isDirectory(scratch)) throw usage();
		var output = requestedCsv.getParent().toRealPath().resolve(requestedCsv.getFileName());
		if (output.startsWith(scratch)) throw new IOException("Keep the output CSV outside the disposable scratch directory");
		requireFree(scratch);
		requireFree(output.getParent());
		TestContexts.bootstrapMinecraft();
		List<FluvialQuality> qualities = "both".equals(quality) ? List.of(FluvialQuality.DRAFT, FluvialQuality.FAST)
			: List.of(FluvialQuality.valueOf(quality));
		long peakRetained = 0;
		int rows = 0;
		try (var writer = Files.newBufferedWriter(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			writer.write(HEADER);
			writer.newLine();
			writer.flush();
			for (String presetName : List.of("default", "owner")) {
				if (!"both".equals(selection) && !presetName.equals(selection)) continue;
				Preset base = "default".equals(presetName) ? Presets.makeRTFDefault() : readPreset(Path.of(args[0]));
				for (FluvialQuality level : qualities) {
					var preset = base.copy();
					preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
					preset.fluvialErosion().quality = level;
					var noise = TestContexts.noise(preset);
					for (int seed = first; seed <= last; seed++) {
						requireFree(scratch);
						var request = new FluvialPreparationRequest(preset, noise, seed);
						List<Object> row;
						try (var run = new ScratchStore(scratch)) {
							row = prepare(presetName, seed, level, workers, request, run.path(), growth);
							requireFree(scratch);
						} catch (Exception failure) {
							throw new IOException("Stage H " + mode + " stopped at " + presetName + ' ' + seed + ' ' + level, failure);
						}
						peakRetained = Math.max(peakRetained, (long) row.getLast());
						writeRow(writer, row);
						rows++;
					}
					System.out.printf("Stage H %s %s %s: finished seeds %d..%d%n", mode, presetName, level, first, last);
				}
			}
		}
		System.out.printf("Stage H %s: %d rows, peak retained bytes in one store %d%n", mode, rows, peakRetained);
	}

	private static List<Object> prepare(String preset, int seed, FluvialQuality level, int workers, FluvialPreparationRequest request,
		Path scratch, Method growth) throws Exception {
		var service = new FluvialPreparationService(scratch, workers);
		FluvialPreparationResult result;
		try {
			result = service.prepare(request, () -> false, ignored -> {});
		} catch (IOException failure) {
			var refused = FluvialPreparationRefusedException.find(failure);
			if (refused == null || failure.getSuppressed().length != 0 || refused.getSuppressed().length != 0) throw failure;
			var border = refused.border();
			var memory = refused.memory();
			long bytes = retainedBytes(scratch);
			if (bytes != 0L) throw new IOException("A refused run left artifact bytes in its scratch store", failure);
			return fields(preset, seed, level, refused.kind(), 0, null, null, null, null, null, null, null, null,
				refused.kind() == FluvialPreparationRefusedException.Kind.LAND_EXCLUDED ? refused.excludedNodes() : null,
				null, null, null, null, border == null ? null : border.x(), border == null ? null : border.z(),
				memory == null ? null : memory.requiredMiB(), memory == null ? null : memory.availableMiB(),
				memory == null ? null : memory.recommendedQuality(), failure.getMessage(), bytes);
		}
		var reports = result.islands();
		var entries = List.of(result.manifest().islands());
		if (reports.isEmpty() || reports.size() != entries.size() || seed != result.worldSeed()) {
			throw new IOException("READY result disagrees with its manifest or request");
		}
		var growthSteps = new ArrayList<Integer>(reports.size());
		for (int i = 0; i < reports.size(); i++) {
			var report = reports.get(i);
			var entry = entries.get(i);
			var lattice = report.lattice();
			if (!entry.domainId().equals(report.domainId()) || !entry.storedFormHash().equals(report.storedFormHash())
				|| entry.originX() != lattice.originX() || entry.originZ() != lattice.originZ() || entry.spacing() != lattice.spacing()
				|| entry.width() != lattice.width() || entry.height() != lattice.height() || entry.enclosed() != lattice.enclosed()) {
				throw new IOException("READY report disagrees with its manifest at ordinal " + i);
			}
			int steps = growth == null ? 0 : ((Number) growth.invoke(report)).intValue();
			if (steps < 0 || steps > 0 && (!lattice.enclosed() || report.excludedNodes() != 0)) {
				throw new IOException("Invalid growth report at ordinal " + i + ": " + steps);
			}
			growthSteps.add(steps);
		}
		long bytes = retainedBytes(scratch);
		if (bytes <= 0) throw new IOException("READY run left no artifacts");
		return fields(preset, seed, level, "READY", reports.size(), result.manifestKey().fingerprint().value(),
			joined(reports, IslandReport::domainId), joined(reports, r -> r.storedFormHash().value()),
			joined(reports, r -> r.inputContentHash().value()), joined(reports, r -> geometry(r.lattice())),
			joined(entries, e -> e.ownedMinX() + ":" + e.ownedMinZ() + ":" + e.ownedMaxX() + ":" + e.ownedMaxZ()),
			joined(entries, e -> e.riverContinents().length), joined(reports, IslandReport::landNodes),
			joined(reports, IslandReport::excludedNodes), joined(reports, IslandReport::ownedNodes), joined(growthSteps, n -> n),
			joined(reports, IslandReport::unitsPerNormalized), joined(reports, IslandReport::seaLevel), null, null, null, null, null,
			joined(result.skippedCandidates(), skip -> skip.reason() + "@" + skip.x() + ':' + skip.z()), bytes);
	}

	private static String geometry(PreparationLattice lattice) {
		return lattice.originX() + ":" + lattice.originZ() + ":" + lattice.spacing() + ":" + lattice.width() + ":" + lattice.height() + ":" + lattice.enclosed();
	}

	private static <T> String joined(List<T> items, Function<T, ?> field) {
		return items.stream().map(item -> field.apply(item).toString()).collect(Collectors.joining(";"));
	}

	private static List<Object> fields(Object... values) {
		return java.util.Arrays.asList(values);
	}

	private static void writeRow(BufferedWriter out, List<Object> row) throws IOException {
		if (row.size() != HEADER.split(",").length) throw new IOException("Stage H CSV row does not match its schema");
		for (int i = 0; i < row.size(); i++) {
			if (i != 0) out.write(',');
			Object value = row.get(i);
			if (value == null) continue;
			String field = value.toString();
			if (field.indexOf(',') >= 0 || field.indexOf('"') >= 0 || field.indexOf('\r') >= 0 || field.indexOf('\n') >= 0) {
				out.write('"');
				out.write(field.replace("\"", "\"\""));
				out.write('"');
			} else {
				out.write(field);
			}
		}
		out.newLine();
		out.flush();
	}

	private static Method growthAccessor(String mode) throws NoSuchMethodException {
		// Compile this one driver against the pinned baseline as well as the new report API.
		try {
			var method = IslandReport.class.getMethod("growthSteps");
			if ("baseline".equals(mode)) throw new IllegalStateException("Baseline classes already expose IslandReport.growthSteps()");
			return method;
		} catch (NoSuchMethodException absent) {
			if ("final".equals(mode)) throw absent;
			return null;
		}
	}

	private static Preset readPreset(Path path) throws IOException {
		try (var reader = Files.newBufferedReader(path)) {
			return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
	}

	private static void requireFree(Path location) throws IOException {
		long usable = Files.getFileStore(location).getUsableSpace();
		if (usable <= MINIMUM_FREE) throw new IOException("Stage H needs more than 3 GiB free at " + location + "; available bytes: " + usable);
	}

	private static long retainedBytes(Path root) throws IOException {
		long bytes = 0L;
		try (var walk = Files.walk(root)) {
			for (Path path : walk.toList()) {
				if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) bytes = Math.addExact(bytes, Files.size(path));
			}
		}
		return bytes;
	}

	private static IllegalArgumentException usage() {
		return new IllegalArgumentException("Usage: StageHSeedParity <owner-preset.json> <fresh-csv> <existing-scratch-dir> <baseline|final>"
			+ " [workers [default|owner|both [DRAFT|FAST|both [first-seed last-seed-inclusive]]]]");
	}

	private record ScratchStore(Path parent, Path path) implements AutoCloseable {
		private ScratchStore(Path parent) throws IOException {
			this(parent, Files.createTempDirectory(parent, "stage-h-seed-"));
		}

		@Override
		public void close() throws IOException {
			if (!parent.equals(path.getParent()) || !path.equals(path.toRealPath()) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("Not the Stage H scratch child: " + path);
			}
			Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
					Files.delete(file);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
					if (failure != null) throw failure;
					Files.delete(directory);
					return FileVisitResult.CONTINUE;
				}
			});
		}
	}
}
