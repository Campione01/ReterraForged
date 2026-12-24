package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.State;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.Step;

/**
 * A writer in a JVM of its own (256 MiB) commits landmasses into a world store and is killed with destroyForcibly: at every step
 * of the write order in turn, and at seeded random moments. After each kill the store is opened again and must show:
 * <ul>
 * <li>every file that has a final name is complete: byte for byte the file of a reference store that no writer was killed in, so
 * no damaged entry, raster or vectors file is ever there to be accepted;</li>
 * <li>the landmass that was being written is absent, or an orphan (raster without entry), or committed, exactly as the step says,
 * and every landmass the writer reported as committed is committed;</li>
 * <li>every temporary file left behind is reported and is used by nobody;</li>
 * <li>a restarted writer finishes: orphans are adopted (the entry a commit would have written) or the same computation commits them
 * and finds its own files; the finished store is the reference store byte for byte.</li>
 * </ul>
 * A killed process loses nothing the operating system already holds, so this proves the order and the atomicity of the steps, not
 * durability against a power failure.
 * <p>
 * The numbers of seeds are {@code -Drtf.store.killSeeds} (per step, default 3) and {@code -Drtf.store.killMoments} (default 12).
 * The worlds live in a folder of this test's own: under {@code RTF_STORE_SCRATCH} when that is set, else under java.io.tmpdir.
 */
class LandmassStoreKillTest {
	static final int COUNT = 6, MOMENT_COUNT = 24;
	static final int SEEDS = Integer.getInteger("rtf.store.killSeeds", 3), MOMENTS = Integer.getInteger("rtf.store.killMoments", 12);
	static Path scratch, source;
	static final Map<Integer, Map<String, String>> references = new HashMap<>();
	static int worlds;

