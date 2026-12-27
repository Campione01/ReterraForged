package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.test.TestDeadlines;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


/**
 * The hydrology v2 package is developed and audited outside this repository and comes in as a frozen, numbered revision.
 * These tests keep the copy here equal to that revision and run the revision's own fixtures.
 */
public class V2FreezeTest {
	private static final String PACKAGE_PATH = "raccoonman/reterraforged/world/worldgen/hydrology/v2";
	private static final String REVISION = "delta14";
	private static final String PINNED = "/v2/freeze-revision-" + REVISION + ".sha256";
	private static final String FIXTURES = "raccoonman.reterraforged.world.worldgen.hydrology.v2.";

	@Test
	public void sourcesMatchTheFrozenRevision() throws Exception {
		Map<String, Map<String, String>> pinned = readPinned();
		this.compare("main", Path.of("src/main/java", PACKAGE_PATH), pinned.get("main"), List.of());
		// This class belongs to the repository, not to the revision.
		this.compare("test", Path.of("src/test/java", PACKAGE_PATH), pinned.get("test"), List.of(V2FreezeTest.class.getSimpleName() + ".java"));
	}

	@Test
	@DisplayName("Legacy delta14 gate fixtures retain their pinned land and read hashes")
	public void gateFixturesPass() throws Exception {
		assertFixture(runFixture("GateFixtures", 2048), "GateFixtures", 246,
			"PASS restricted lake profile and interior 0.5 map to the tie-study parameters");
	}

	@Test
	@DisplayName("Legacy delta14 revision mains retain their original river rules")
	public void revisedFixtureMainsPass() throws Exception {
		checkFixture("D210SeamFixture", 0, "PASS R1 aligned seam", "PASS R1 translated vertical seam",
			"PASS R1 corner seam", "PASS R1 real alternate outlet", "PASS R1 terrace seam");
		checkFixture("D210ReadIdentityFixtures", 0, "PASS R2", "PASS R3");
		checkFixture("D210PlanformFixtures", 0, "PASS R4", "PASS R5", "PASS R6");
		checkFixture("D210DecodingFixtures", 0, "PASS R7", "PASS R8", "PASS R9");
		checkFixture("PlanformFixtures", 65);
		checkFixture("RelictFixtures", 22);
		checkFixture("MergeFixtures5bc", 3);
		checkFixture("TerraceFixtures", 50);
		checkFixture("ContentHashFixture", 1);
		checkFixture("GorgeFixtures", 34, "PASS ordinary soft rock keeps its raster hardness in bands");
		checkFixture("JoinFixtures", 3);
		checkFixture("ClimatePulseFixtures", 10);
		checkFixture("D204Fixtures", 13);
		checkFixture("LegacyJoinFixtures", 7);
		checkFixture("SpillReaderFixture", 0, "PASS SpillReaderFixture");
		checkFixture("D223StitchFixtures", 0,
			"PASS D238 an old pit rises by the rise of its rim, and fills to the level inside a new closure",
			"PASS D238 a new closure fills with its margin, through panel seams",
			"PASS D260 the enclosure depth bound across a panel seam",
			"PASS D257 an old hollow that the fills enclose rises to their level",
			"PASS D257 enclosed old hollows against the whole-grid oracle on 60 random flats",
			"PASS D227 review case G basin across three by two panels");
		checkFixture("D226RaiseFixtures", 0, "PASS D227 a second round retracts the route to the old spill level",
			"PASS D238 the outlet rounds end with a confirming measure",
			"PASS D244 old water lifted dry behind a lifted rim counts as open ground",
			"PASS D238 a pit below the old spill level is released");
		checkFixture("D226TerraceFixtures", 0, "PASS D226 T2", "PASS D227 softened terrace outlet",
			"PASS D238 a floor tread behind a softened rim is measured again");
		checkFixture("D238BeltFixtures", 0, "PASS D244 a sea inlet lifted dry behind a restored rim is an origin",
			"PASS D244 a floor sunk by the restoration is released in the round of a retraction",
			"PASS D257 the raise guard at one node per block",
			"PASS D257 the raise guard at the production spacing",
			"PASS D260 the raise guard reads still-restored coastal supports",
			"PASS D260 the raise guard bounds a removal",
			"PASS D238 the second pass, and a hollow no retraction opens");
		// These two mains take the behaviour to expect: "fixed" is this core's, "legacy" the core's before d-11.
		assertFixture(runFixture("D223PlanformCrossingCases", 512, "fixed"), "D223PlanformCrossingCases", 0, "N2 false retained chord",
			"N2 missed retained edge", "N2 shared anchor", "N2 crossing beyond a shared anchor");
		assertFixture(runFixture("D223ReaderSideCases", 512, "fixed"), "D223ReaderSideCases", 0, "D223 N3 GREEN");
	}

	private void checkFixture(String name, int minimum, String... required) throws Exception {
		assertFixture(runFixture(name, 512), name, minimum, required);
	}

