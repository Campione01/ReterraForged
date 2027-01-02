package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;

/**
 * Done of every preset (PIPELINE-SPEC 5.2): EXPORTING -> APPLYING -> SUCCEEDED / FAILED on DatapackPublicationTransaction.
 * The preset datapack, with REALISTIC the result's bundle too, is written to a fresh staged zip off the client thread, checked, installed
 * with a backup, selected (a reload is forced when the pack id was already selected) and applied; the backup is dropped only after the
 * real datapack reload succeeded, and any failure restores the previous zip and pack selection and keeps the editor open.
 */
final class RealisticPublication {
	static final String PACK_FILE = "reterraforged-preset.zip";
	static final String PACK_ID = "file/" + PACK_FILE;
	static final String BUNDLE_DIRECTORY = FluvialBundle.DIRECTORY;

	private final DatapackPublicationTransaction transaction;
	private final Executor background;
	private final Executor client;

	RealisticPublication(Executor background, Executor client) {
		this(background, client, new DatapackPublicationTransaction());
	}

	RealisticPublication(Executor background, Executor client, DatapackPublicationTransaction transaction) {
		this.transaction = transaction;
		this.background = background;
		this.client = client;
	}

	DatapackPublicationTransaction transaction() {
		return this.transaction;
	}

	boolean busy() {
		return this.transaction.busy();
	}

	/** D1, on the client thread. Without a current READY result nothing is written and the editor stays open with the reason. */
	void publish(Host host, @Nullable FluvialResult result, long seed) {
		if (this.transaction.busy()) {
			return;
		}
		long preparedSeed = result == null ? seed : result.identity().seed();
		if (!this.transaction.begin(result != null && preparedSeed == seed)) {
			host.showFailure(this.transaction.error(), true);
			return;
		}
		this.write(host, result, preparedSeed);
	}

	/**
	 * Done of a preset without computed rivers, on the client thread.
	 *
	 * @param seed what the seed box gets once the datapack is loaded; null leaves it as it is
	 */
	void publishPreset(Host host, @Nullable Long seed) {
		if (this.transaction.begin(true)) this.write(host, null, seed);
	}

	private void write(Host host, @Nullable FluvialResult result, @Nullable Long seed) {
		Path output;
		List<String> previousSelection;
		FluvialBundle bundle;
		try {
			output = host.datapackDirectory().resolve(PACK_FILE);
			previousSelection = List.copyOf(host.packs().selected());
			bundle = result == null ? null : result.bundle();
		} catch (Throwable failure) {
			this.transaction.fail(messageOf(failure));
			RTFCommon.LOGGER.error("Could not start the publication of the preset's datapack", failure);
			host.showFailure(this.transaction.error(), false);
			return;
		}
		Path staged = DatapackZipPublication.stagedPath(output);
		this.background.execute(() -> {
			try {
				writeZip(host, bundle, staged);
				this.client.execute(() -> this.install(host, output, staged, previousSelection, seed));
			} catch (Throwable failure) {
				DatapackZipPublication.deleteIfExists(staged);
				this.client.execute(() -> {
					this.transaction.exportFailed(unwrap(failure));
					RTFCommon.LOGGER.error("Failed to export the preset's datapack", failure);
					host.showFailure(this.transaction.error(), false);
				});
			}
		});
	}

	// D2-D5: preset datapack and bundle, if any, into a temporary directory, then a fresh zip, then the file set and the bundle's own check.
	static void writeZip(Host host, @Nullable FluvialBundle bundle, Path staged) throws IOException {
		Path temporary = Files.createTempDirectory("rtf-realistic-datapack-");
		try {
			Path content = temporary.resolve("output");
			host.writePresetDatapack(content);
			if (bundle != null) exportBundle(bundle, content);
			Set<String> expected = filesUnder(content);
			Files.deleteIfExists(staged);
			zip(content, staged);
			verify(staged, expected);
			if (bundle != null) bundle.verify(staged);
		} catch (IOException | RuntimeException failure) {
			DatapackZipPublication.deleteIfExists(staged);
			throw failure;
		} finally {
			deleteTree(temporary);
		}
	}

