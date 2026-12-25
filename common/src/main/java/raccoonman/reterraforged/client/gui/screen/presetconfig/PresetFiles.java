package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.function.Supplier;

import com.google.gson.JsonElement;
import com.google.gson.stream.JsonWriter;

import net.minecraft.util.GsonHelper;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/**
 * The user preset folder. A save writes the whole file into a temporary file next to it and then replaces the old file in one
 * step, so a failed write leaves the old file as it was.
 */
final class PresetFiles {
	private static final String TEMPORARY_SUFFIX = ".tmp";

	private final Supplier<Path> directory;
	private final Storage storage;

	PresetFiles(Supplier<Path> directory, Storage storage) {
		this.directory = directory;
		this.storage = storage;
	}

	Path path(PresetEntry entry) {
		return this.directory.get().resolve(entry.getName().getString() + ".json");
	}

	/** Writes {@code preset} under the entry's name and makes it the entry's saved copy. Built-in presets have no file. */
	void save(PresetEntry entry, Preset preset) throws IOException {
		if (entry.isBuiltin()) {
			throw new IOException("Built-in presets cannot be saved");
		}
		JsonElement form = PresetEntry.encode(preset);
		// A loaded file may have a mixed-case extension. Never redirect edits to a different file.
		Path target = entry.sourcePath() == null ? this.path(entry) : entry.sourcePath();
		write(this.storage, target, text(form));
		entry.setSourcePath(target);
		entry.markSaved(form);
	}

	static String text(JsonElement form) throws IOException {
		StringWriter out = new StringWriter();
		try (JsonWriter writer = new JsonWriter(out)) {
			writer.setSerializeNulls(false);
			writer.setIndent("  ");
			GsonHelper.writeValue(writer, form, null);
		}
		return out.toString();
	}

	static void write(Storage storage, Path target, String text) throws IOException {
		Path temporary = temporaryPath(target);
		try {
			storage.write(temporary, text.getBytes(StandardCharsets.UTF_8));
			storage.replace(temporary, target);
		} catch (IOException | RuntimeException failure) {
			try {
				storage.deleteIfExists(temporary);
			} catch (IOException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}

	static Path temporaryPath(Path target) {
		return target.resolveSibling("." + target.getFileName() + "." + UUID.randomUUID() + TEMPORARY_SUFFIX);
	}

	static boolean validName(String name) {
		return !name.isBlank() && name.length() <= 64 && name.matches("[\\p{L}\\p{N}\\-_ ()]+")
			&& !name.strip().matches("(?i)CON|PRN|AUX|NUL|(?:COM|LPT)[1-9]");
	}

	/** Renames an existing user preset without replacing another preset file. */
	void rename(PresetEntry entry, String name) throws IOException {
		if (entry.isBuiltin()) {
			throw new IOException("Built-in presets cannot be renamed");
		}
		if (!validName(name)) throw new IOException("Invalid preset name: " + name);
		Path source = entry.getPath();
		Path target = source.resolveSibling(name + ".json");
		if (source.equals(target)) return;
		Files.move(source, target);
	}

	/** A save that never finished can leave its temporary file behind; the preset list skips it. */
	static boolean isTemporary(Path path) {
		String name = path.getFileName().toString();
		return name.startsWith(".") && name.endsWith(TEMPORARY_SUFFIX);
	}

	interface Storage {
		/** Creates the file with these bytes; the file must not exist yet. */
		void write(Path path, byte[] bytes) throws IOException;

		/** Moves {@code source} over {@code target}, atomically when the file system can. */
		void replace(Path source, Path target) throws IOException;

		void deleteIfExists(Path path) throws IOException;
	}

	static final Storage DISK = new Storage() {
		@Override
		public void write(Path path, byte[] bytes) throws IOException {
			try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
				ByteBuffer buffer = ByteBuffer.wrap(bytes);
				while (buffer.hasRemaining()) {
					channel.write(buffer);
				}
				// On disk before the replace, so a crash cannot leave the new name on an empty file.
				channel.force(true);
			}
		}

		@Override
		public void replace(Path source, Path target) throws IOException {
			try {
				Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException unsupported) {
				RTFCommon.LOGGER.warn("Atomic replace is not supported for {}; replacing it in place", target);
				Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
			}
		}

		@Override
		public void deleteIfExists(Path path) throws IOException {
			Files.deleteIfExists(path);
		}
	};
}
