package raccoonman.reterraforged.test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Launch options shared by the offline test subprocesses. */
public final class TestJvm {
	private TestJvm() {}

	public static List<String> command(String profile, int heapMiB, String... args) throws IOException, InterruptedException {
		return command(profile, heapMiB, false, args);
	}

	public static List<String> fixedBudget(String profile, int heapMiB, String... args) throws IOException, InterruptedException {
		return command(profile, heapMiB, true, args);
	}

	private static List<String> command(String profile, int heapMiB, boolean fixed, String... args)
			throws IOException, InterruptedException {
		int requested = fixed ? heapMiB : Integer.getInteger("rtf.test.heap." + profile, measuredHeap(profile, heapMiB));
		int available = HeavyJvmTestGuard.heap(profile, requested);
		int effective = fixed ? requested : available;
		var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
			"-Xmx" + effective + "m", "-XX:+UseG1GC", "-XX:G1PeriodicGCInterval=30000",
			"-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=30"));
		String directory = System.getenv("RTF_TEST_HEAP_LOG_DIR");
		if (directory != null) {
			Path log = Path.of(directory).resolve(profile + "-%p.gc");
			command.add("-Xlog:gc:file=\"" + log.toString().replace('\\', '/') + "\"");
		}
		command.addAll(List.of(args));
		return command;
	}

	private static int measuredHeap(String profile, int fallback) {
		// Round up the observed pre-GC peak plus at least one live set (64 MiB minimum).
		// Retain the original budget when the capture did not collect or the estimate exceeds it.
		int measured = switch (profile) {
			case "preset-datapack-gate" -> 576;
			case "fluvial-seam-class-load" -> 512;
			case "landmass-store-writer" -> 192;
			case "v2-freeze-GateFixtures" -> 1792;
			case "v2-freeze-D210SeamFixture", "v2-freeze-D226TerraceFixtures" -> 320;
			case "v2-freeze-LegacyJoinFixtures" -> 384;
			case "v2-freeze-ClimatePulseFixtures", "v2-freeze-GorgeFixtures",
				"v2-freeze-RelictFixtures", "v2-freeze-TerraceFixtures" -> 256;
			default -> fallback;
		};
		return Math.min(measured, fallback);
	}
}