	@BeforeAll
	static void prepare() throws Exception {
		String base = System.getenv("RTF_STORE_SCRATCH");
		scratch = base == null || base.isBlank() ? Files.createTempDirectory("rtf-landmass-kill-")
			: Files.createDirectory(Files.createDirectories(Path.of(base)).resolve("kill-" + System.nanoTime()));
		source = Files.createDirectory(scratch.resolve("solved"));
		Map<Integer, PreparedLandmass> solved = new TreeMap<>();
		solved.put(0, StoreLandmasses.solve(0, 0));
		solved.put(1, StoreLandmasses.solve(1, 1));
		StoreLandmasses.save(source, solved);
		// The reference stores: every landmass committed in this JVM, no writer killed.
		for (int count : new int[] { COUNT, MOMENT_COUNT }) {
			Path root = scratch.resolve("reference-" + count);
			StoreLandmasses.createEmptyStore(root);
			LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), message -> {
			});
			for (PreparedLandmass landmass : LandmassStoreKillChild.sequence(solved, count)) {
				store.commit(landmass);
			}
			references.put(count, tree(LandmassStore.directory(root)));
		}
	}

	@AfterAll
	static void removeOwnWorlds() throws IOException {
		references.clear();
		if (scratch != null) {
			try (var paths = Files.walk(scratch)) {
				for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
					Files.deleteIfExists(path);
				}
			}
		}
	}

	static Map<String, String> tree(Path directory) throws IOException {
		Map<String, String> hashes = new TreeMap<>();
		try (var files = Files.list(directory)) {
			for (Path file : files.toList()) {
				hashes.put(file.getFileName().toString(), ArtifactFingerprint.hash(Files.readAllBytes(file)).value());
			}
		}
		return hashes;
	}

	static Path newWorld() throws IOException {
		Path root = scratch.resolve("world-" + worlds++);
		StoreLandmasses.createEmptyStore(root);
		return root;
	}

	private static final Set<String> PROTOCOL = Set.of("WARN", "READY", "RESET", "ADOPTED", "COMMITTED", "DONE", "AT");

	static List<String> protocol(List<String> lines) {
		return lines.stream().filter(line -> PROTOCOL.contains(line.split(" ", 2)[0])).toList();
	}

	/** A running writer and what it has said so far. */
	static final class Writer {
		final Process process;
		private record Output(String line, IOException failure) {}
		private final LinkedBlockingQueue<Output> output = new LinkedBlockingQueue<>();
		private boolean outputEnded;
		final List<String> lines = new ArrayList<>();

		Writer(Path root, int count, boolean adopt, String... target) throws IOException, InterruptedException {
			this(root, count, adopt ? "adopt" : "commit", target);
		}

		Writer(Path root, int count, String mode, String... target) throws IOException, InterruptedException {
			List<String> command = TestJvm.command("landmass-store-writer", 256, "-XX:TieredStopAtLevel=1",
				"-cp", System.getProperty("java.class.path"), LandmassStoreKillChild.class.getName(), root.toString(), source.toString(), Integer.toString(count),
				mode);
			command.addAll(List.of(target));
			// A Windows child inherits the below-normal priority class and the CPU affinity of this JVM.
			this.process = new ProcessBuilder(command).redirectErrorStream(true).start();
			// No writer outlives the test by much, whatever goes wrong with it or with the test.
			this.process.onExit().orTimeout(TestDeadlines.nanos(180, TimeUnit.SECONDS), TimeUnit.NANOSECONDS)
				.exceptionally(late -> {
					System.err.println(TestDeadlines.processState(this.process));
					return this.process.destroyForcibly();
				});
			Thread.startVirtualThread(() -> {
				try (var input = new BufferedReader(new InputStreamReader(this.process.getInputStream(), StandardCharsets.UTF_8))) {
					for (String line; (line = input.readLine()) != null;) this.output.add(new Output(line, null));
					this.output.add(new Output(null, null));
				} catch (IOException failed) {
					this.output.add(new Output(null, failed));
				}
			});
		}

		/** Reads the writer's lines up to one that starts with {@code prefix}; null when the writer ended first. */
		String until(String prefix) throws IOException, InterruptedException {
			for (String line; (line = this.nextLine()) != null;) {
				this.lines.add(line);
				if (line.startsWith(prefix)) {
					return line;
				}
			}
			return null;
		}

		void kill() throws Exception {
			this.process.destroyForcibly();
			assertTrue(TestDeadlines.await(this.process, 60, TimeUnit.SECONDS), "the killed writer did not end");
			for (String line; (line = this.nextLine()) != null;) {
				this.lines.add(line);
			}
		}

		private String nextLine() throws IOException, InterruptedException {
			if (this.outputEnded) return null;
			Output event = TestDeadlines.poll(this.output, 45, TimeUnit.SECONDS);
			if (event == null) {
				String load = TestDeadlines.processState(this.process);
				this.process.destroyForcibly().waitFor();
				throw new AssertionError("Writer stopped reporting progress; " + load + "\n" + String.join("\n", this.lines));
			}
			if (event.failure() != null) throw event.failure();
			this.outputEnded = event.line() == null;
			return event.line();
		}

		void finish() throws Exception {
			String done = this.until("DONE");
			assertTrue(TestDeadlines.await(this.process, 120, TimeUnit.SECONDS), "the writer did not end");
			assertTrue(done != null && this.process.exitValue() == 0, "the restarted writer failed:\n" + String.join("\n", this.lines));
		}

		/**
		 * The lines of the child's protocol (LandmassStoreKillChild); the merged output may also hold the logging framework's own
		 * lines, such as a failure to roll a log file the parent JVM holds open.
		 */
		List<String> protocol() {
			return LandmassStoreKillTest.protocol(this.lines);
		}

		Set<String> reported(String word) {
			Set<String> ids = new HashSet<>();
			for (String line : this.lines) {
				if (line.startsWith(word + " ")) {
					ids.add(line.split(" ")[1]);
				}
			}
			return ids;
		}
	}

	@Test
	void aRepairKilledAtEachDeletionBoundaryRestartsWithoutTouchingAnotherLandmass() throws Exception {
		String id = StoreLandmasses.domainId(2);
		for (LandmassStore.RepairStep step : LandmassStore.RepairStep.values()) {
			Path root = scratch.resolve("repair-" + worlds++), directory = Files.createDirectories(LandmassStore.directory(root));
			try (var files = Files.list(LandmassStore.directory(scratch.resolve("reference-" + COUNT)))) {
				for (Path file : files.toList()) Files.copy(file, directory.resolve(file.getFileName()));
			}
			LandmassStore before = LandmassStore.open(root, StoreLandmasses.identity(), ignored -> { });
			LandmassEntry entry = before.lookup(id).entry();
			Set<String> own = Set.of(entry.fileName(), entry.storedForm().raster().fileName(), entry.storedForm().vectors().fileName());
			Path entryFile = directory.resolve(entry.fileName());
			byte[] corrupt = Files.readAllBytes(entryFile);
			corrupt[corrupt.length - 1] ^= 1;
			Files.write(entryFile, corrupt);
			Writer writer = new Writer(root, COUNT, "repair", "REPAIR_" + step.name(), "2");
			try {
				assertEquals("AT REPAIR_" + step + " " + id, writer.until("AT "), String.join("\n", writer.lines));
			} finally {
				if (writer.process.isAlive()) writer.kill();
			}
			Map<String, String> remaining = tree(directory);
			assertTrue(references.get(COUNT).keySet().containsAll(remaining.keySet()), "repair left a temporary backup");
			for (var expected : references.get(COUNT).entrySet()) {
				if (!own.contains(expected.getKey())) assertEquals(expected.getValue(), remaining.get(expected.getKey()), step + " changed another landmass");
			}
			Writer resumed = new Writer(root, COUNT, "repair");
			resumed.finish();
			assertEquals(references.get(COUNT), tree(directory));
			LandmassStore reopened = LandmassStore.open(root, StoreLandmasses.identity(), ignored -> { });
			assertEquals(State.COMMITTED, reopened.lookup(id).state());
			reopened.open(reopened.lookup(id).entry(), 1).close();
		}
	}

	/** What a restart finds after a kill; returns the state of every landmass of the sequence. */
	static Map<String, State> restart(Path root, int count, Set<String> reportedCommitted, int[] tally) throws Exception {
		Map<String, String> reference = references.get(count);
		Path directory = LandmassStore.directory(root);
		List<String> warnings = new ArrayList<>();
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		Map<String, String> found = tree(directory);
		Set<String> temporary = new HashSet<>();
		for (Map.Entry<String, String> file : found.entrySet()) {
			if (file.getKey().endsWith(".tmp")) {
				temporary.add(file.getKey());
			} else {
				assertEquals(reference.get(file.getKey()), file.getValue(), file.getKey() + " has its final name and is not the complete file");
			}
		}
		Set<String> leftovers = new HashSet<>();
		store.leftovers().forEach(path -> leftovers.add(path.getFileName().toString()));
		assertEquals(temporary, leftovers, "the temporary files left behind are the ones reported");
		assertEquals(temporary.size(), warnings.size(), warnings.toString());
		tally[0] += temporary.size();
		Map<String, State> states = new TreeMap<>();
		for (int index = 0; index < count; index++) {
			String id = StoreLandmasses.domainId(index);
			LandmassStore.Lookup lookup = store.lookup(id);
			states.put(id, lookup.state());
			boolean entryFile = found.containsKey(LandmassEntry.fileName(id));
			switch (lookup.state()) {
				case COMMITTED -> {
					assertTrue(entryFile);
					// The entry's files are there and verify against the entry: the landmass opens.
					assertTrue(found.containsKey(lookup.entry().storedForm().raster().fileName()) && found.containsKey(lookup.entry().storedForm().vectors().fileName()));
					store.open(lookup.entry(), 2).close();
				}
				case ORPHANED -> {
					assertFalse(entryFile);
					assertEquals(1, lookup.orphans().size());
					assertTrue(found.containsKey(lookup.orphans().get(0).raster().fileName()));
					tally[1]++;
				}
				case ABSENT -> assertFalse(entryFile);
				case DAMAGED -> fail("a restart found a damaged landmass: " + lookup.failure());
			}
		}
		for (String id : reportedCommitted) {
			assertEquals(State.COMMITTED, states.get(id), "the writer reported " + id + " as committed");
		}
		LandmassStore.Inventory inventory = store.inventory();
		assertTrue(inventory.entries().stream().allMatch(listed -> listed.failure() == null), inventory.entries().toString());
		assertEquals(temporary.size(), inventory.leftovers().size());
		return states;
	}

	/** Restarts a writer that finishes; returns the orphans it adopted (the others it committed again from their own files). */
	static Set<String> finishAndCompare(Path root, int count, boolean adopt, Set<String> orphans, int[] tally) throws Exception {
		Set<String> temporary = new HashSet<>(tree(LandmassStore.directory(root)).keySet());
		temporary.removeIf(name -> !name.endsWith(".tmp"));
		Writer restarted = new Writer(root, count, adopt);
		restarted.finish();
		Set<String> adopted = restarted.reported("ADOPTED"), committedAgain = new HashSet<>();
		for (String line : restarted.lines) {
			if (line.startsWith("COMMITTED ") && orphans.contains(line.split(" ")[1])) {
				assertTrue(line.endsWith("raster-found"), "the same computation did not find its own raster: " + line);
				committedAgain.add(line.split(" ")[1]);
			}
		}
		assertTrue(orphans.containsAll(adopted) && (adopt || adopted.isEmpty()), "adopted " + adopted + " of the orphans " + orphans);
		Set<String> dealtWith = new HashSet<>(adopted);
		dealtWith.addAll(committedAgain);
		assertEquals(orphans, dealtWith, "every orphan was adopted or committed again from its own files");
		tally[2] += adopted.size();
		tally[3] += committedAgain.size();
		Map<String, String> finished = tree(LandmassStore.directory(root));
		assertEquals(temporary, new HashSet<>(finished.keySet().stream().filter(name -> name.endsWith(".tmp")).toList()), "a restart removed or added temporary files");
		finished.keySet().removeIf(name -> name.endsWith(".tmp"));
		assertEquals(references.get(count), finished, "the finished store is not the reference store");
		return adopted;
	}

	@Test
	void aWriterKilledAtEachStepOfTheWriteOrderLeavesNothingOrACompleteLandmass() throws Exception {
		// leftover temporary files, orphans found, orphans adopted, orphans committed again by the same computation
		int[] tally = new int[4];
		int kills = 0;
		Map<Step, String> seen = new TreeMap<>();
		for (Step step : Step.values()) {
			for (int seed = 0; seed < SEEDS; seed++) {
				SplittableRandom random = new SplittableRandom(1000L * step.ordinal() + seed);
				int target = random.nextInt(COUNT);
				boolean adopt = seed % 2 == 0;
				String id = StoreLandmasses.domainId(target);
				Path root = newWorld();
				Writer writer = new Writer(root, COUNT, false, step.name(), Integer.toString(target));
				String at = writer.until("AT ");
				assertEquals("AT " + step + " " + id, at, "the writer did not reach the step:\n" + String.join("\n", writer.lines));
				writer.kill();
				kills++;
				assertNotEquals(0, writer.process.exitValue());
				Map<String, State> states = restart(root, COUNT, writer.reported("COMMITTED"), tally);
				State expected = switch (step) {
					case BEGIN, RASTER_PARTIAL, RASTER_STAGED -> State.ABSENT;
					case RASTER_MOVED, VECTORS_STAGED, VECTORS_MOVED, VERIFIED, ENTRY_PARTIAL, ENTRY_STAGED -> State.ORPHANED;
					case ENTRY_RENAMED, PUBLISHED -> State.COMMITTED;
				};
				assertEquals(expected, states.get(id), "killed at " + step);
				// Landmasses before the target are committed, those after it untouched.
				for (int index = 0; index < COUNT; index++) {
					if (index != target) {
						assertEquals(index < target ? State.COMMITTED : State.ABSENT, states.get(StoreLandmasses.domainId(index)), "landmass " + index + ", killed in " + target);
					}
				}
				seen.merge(step, expected + (adopt ? "/adopt" : "/commit"), (a, b) -> a.contains(b) ? a : a + " " + b);
				Set<String> adopted = finishAndCompare(root, COUNT, adopt, expected == State.ORPHANED ? Set.of(id) : Set.of(), tally);
				// An orphan can be adopted once its vectors have their name; before that only the same computation completes it.
				boolean adoptable = expected == State.ORPHANED && step.compareTo(Step.VECTORS_MOVED) >= 0;
				assertEquals(adopt && adoptable ? Set.of(id) : Set.of(), adopted, "killed at " + step + ", restarted to " + (adopt ? "adopt" : "commit"));
			}
		}
		assertEquals(Step.values().length * SEEDS, kills);
		assertTrue(tally[0] > 0 && tally[1] > 0 && (SEEDS < 3 || (tally[2] > 0 && tally[3] > 0)), "the kills left no temporary file or no orphan to deal with");
		System.out.printf("[kill] %d writers killed, %d at each of %d steps: %d temporary files left and reported, %d orphans found, %d adopted, %d committed again from "
			+ "their own files; every finished store equals the reference. In-flight landmass after the kill: %s%n", kills, SEEDS, Step.values().length, tally[0], tally[1],
			tally[2], tally[3], seen);
	}

	@Test
	void aWriterKilledAtRandomMomentsNeverLeavesADamagedLandmass() throws Exception {
		int[] tally = new int[4];
		int kills = 0, finishedFirst = 0, midway = 0;
		for (int seed = 0; seed < MOMENTS; seed++) {
			SplittableRandom random = new SplittableRandom(77_000 + seed);
			Path root = newWorld();
			// Up to three writers are killed one after the other in the same world, then one finishes.
			for (int round = 0; round < 3; round++) {
				Writer writer = new Writer(root, MOMENT_COUNT, random.nextBoolean());
				assertEquals("READY", writer.until("READY"), String.join("\n", writer.lines));
				TimeUnit.MILLISECONDS.sleep(random.nextInt(4, 260));
				boolean alive = writer.process.isAlive();
				writer.kill();
				kills++;
				if (!alive || writer.lines.contains("DONE")) {
					finishedFirst++;
				}
				Map<String, State> states = restart(root, MOMENT_COUNT, writer.reported("COMMITTED"), tally);
				long committed = states.values().stream().filter(state -> state == State.COMMITTED).count();
				if (committed > 0 && committed < MOMENT_COUNT) {
					midway++;
				}
			}
			boolean adopt = random.nextBoolean();
			Set<String> orphans = new HashSet<>();
			restart(root, MOMENT_COUNT, Set.of(), new int[4]).forEach((id, state) -> {
				if (state == State.ORPHANED) {
					orphans.add(id);
				}
			});
			finishAndCompare(root, MOMENT_COUNT, adopt, orphans, tally);
		}
		assertTrue(midway > 0, "no writer was killed with a part of its landmasses committed; the moments do not fall into the writing");
		System.out.printf("[kill] %d writers killed at random moments in %d worlds (%d had finished, %d were stopped with part of the landmasses committed): %d temporary "
			+ "files left and reported, %d orphans found, %d adopted, %d committed again from their own files; every finished store equals the reference%n", kills, MOMENTS,
			finishedFirst, midway, tally[0], tally[1], tally[2], tally[3]);
	}

	@Test
	void theProtocolLeavesOutTheLoggingFrameworksOwnLines() {
		assertEquals(List.of("READY", "COMMITTED x raster-written", "DONE"), protocol(List.of("READY",
			"2026-11-18 ERROR StatusConsoleListener Unable to delete file logs/latest.log", "COMMITTED x raster-written", "DONE")));
	}

	@Test
	void aWriterThatIsNotKilledCommitsAndEnds() throws Exception {
		Path root = newWorld();
		Writer writer = new Writer(root, 1, false);
		writer.finish();
		assertArrayEquals(new String[] { "READY", "COMMITTED " + StoreLandmasses.domainId(0) + " raster-written", "DONE" }, writer.protocol().toArray(String[]::new),
			String.join("\n", writer.lines));
	}
}
