package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import com.google.gson.JsonElement;
import com.google.gson.stream.JsonWriter;

import net.minecraft.network.chat.Component;
import net.minecraft.util.GsonHelper;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/**
 * The user preset folder. A save writes the whole file into a temporary file next to it and then replaces the preset's old file in
 * one step, so a failed write leaves the old file as it was.
 */
final class PresetFiles {
	static final String SUFFIX = ".json";
	static final int MAX_NAME_LENGTH = 64;
	private static final String TEMPORARY_SUFFIX = ".tmp";
	// With the full-width brackets of the shipped presets' Chinese names, which their copies keep.
	private static final Pattern VALID_NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N}\\-_ ()\uFF08\uFF09]+");
	private static final Pattern RESERVED_NAME = Pattern.compile("(?i)CON|PRN|AUX|NUL|(COM|LPT)[0-9]");

	private final Supplier<Path> directory;
	private final Storage storage;

	PresetFiles(Supplier<Path> directory, Storage storage) {
		this.directory = directory;
		this.storage = storage;
	}

	/**
	 * Writes {@code preset} to the entry's file and makes it the entry's saved copy. An entry that has no file in this folder gets one
	 * under its name, or under the next free name, which the entry then shows; no other preset is replaced. Built-in presets have no file.
	 */
	void save(PresetEntry entry, Preset preset) throws IOException {
		if (entry.isBuiltin()) {
			throw new IOException("Built-in presets cannot be saved");
		}
		JsonElement form = PresetEntry.encode(preset);
		Path directory = this.directory.get();
		Path own = entry.file();
		String name = entry.getName().getString();
		if (own != null && directory.equals(own.getParent())) {
			write(this.storage, own, text(form), (temporary) -> this.storage.replace(temporary, own));
			entry.setFile(own, FileTime.from(Instant.now()));
		} else {
			String[] free = { name };
			write(this.storage, file(directory, name), text(form), (temporary) -> free[0] = this.moveToFreeName(temporary, directory, name));
			entry.setFile(file(directory, free[0]), FileTime.from(Instant.now()));
			if (!free[0].equals(name)) entry.setName(Component.literal(free[0]));
		}
		entry.markSaved(form);
	}

	/** The name the file has got: {@code name}, or the first after it that the file system had no file for. */
	private String moveToFreeName(Path temporary, Path directory, String name) throws IOException {
		Set<String> taken = new HashSet<>();
		String free = name;
		while (true) {
			try {
				this.storage.moveNew(temporary, file(directory, free));
				return free;
			} catch (FileAlreadyExistsException occupied) {
				taken.add(free);
				free = PresetListPage.freeName(name, taken::contains);
			}
		}
	}

	private static Path file(Path directory, String name) {
		return directory.resolve(name + SUFFIX);
	}

	/** Whether a player may give a preset this name: letters and digits of any script, spaces, hyphens, underscores and round brackets. */
	static boolean isValidName(String name) {
		return name.length() <= MAX_NAME_LENGTH && !name.isBlank() && VALID_NAME.matcher(name).matches() && !RESERVED_NAME.matcher(name.strip()).matches();
	}

	/** Gives the preset and its file another name, in the folder it lies in. Another preset is never replaced. */
	static void rename(PresetEntry entry, String name) throws IOException {
		Path source = entry.file();
		if (entry.isBuiltin() || source == null) {
			throw new IOException("Only a saved preset can be renamed");
		}
		if (!isValidName(name)) {
			throw new IOException("Not a name for a preset: " + name);
		}
		Path target = source.resolveSibling(name + SUFFIX);
		if (source.toString().equals(target.toString())) return;
		if (Files.exists(target) && Files.isSameFile(source, target)) {
			// The same name in other capitals. Java leaves a file alone that is moved to itself, unless in one step.
			Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
		} else {
			Files.move(source, target);
		}
		entry.setFile(target, entry.lastModified());
		entry.setName(Component.literal(name));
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

	private static void write(Storage storage, Path target, String text, Placement placement) throws IOException {
		Path temporary = temporaryPath(target);
		try {
			storage.write(temporary, text.getBytes(StandardCharsets.UTF_8));
			placement.place(temporary);
		} catch (IOException | RuntimeException failure) {
			try {
				storage.deleteIfExists(temporary);
			} catch (IOException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}

	private interface Placement {
		void place(Path temporary) throws IOException;
	}

	static Path temporaryPath(Path target) {
		return target.resolveSibling("." + target.getFileName() + "." + UUID.randomUUID() + TEMPORARY_SUFFIX);
	}

	/** A save that never finished can leave its temporary file behind; the preset list skips it. */
	static boolean isTemporary(Path path) {
		String name = path.getFileName().toString();
		return name.startsWith(".") && name.endsWith(TEMPORARY_SUFFIX);
	}

	/**
	 * Moves {@code source} over {@code target} in one step. A file system that cannot do that fails the save instead of moving in
	 * two steps, which could leave the preset half replaced; the old file stays as it was.
	 */
	static void replaceAtomically(Path source, Path target, Mover mover) throws IOException {
		try {
			mover.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException unsupported) {
			throw new IOException("Cannot replace " + target.getFileName() + " in one step here; the saved preset is unchanged", unsupported);
		}
	}

	interface Mover {
		void move(Path source, Path target, CopyOption... options) throws IOException;
	}

	interface Storage {
		/** Creates the file with these bytes; the file must not exist yet. */
		void write(Path path, byte[] bytes) throws IOException;

		/** Moves {@code source} over {@code target} in one step, or fails and leaves {@code target} as it was. */
		void replace(Path source, Path target) throws IOException;

		/** Moves {@code source} to {@code target}, or fails with {@link FileAlreadyExistsException} and leaves both when there is a file. */
		void moveNew(Path source, Path target) throws IOException;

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
			replaceAtomically(source, target, Files::move);
		}

		@Override
		public void moveNew(Path source, Path target) throws IOException {
			Files.move(source, target);
		}

		@Override
		public void deleteIfExists(Path path) throws IOException {
			Files.deleteIfExists(path);
		}
	};
}