	private static void exportBundle(FluvialBundle bundle, Path content) throws IOException {
		Set<String> preset = filesUnder(content);
		if (preset.stream().anyMatch((name) -> name.startsWith(BUNDLE_DIRECTORY))) {
			throw new IOException("The preset datapack already holds fluvial bundle files");
		}
		Map<String, Long> presetSums = checksums(content, preset);
		bundle.export(content);
		if (!checksums(content, preset).equals(presetSums)) {
			throw new IOException("The fluvial bundle changed a file of the preset datapack");
		}
		Set<String> written = filesUnder(content);
		for (String name : written) {
			if (!preset.contains(name) && !name.startsWith(BUNDLE_DIRECTORY)) {
				throw new IOException("The fluvial bundle wrote " + name + " outside its directory");
			}
		}
		if (written.size() == preset.size()) {
			throw new IOException("The fluvial bundle wrote no file");
		}
	}

	// D6, on the client thread.
	private void install(Host host, Path output, Path staged, List<String> previousSelection, @Nullable Long seed) {
		DatapackZipPublication.Installation installation = null;
		try {
			installation = DatapackZipPublication.install(staged, output);
			PackSelection packs = host.packs();
			packs.reload();
			boolean added = packs.add(PACK_ID);
			if (!added && !packs.selected().contains(PACK_ID)) {
				this.transaction.packSelectionRejected(PACK_ID);
				throw new IOException(this.transaction.error());
			}
			this.transaction.applying();
			DatapackZipPublication.Installation installed = installation;
			// An unchanged pack set would not reload at all, so a pack that was already selected is reloaded explicitly.
			host.apply(!added, (failure) -> this.completed(host, installed, previousSelection, seed, failure));
		} catch (Throwable failure) {
			Throwable rollbackFailure = rollback(installation, host.packs(), previousSelection);
			if (rollbackFailure != null) {
				failure.addSuppressed(rollbackFailure);
			}
			if (this.transaction.state() != DatapackPublicationTransaction.State.FAILED) {
				this.transaction.fail(messageOf(unwrap(failure)));
			}
			RTFCommon.LOGGER.error("Failed to install the preset's datapack", failure);
			host.showFailure(this.transaction.error(), false);
		} finally {
			DatapackZipPublication.deleteIfExists(staged);
		}
	}

	// D7 and D8, on the client thread, after the real datapack reload.
	private void completed(Host host, DatapackZipPublication.Installation installation, List<String> previousSelection, @Nullable Long seed, @Nullable Throwable failure) {
		if (this.transaction.state() != DatapackPublicationTransaction.State.APPLYING) {
			return;
		}
		if (failure != null) {
			this.transaction.completeApplication(unwrap(failure));
			Throwable rollbackFailure = rollback(installation, host.packs(), previousSelection);
			if (rollbackFailure != null) {
				failure.addSuppressed(rollbackFailure);
			}
			RTFCommon.LOGGER.error("Failed to apply the preset's datapack", failure);
			host.showFailure(this.transaction.error(), false);
			return;
		}
		// Create World has the new pack, so nothing leads back from here.
		DatapackZipPublication.commit(installation);
		this.transaction.completeApplication(null);
		if (seed != null) host.writeSeed(seed);
		host.close();
	}

	@Nullable
	private static Throwable rollback(@Nullable DatapackZipPublication.Installation installation, PackSelection packs, Collection<String> previousSelection) {
		Throwable failure = null;
		if (installation != null) {
			try {
				DatapackZipPublication.rollback(installation);
			} catch (Throwable rollbackFailure) {
				failure = rollbackFailure;
			}
		}
		try {
			packs.reload();
			packs.select(previousSelection);
		} catch (Throwable selectionFailure) {
			if (failure == null) {
				failure = selectionFailure;
			} else {
				failure.addSuppressed(selectionFailure);
			}
		}
		return failure;
	}

