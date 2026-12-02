package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The files a REALISTIC datapack carries under data/reterraforged/fluvial_bundle/. The publication lets the bundle write them into
 * the datapack directory and then checks the finished zip through {@link #verify}; their formats are the bundle's business.
 */
public interface FluvialBundle {
	String DIRECTORY = "data/reterraforged/fluvial_bundle/";

	List<File> files();

	/** Writes the bundle under {@link #DIRECTORY} of the datapack root. The default copies {@link #files()}. */
	default void export(Path datapackRoot) throws IOException {
		Set<String> written = new HashSet<>();
		for (File file : this.files()) {
			String name = DIRECTORY + checkedPath(file.relativePath());
			if (!written.add(name)) {
				throw new IOException("The fluvial bundle lists " + file.relativePath() + " twice");
			}
			Path target = datapackRoot.resolve(name);
			Files.createDirectories(target.getParent());
			try (InputStream input = file.source().open()) {
				Files.copy(input, target);
			}
		}
	}

	/** Checks the staged zip before it is installed; throws to stop the publication. The default checks nothing beyond the file set. */
	default void verify(Path zip) throws IOException {
	}

	// Relative, forward slashes, no empty, "." or ".." segment: a bundle file can only land inside the bundle directory.
	static String checkedPath(String relativePath) throws IOException {
		if (relativePath.isEmpty() || relativePath.startsWith("/") || relativePath.endsWith("/") || relativePath.indexOf('\\') >= 0 || relativePath.indexOf(':') >= 0) {
			throw new IOException("Invalid fluvial bundle path: " + relativePath);
		}
		for (String segment : relativePath.split("/", -1)) {
			if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
				throw new IOException("Invalid fluvial bundle path: " + relativePath);
			}
		}
		return relativePath;
	}

	record File(String relativePath, Source source) {
		public File {
			if (relativePath == null || source == null) {
				throw new IllegalArgumentException("A bundle file needs a path and a source");
			}
		}

		public static File ofBytes(String relativePath, byte[] bytes) {
			byte[] copy = bytes.clone();
			return new File(relativePath, () -> new java.io.ByteArrayInputStream(copy));
		}

		public static File ofPath(String relativePath, Path path) {
			return new File(relativePath, () -> Files.newInputStream(path));
		}
	}

	interface Source {
		InputStream open() throws IOException;
	}
}
