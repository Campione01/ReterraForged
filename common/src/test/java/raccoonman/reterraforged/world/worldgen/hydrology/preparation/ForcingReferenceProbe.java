package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;

/**
 * Manual reference check: prepares one island through the editor's own (canonical) preparation service, in this JVM once per
 * requested run, and prints the main landmass's lattice and stored-form content hash with the run's forcing and worker count.
 * Usage: ForcingReferenceProbe <owner.json | default | default-noshore> <seed> <quality> <fresh scratch> <run>...
 * where a run is FORCING:WORKERS, FORCING one of ErosionForcing's names. "default-noshore" is RTF's default preset with
 * shoreDepth 0, the preset the lab's default-island dumps were made from.
 */
public final class ForcingReferenceProbe {
	private ForcingReferenceProbe() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length < 5) throw new IllegalArgumentException("Usage: ForcingReferenceProbe <owner.json|default|default-noshore> <seed> <quality> <fresh scratch> <FORCING:WORKERS>...");
		Path scratch = Path.of(args[3]).toAbsolutePath().normalize();
		if (Files.exists(scratch)) throw new IllegalArgumentException("Scratch exists: " + scratch);
		Files.createDirectories(scratch);
		long seed = Long.parseLong(args[1]);
		FluvialQuality quality = FluvialQuality.valueOf(args[2].toUpperCase(Locale.ROOT));
		TestContexts.bootstrapMinecraft();
		var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
		for (int i = 4; i < args.length; i++) {
			String[] run = args[i].split(":");
			ErosionForcing forcing = ErosionForcing.valueOf(run[0]);
			int workers = Integer.parseInt(run[1]);
			Preset preset = preset(args[0]);
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().quality = quality;
			Path store = scratch.resolve(forcing.name() + "-" + workers);
			long cpu = os.getProcessCpuTime(), wall = System.nanoTime();
			var request = FluvialPreparationRequest.control(preset, TestContexts.noise(preset), seed, null, forcing);
			var result = new FluvialPreparationService(store, workers).prepare(request, () -> false, ignored -> {});
			var report = result.islands().getFirst();
			System.out.printf(Locale.ROOT, "FORCING_REFERENCE preset=%s seed=%d quality=%s forcing=%s workers=%d islands=%d lattice=%s excluded=%d storedFormHash=%s settings=%s%n",
				args[0], seed, quality, forcing.name(), workers, result.islands().size(), report.lattice(), report.excludedNodes(),
				report.storedFormHash().value(), request.settingsFingerprint().value());
			System.out.printf(Locale.ROOT, "FORCING_REFERENCE time preset=%s quality=%s forcing=%s workers=%d wall %.2f s process CPU %.2f s (under load)%n",
				args[0], quality, forcing.name(), workers, (System.nanoTime() - wall) / 1e9, (os.getProcessCpuTime() - cpu) / 1e9);
		}
	}

	private static Preset preset(String name) throws Exception {
		if (name.equals("default")) return TestContexts.preset();
		if (name.equals("default-noshore")) {
			Preset preset = TestContexts.preset();
			preset.world().properties.shoreDepth = 0;
			return preset;
		}
		try (var reader = Files.newBufferedReader(Path.of(name))) {
			return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
	}
}
