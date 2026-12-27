package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An in-memory preset folder whose write or move step can be made to fail. */
final class FakePresetStorage implements PresetFiles.Storage {
	final Map<Path, byte[]> files = new LinkedHashMap<>();
	final List<String> operations = new ArrayList<>();
	boolean failWrite;
	boolean failReplace;
	boolean readOnly;

	@Override
	public void write(Path path, byte[] bytes) throws IOException {
		this.operations.add("write " + path.getFileName());
		if (this.files.containsKey(path)) {
			throw new FileAlreadyExistsException(path.toString());
		}
		if (this.failWrite) {
			// A disk that fills up part way leaves a partial file behind.
			this.files.put(path, new byte[] { bytes[0] });
			throw new IOException("There is not enough space on the disk");
		}
		this.files.put(path, bytes.clone());
	}

	@Override
	public void replace(Path source, Path target) throws IOException {
		this.operations.add("replace " + source.getFileName() + " -> " + target.getFileName());
		this.move(source, target);
	}

	@Override
	public void moveNew(Path source, Path target) throws IOException {
		this.operations.add("move " + source.getFileName() + " -> " + target.getFileName());
		if (this.files.containsKey(target)) {
			throw new FileAlreadyExistsException(target.toString());
		}
		this.move(source, target);
	}

	private void move(Path source, Path target) throws IOException {
		if (this.failReplace) {
			throw new IOException("The process cannot access the file because it is being used by another process");
		}
		if (this.readOnly) {
			// What Windows reports for a read-only preset file: only its path.
			throw new AccessDeniedException(target.toString());
		}
		byte[] bytes = this.files.remove(source);
		if (bytes == null) {
			throw new NoSuchFileException(source.toString());
		}
		this.files.put(target, bytes);
	}

	@Override
	public void deleteIfExists(Path path) {
		this.operations.add("delete " + path.getFileName());
		this.files.remove(path);
	}

	void put(Path path, String text) {
		this.files.put(path, text.getBytes(StandardCharsets.UTF_8));
	}

	String text(Path path) {
		byte[] bytes = this.files.get(path);
		return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
	}
}
