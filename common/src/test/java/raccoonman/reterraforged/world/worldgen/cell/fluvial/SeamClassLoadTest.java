package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.test.TestDeadlines;
import org.junit.jupiter.api.Test;


/**
 * Gate G3(3): with REALISTIC off the mod's start and the generator load no hydrology class, no surface water class and no fluvial
 * seam class except, at most, the FluvialOverlay interface. Runs SeamClassLoadProbe in a child JVM with class-load logging, because
 * this test JVM has loaded whatever other tests used.
 */
class SeamClassLoadTest {
	static final String HYDROLOGY = "raccoonman.reterraforged.world.worldgen.hydrology.";
	static final String SEAM = "raccoonman.reterraforged.world.worldgen.cell.fluvial.";
	static final String WATER = "raccoonman.reterraforged.world.worldgen.surface.fluvial.";
	static final String ALLOWED = SEAM + "FluvialOverlay";
	static final String WORLD_SEAM = HYDROLOGY + "landscape.world.";

	/** The classes a fresh child JVM loaded, given the probe's arguments. */
	static List<String> loaded(String... probeArgs) throws Exception {
		Path dir = Files.createTempDirectory("rtf-seam-classload");
		Path log = dir.resolve("classload.txt");
		try {
			List<String> command = TestJvm.command("fluvial-seam-class-load", 2048);
			// A relative file name: a drive letter's colon would end the -Xlog option.
			command.add("-Xlog:class+load=info:file=classload.txt");
			command.add("-cp");
			command.add(System.getProperty("java.class.path"));
			command.add(SeamClassLoadProbe.class.getName());
			command.addAll(List.of(probeArgs));
			// A Windows child inherits a below-normal priority class and the CPU affinity of this JVM.
			Path console = dir.resolve("probe.log");
			Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
				.redirectOutput(console.toFile()).start();
			try {
				assertTrue(TestDeadlines.await(process, 10, TimeUnit.MINUTES), () -> TestDeadlines.processState(process));
			} finally {
				if (process.isAlive()) process.destroyForcibly().waitFor();
			}
			assertEquals(0, process.exitValue(), "probe JVM failed:\n" + Files.readString(console));
			List<String> loaded = new ArrayList<>();
			for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
				int start = line.indexOf("] ");
				if (start >= 0) {
					String name = line.substring(start + 2).split(" ")[0];
					if (name.startsWith("raccoonman.reterraforged.")) {
						loaded.add(name);
					}
				}
			}
			return loaded;
		} finally {
			// The probe also writes Minecraft's logs/ folder here; everything below dir was created by this test.
			try (var paths = Files.walk(dir)) {
				for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
					Files.deleteIfExists(path);
				}
			}
		}
	}

	static List<String> forbidden(List<String> loaded) {
		return loaded.stream().filter(name -> name.startsWith(HYDROLOGY) || name.startsWith(WATER)
			|| (name.startsWith(SEAM) && !name.equals(ALLOWED) && !name.equals(SeamClassLoadProbe.class.getName()))).toList();
	}

	@Test
	void realisticOffLoadsNoOverlayCode() throws Exception {
		List<String> loaded = loaded();
		System.out.println("[seam] probe loaded " + loaded.size() + " RTF classes; seam interface loaded: " + loaded.contains(ALLOWED));
		assertTrue(loaded.contains("raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator"), "the probe generated no tiles");
		assertTrue(forbidden(loaded).isEmpty(), "REALISTIC off loaded " + forbidden(loaded));
	}

	@Test
	void theModStartLoadsNoClassOfTheLoaderSeam() throws Exception {
		List<String> loaded = loaded("bootstrap");
		assertTrue(loaded.contains("raccoonman.reterraforged.RTFCommon"), "the probe did not run the mod start");
		List<String> seam = List.of(WORLD_SEAM + "FluvialOverlaySources", WORLD_SEAM + "FluvialOverlaySource", WORLD_SEAM + "FluvialOverlayRequest",
			WORLD_SEAM + "FluvialOverlayUnavailableException", WORLD_SEAM + "WorldFluvialRepositoryLoader");
		List<String> found = loaded.stream().filter(seam::contains).toList();
		System.out.println("[seam] mod start loaded " + loaded.size() + " RTF classes, of the loader seam " + found);
		assertTrue(found.isEmpty(), "the mod start loaded " + found);
		assertTrue(forbidden(loaded).isEmpty(), "the mod start loaded " + forbidden(loaded));
	}

	@Test
	void clientPreflightWithNoPresetOrRealisticOffLoadsNoHydrology() throws Exception {
		List<String> loaded = loaded("client-preflight");
		String preflight = "raccoonman.reterraforged.client.gui.screen.FluvialWorldPreflight";
		assertTrue(loaded.contains(preflight), "the probe did not exercise the client preflight");
		assertTrue(loaded.stream().noneMatch(name -> name.startsWith(preflight + "$Realistic")), "the verifier was loaded");
		assertTrue(forbidden(loaded).isEmpty(), "the client preflight loaded " + forbidden(loaded));
	}
}