	private void assertFixture(String output, String name, int minimum, String... required) {
		if (minimum > 0) {
			var count = java.util.regex.Pattern.compile("^([0-9]+) passed, 0 failed\\b", java.util.regex.Pattern.MULTILINE).matcher(output);
			assertTrue(count.find() && Integer.parseInt(count.group(1)) >= minimum, name + " lost fixture coverage:\n" + output);
		}
		for (String pass : required) {
			assertTrue(output.lines().anyMatch(line -> line.equals(pass) || line.startsWith(pass + " ")),
				name + " missing " + pass + ":\n" + output);
		}
	}

	private String runFixture(String name, int heapMiB, String... arguments) throws Exception {
		// The standalone fixtures may call System.exit, so each runs in its own JVM.
		List<String> command = TestJvm.command("v2-freeze-" + name, heapMiB);
		// These mains pin the pre-producer-29 solver as well as the old bank equations.
		// Set both on the child JVM only. The current river table changes even the stored header.
		command.add("-Drtf.fluvial.sideCut=legacy");
		for (var piece : RiverPieces.values()) command.add("-Drtf.fluvial." + piece.key() + "=false");
		command.add("-cp");
		command.add(System.getProperty("java.class.path"));
		command.add(FIXTURES + name);
		command.addAll(List.of(arguments));
		Path log = Files.createTempFile("rtf-v2-fixtures", ".log");
		try {
			Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
			boolean finished = TestDeadlines.await(process, 10, TimeUnit.MINUTES);
			if (!finished) {
				process.destroyForcibly().waitFor();
			}
			String output = Files.readString(log, StandardCharsets.UTF_8);
			assertTrue(finished, name + " did not finish; " + TestDeadlines.processState(process) + "\n" + output);
			assertEquals(0, process.exitValue(), name + " failed:\n" + output);
			return output;
		} finally {
			Files.deleteIfExists(log);
		}
	}

	private void compare(String section, Path directory, Map<String, String> pinned, List<String> allowedExtra) throws Exception {
		assertTrue(Files.isDirectory(directory), "run with the common project as working directory; missing " + directory.toAbsolutePath());
		Map<String, String> actual = new TreeMap<>();
		try (Stream<Path> files = Files.list(directory)) {
			for (Path file : (Iterable<Path>) files::iterator) {
				String name = file.getFileName().toString();
				if (name.endsWith(".java") && !allowedExtra.contains(name)) {
					actual.put(name, sha256WithUnixLineEndings(file));
				}
			}
		}
		List<String> problems = new ArrayList<>();
		for (Map.Entry<String, String> entry : pinned.entrySet()) {
			String found = actual.get(entry.getKey());
			if (found == null) {
				problems.add("missing " + entry.getKey());
			} else if (!found.equals(entry.getValue())) {
				problems.add("changed " + entry.getKey() + " (pinned " + entry.getValue() + ", found " + found + ")");
			}
		}
		for (String name : actual.keySet()) {
			if (!pinned.containsKey(name)) {
				problems.add("not in the revision " + name);
			}
		}
		if (!problems.isEmpty()) {
			fail("hydrology v2 [" + section + "] differs from frozen revision " + REVISION + "; a change needs a new revision and an updated " + PINNED + ":\n" + String.join("\n", problems));
		}
	}

	private static Map<String, Map<String, String>> readPinned() throws IOException {
		Map<String, Map<String, String>> sections = new TreeMap<>();
		try (InputStream stream = V2FreezeTest.class.getResourceAsStream(PINNED)) {
			assertTrue(stream != null, "missing test resource " + PINNED);
			Map<String, String> current = null;
			for (String raw : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
				String line = raw.strip();
				if (line.isEmpty() || line.startsWith("#")) {
					continue;
				}
				if (line.startsWith("[") && line.endsWith("]")) {
					current = new TreeMap<>();
					sections.put(line.substring(1, line.length() - 1), current);
					continue;
				}
				assertTrue(current != null, "entry before a section in " + PINNED + ": " + line);
				int space = line.indexOf(' ');
				assertTrue(space == 64, "bad line in " + PINNED + ": " + line);
				current.put(line.substring(space + 1).strip(), line.substring(0, space));
			}
		}
		assertTrue(sections.containsKey("main") && sections.containsKey("test"), PINNED + " needs [main] and [test]");
		assertTrue(sections.get("main").size() >= 30, "implausibly short [main] list in " + PINNED);
		return sections;
	}

	// The repository may check files out with CRLF; the revision is defined on LF.
	private static String sha256WithUnixLineEndings(Path file) throws Exception {
		byte[] bytes = Files.readAllBytes(file);
		byte[] normalised = new byte[bytes.length];
		int length = 0;
		for (int i = 0; i < bytes.length; i++) {
			if (bytes[i] == '\r' && i + 1 < bytes.length && bytes[i + 1] == '\n') {
				continue;
			}
			normalised[length++] = bytes[i];
		}
		MessageDigest digest = MessageDigest.getInstance("SHA-256");
		digest.update(normalised, 0, length);
		StringBuilder hex = new StringBuilder(64);
		for (byte part : digest.digest()) {
			hex.append(Character.forDigit((part >> 4) & 0xF, 16)).append(Character.forDigit(part & 0xF, 16));
		}
		return hex.toString();
	}
}