	static String checkedPath(String relativePath) throws IOException {
		return FluvialBundle.checkedPath(relativePath);
	}

	private static void zip(Path content, Path zip) throws IOException {
		List<Path> files = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(content)) {
			walk.filter(Files::isRegularFile).sorted(Comparator.comparing((Path path) -> content.relativize(path).toString().replace('\\', '/'))).forEach(files::add);
		}
		try (OutputStream stream = Files.newOutputStream(zip); ZipOutputStream out = new ZipOutputStream(stream)) {
			for (Path file : files) {
				out.putNextEntry(new ZipEntry(content.relativize(file).toString().replace('\\', '/')));
				Files.copy(file, out);
				out.closeEntry();
			}
		}
	}

	// The zip holds exactly the files written: the preset datapack and the bundle, nothing else.
	private static void verify(Path zip, Set<String> expected) throws IOException {
		Set<String> names = new TreeSet<>();
		try (ZipFile file = new ZipFile(zip.toFile())) {
			file.stream().forEach((entry) -> names.add(entry.getName()));
		}
		if (!names.contains("pack.mcmeta")) {
			throw new IOException("The preset's datapack has no pack.mcmeta");
		}
		if (!names.equals(expected)) {
			throw new IOException("The preset's datapack holds " + names + " instead of " + expected);
		}
	}

	private static Map<String, Long> checksums(Path root, Set<String> names) throws IOException {
		Map<String, Long> sums = new HashMap<>();
		for (String name : names) {
			Path file = root.resolve(name);
			if (Files.isRegularFile(file)) {
				CRC32 crc = new CRC32();
				crc.update(Files.readAllBytes(file));
				sums.put(name, crc.getValue());
			}
		}
		return sums;
	}

	private static Set<String> filesUnder(Path root) throws IOException {
		Set<String> names = new TreeSet<>();
		if (!Files.exists(root)) {
			return names;
		}
		try (Stream<Path> walk = Files.walk(root)) {
			walk.filter(Files::isRegularFile).forEach((path) -> names.add(root.relativize(path).toString().replace('\\', '/')));
		}
		return names;
	}

	private static void deleteTree(Path root) {
		try (Stream<Path> walk = Files.walk(root)) {
			for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(path);
			}
		} catch (IOException failure) {
			RTFCommon.LOGGER.warn("Failed to delete temporary datapack directory {}", root, failure);
		}
	}

	private static Throwable unwrap(Throwable failure) {
		Throwable cause = failure;
		while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
			cause = cause.getCause();
		}
		return cause;
	}

	private static String messageOf(Throwable failure) {
		return failure.getMessage() == null || failure.getMessage().isBlank() ? failure.toString() : failure.getMessage();
	}

	/** What the publication needs from the create-world screen and the game. */
	interface Host {
		/** The create-world screen's temporary datapack directory. */
		Path datapackDirectory() throws IOException;

		PackSelection packs();

		/** Writes the frozen preset as a datapack into the directory (off the client thread). */
		void writePresetDatapack(Path directory) throws IOException;

		/** Applies the selected packs; {@code completion} runs once on the client thread, with null when the real reload succeeded. */
		void apply(boolean forceReload, Consumer<Throwable> completion);

		/** Writes the seed of the editor, with REALISTIC the one the result was computed for, into the create-world seed box. */
		void writeSeed(long seed);

		/** Shows the editor again with the failure; {@code notReady} when Done found no current result. */
		void showFailure(String message, boolean notReady);

		/** Closes the editor after a successful publication. */
		void close();
	}

	interface PackSelection {
		void reload();

		Collection<String> selected();

		boolean add(String id);

		void select(Collection<String> ids);
	}
}
