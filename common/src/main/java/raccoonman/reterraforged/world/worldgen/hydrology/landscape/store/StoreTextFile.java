package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

/**
 * The format of the store's small mutable files: UTF-8 lines, the first {@code <kind> <version>}, then {@code key=value} lines in
 * the writer's order (a key may repeat), the last {@code sha256=<hex>} over every byte before it. A new field is a new key; a
 * reader keeps the lines it does not know and writes them back, so an older build does not lose a newer build's fields. The file is
 * replaced as a whole: written to a temporary file, forced, moved atomically onto its name.
 * <p>
 * These files hold preferences and requests, never the landscape: one that is missing or damaged is reported and read as empty.
 */
final class StoreTextFile {
	static final int MAXIMUM_BYTES = 1024 * 1024;
	private static final String CHECKSUM = "sha256=";

	record Line(String key, String value) {
		Line {
			if (!key.matches("[A-Za-z][A-Za-z0-9_.]*") || key.equals("sha256") || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
				throw new IllegalArgumentException("Not a settings line: " + key);
			}
		}
	}

	/** @param version the version in the first line, which may be newer than the reader's */
	record Content(int version, List<Line> lines) {
	}

	private StoreTextFile() {
	}

	/** The file's content; null when it is missing (silently) or damaged (with a warning). */
	static @Nullable Content read(Path file, String kind, Consumer<String> warn) {
		byte[] bytes;
		try {
			if (!Files.exists(file)) {
				return null;
			}
			if (Files.size(file) > MAXIMUM_BYTES) {
				throw new IOException("it is " + Files.size(file) + " bytes long");
			}
			bytes = Files.readAllBytes(file);
			String text = new String(bytes, StandardCharsets.UTF_8);
			int last = text.lastIndexOf('\n', text.length() - 2);
			String trailer = text.substring(last + 1);
			if (!text.endsWith("\n") || last < 0 || !trailer.startsWith(CHECKSUM)) {
				throw new IOException("its checksum line is missing");
			}
			byte[] body = text.substring(0, last + 1).getBytes(StandardCharsets.UTF_8);
			if (!ArtifactFingerprint.hash(body).value().equals(trailer.substring(CHECKSUM.length(), trailer.length() - 1))) {
				throw new IOException("its checksum does not match");
			}
			String[] rows = text.substring(0, last).split("\n", -1);
			String[] head = rows[0].split(" ");
			if (head.length != 2 || !head[0].equals(kind)) {
				throw new IOException("it is not a " + kind + " file");
			}
			List<Line> lines = new ArrayList<>();
			for (int row = 1; row < rows.length; row++) {
				int equals = rows[row].indexOf('=');
				if (equals < 1) {
					throw new IOException("line " + (row + 1) + " is not key=value");
				}
				lines.add(new Line(rows[row].substring(0, equals), rows[row].substring(equals + 1)));
			}
			return new Content(Integer.parseInt(head[1]), List.copyOf(lines));
		} catch (IOException | RuntimeException failure) {
			warn.accept("The REALISTIC " + kind + " file " + file + " cannot be used (" + failure.getMessage() + "); the defaults apply until it is saved again");
			return null;
		}
	}

	static void write(Path file, String kind, int version, List<Line> lines) throws IOException {
		StringBuilder text = new StringBuilder(kind).append(' ').append(version).append('\n');
		for (Line line : lines) {
			text.append(line.key()).append('=').append(line.value()).append('\n');
		}
		byte[] body = text.toString().getBytes(StandardCharsets.UTF_8);
		byte[] all = (text + CHECKSUM + ArtifactFingerprint.hash(body).value() + "\n").getBytes(StandardCharsets.UTF_8);
		Path directory = file.toAbsolutePath().getParent();
		Path temporary = StoreFiles.stage(directory, file.getFileName().toString(), all, null);
		try {
			StoreFiles.move(temporary, file);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		StoreFiles.force(file);
	}
}
