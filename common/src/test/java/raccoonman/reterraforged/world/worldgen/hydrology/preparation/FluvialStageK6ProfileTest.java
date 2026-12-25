package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FluvialStageK6ProfileTest {
	private static boolean initialized;

	static final class InitializationProbe {
		static { initialized = true; }
	}

	@Test
	void recordsRawClassResourceHashWithoutInitializingTheClass() throws Exception {
		assertFalse(initialized);
		String name = InitializationProbe.class.getName();
		var entry = FluvialStageK6Profile.describeClass(name, getClass().getClassLoader());
		assertFalse(initialized, "Class.forName must not request initialization");
		assertTrue(entry.get("present").getAsBoolean());
		try (var stream = InitializationProbe.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
			byte[] bytes = stream.readAllBytes();
			assertEquals(bytes.length, entry.get("bytes").getAsInt());
			assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), entry.get("sha256").getAsString());
		}
	}

	@Test
	void onlyMissingCacheIsOptional() throws Exception {
		var loader = new ClassLoader(getClass().getClassLoader()) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (name.equals(FluvialStageK6Profile.CACHE_CLASS)) throw new ClassNotFoundException(name);
				return super.loadClass(name, resolve);
			}
		};
		var entry = FluvialStageK6Profile.describeClass(FluvialStageK6Profile.CACHE_CLASS, loader);
		assertTrue(entry.get("optional").getAsBoolean());
		assertFalse(entry.get("present").getAsBoolean());
		assertTrue(entry.get("sha256").isJsonNull());
		assertThrows(ClassNotFoundException.class, () -> FluvialStageK6Profile.describeClass("missing.required.K6Fixture", loader));
	}

	@Test
	void brokenCacheDependencyIsNotReportedAsOptionalAbsence() {
		var loader = new ClassLoader(getClass().getClassLoader()) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (name.equals(FluvialStageK6Profile.CACHE_CLASS)) throw new NoClassDefFoundError("broken dependency");
				return super.loadClass(name, resolve);
			}
		};
		assertThrows(NoClassDefFoundError.class, () -> FluvialStageK6Profile.describeClass(FluvialStageK6Profile.CACHE_CLASS, loader));
	}

	@Test
	void sidecarIsFreshAndLeavesTheProfilerDirectoryUncreated(@TempDir Path parent) throws Exception {
		Path output = parent.resolve("cohort");
		var record = new JsonObject();
		record.addProperty("marker", "original");
		Path sidecar = FluvialStageK6Profile.writeFreshSidecar(output, record);
		assertEquals(parent.resolve("cohort.classes.json"), sidecar);
		assertFalse(Files.exists(output));
		String original = Files.readString(sidecar);
		assertThrows(FileAlreadyExistsException.class, () -> FluvialStageK6Profile.writeFreshSidecar(output, new JsonObject()));
		assertEquals(original, Files.readString(sidecar));
		Path existing = Files.createDirectory(parent.resolve("existing"));
		assertThrows(IOException.class, () -> FluvialStageK6Profile.writeFreshSidecar(existing, new JsonObject()));
		assertFalse(Files.exists(parent.resolve("existing.classes.json")));
	}
}
