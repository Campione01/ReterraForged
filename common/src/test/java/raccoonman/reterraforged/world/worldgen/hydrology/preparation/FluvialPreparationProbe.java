package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

/** Manual owner-preset probe; does not launch Minecraft or touch a save. */
public final class FluvialPreparationProbe {
	private static final long SEED = 42L;

	private FluvialPreparationProbe() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length != 4) throw new IllegalArgumentException("Usage: FluvialPreparationProbe <preset.json> <store> <lab-DEM.json> <quiet-lock>");
		Path quietLock = Path.of(args[3]);
		boolean quietAtStart = quiet(quietLock);
		TestContexts.bootstrapMinecraft();
		Preset preset;
		try (var reader = Files.newBufferedReader(Path.of(args[0]))) {
			preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		preset.fluvialErosion().maximumComputedIslands = 1;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), SEED);
		Path root = Path.of(args[1]);
		if (Files.exists(root)) throw new IOException("Use a fresh task-owned probe store: " + root);
		var store = new HydrologyArtifactStore(root, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		int workers = Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 16);
		var stages = new EnumMap<Stage, Long>(Stage.class);
		var vm = Runtime.getRuntime();
		var labComparisonNanos = new AtomicLong();
		var service = new FluvialPreparationService(store, workers, () -> vm.maxMemory() - (vm.totalMemory() - vm.freeMemory()), input -> {
			long start = System.nanoTime();
			try {
				compareLab(input, Path.of(args[2]));
			} catch (IOException failure) {
				throw new java.io.UncheckedIOException(failure);
			}
			labComparisonNanos.set(System.nanoTime() - start);
			return HydrologySolver.solve(input);
		});
		FluvialPreparationResult ready;
		var peak = new AtomicLong();
		try (var meter = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(task -> {
			var thread = new Thread(task, "RTF-D2-Probe-Heap");
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		})) {
			var measure = meter.scheduleAtFixedRate(() -> peak.accumulateAndGet(vm.totalMemory() - vm.freeMemory(), Math::max),
				0, 10, java.util.concurrent.TimeUnit.MILLISECONDS);
			try {
				ready = service.prepare(request, () -> false, progress -> {
					if (stages.putIfAbsent(progress.stage(), progress.elapsedMillis()) == null) {
						System.out.printf(Locale.ROOT, "D2 stage %s (%d/%d)%n", progress.stage(), progress.islandIndex(), progress.islandCount());
					}
				});
			} finally {
				measure.cancel(false);
			}
		}
		var report = ready.islands().getFirst();
		var manifest = ready.manifest().island(0);
		long manifestBytes = Files.size(ready.storeDirectory().resolve(ready.manifestKey().fileName()));
		long bindingBytes = raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding.from(ready.manifest()).serialize().length;
		var reopened = FluvialRepository.open(ready.storeRoot(), ready.manifestKey(), FluvialRepository.Identity.of(preset, SEED), 96);
		try {
			var reader = reopened.overlay().islands().getFirst().reader();
			if (reader.header().seaLevel != report.seaLevel() || !manifest.equals(reopened.manifest().island(0))) {
				throw new IOException("World repository changed the result identity");
			}
			System.out.printf(Locale.ROOT, "D2 world-open=PASS seaLevel=%.9f workers=%d domain=%s manifest=%s%n",
				report.seaLevel(), workers, report.domainId(), ready.manifestKey().fingerprint());
		} finally {
			reopened.overlay().release();
		}
		System.out.printf(Locale.ROOT, "D2 lattice=%s LAND=%d excluded=%d owned=%d units=%d riverMaps=%d%n", report.lattice(),
			report.landNodes(), report.excludedNodes(), report.ownedNodes(), report.unitsPerNormalized(), manifest.riverContinents().length);
		System.out.printf(Locale.ROOT, "D2 inputHash=%s storedFormHash=%s raster=%d vectors=%d manifest=%d binding=%d bytes%n",
			report.inputContentHash(), report.storedFormHash(), report.rasterBytes(), report.vectorsBytes(), manifestBytes, bindingBytes);
		if (quietAtStart && quiet(quietLock)) {
			System.out.printf(Locale.ROOT, "D2 elapsed=%d ms; sample=%d ms solve=%d ms (lab compare=%d ms) write=%d ms verify=%d ms; sampled peak=%d bytes%n",
				ready.elapsedMillis(), report.sampleMillis(), report.solveMillis(), labComparisonNanos.get() / 1_000_000L,
				report.writeMillis(), report.verifyMillis(), peak.get());
			System.out.println("D2 stage start ms: " + stages);
		} else {
			System.out.println("D2 timings omitted: QUIET was not released before and after the run");
		}
	}

	private static boolean quiet(Path lock) throws IOException {
		try (var reader = Files.newBufferedReader(lock)) {
			return "RELEASED".equals(reader.readLine());
		}
	}

	private static void compareLab(HydrologyInput input, Path file) throws IOException {
		JsonObject info;
		try (var reader = Files.newBufferedReader(file)) {
			info = JsonParser.parseReader(reader).getAsJsonObject();
		}
		int originX = info.get("originX").getAsInt(), originZ = info.get("originZ").getAsInt();
		int spacing = info.get("spacing").getAsInt(), width = info.get("width").getAsInt(), height = info.get("height").getAsInt();
		if (spacing != input.spacing || ((int) input.originX - originX) % spacing != 0
			|| ((int) input.originZ - originZ) % spacing != 0) throw new IOException("Lab and D2 lattice are not aligned");
		int nodes = Math.multiplyExact(width, height);
		String stem = info.get("name").getAsString();
		byte[] land = Files.readAllBytes(file.resolveSibling(stem + ".land.u8"));
		byte[] terrain = Files.readAllBytes(file.resolveSibling(stem + ".ttype.u8"));
		var moisture = ByteBuffer.wrap(Files.readAllBytes(file.resolveSibling(stem + ".moist.f32"))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
		var elevation = ByteBuffer.wrap(Files.readAllBytes(file.resolveSibling(stem + ".z0.f32"))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
		if (land.length != nodes || terrain.length != nodes || moisture.capacity() != nodes || elevation.capacity() != nodes) {
			throw new IOException("Lab DEM array sizes do not match metadata");
		}
		int labLand = 0, overlap = 0, bothLand = 0, landDiff = 0, heightsDiff = 0, rockDiff = 0, rainDiff = 0, anyDiff = 0, landDriversDiff = 0;
		for (byte sample : land) if (sample != 0) labLand++;
		for (int j = 0; j < input.height; j++) {
			int labZ = ((int) input.originZ - originZ) / spacing + j;
			if (labZ < 0 || labZ >= height) continue;
			for (int i = 0; i < input.width; i++) {
				int labX = ((int) input.originX - originX) / spacing + i;
				if (labX < 0 || labX >= width) continue;
				int lab = labZ * width + labX, node = j * input.width + i;
				boolean a = land[lab] != 0, b = input.nodeKind[node] == HydrologyInput.LAND;
				overlap++;
				if (a && b) bothLand++;
				if (a != b) landDiff++;
				if (different(elevation.get(lab), input.baseElevation[node])) heightsDiff++;
				boolean rock = different(Drivers.erodibility(Byte.toUnsignedInt(terrain[lab])), input.erodibility[node]);
				boolean rain = different(Drivers.rain(moisture.get(lab), Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH), input.rain[node]);
				if (rock) rockDiff++;
				if (rain) rainDiff++;
				if (rock || rain) {
					anyDiff++;
					if (a && b) landDriversDiff++;
				}
			}
		}
		System.out.printf(Locale.ROOT,
			"D2 LAB origin=(%d,%d) grid=%dx%d LAND=%d; overlap=%d commonLAND=%d landDiff=%d baseElevationDiff=%d erodibilityDiff=%d rainDiff=%d eitherDriverDiff=%d (%.4f%%) commonLandDriverDiff=%d (%.4f%%)%n",
			originX, originZ, width, height, labLand, overlap, bothLand, landDiff, heightsDiff, rockDiff, rainDiff, anyDiff,
			100.0 * anyDiff / overlap, landDriversDiff, 100.0 * landDriversDiff / bothLand);
	}

	private static boolean different(float a, float b) {
		return Float.floatToRawIntBits(a) != Float.floatToRawIntBits(b);
	}
}
