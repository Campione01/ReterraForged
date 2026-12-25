package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;

class DedicatedHydrologyWarningTest {
	private static final String MESSAGE = "This world has saved REALISTIC hydrology, but the server's current preset is not REALISTIC, so newly "
		+ "generated terrain will not use it. To use it again, switch the world back to the REALISTIC preset it was created with, then "
		+ "restart the server.";
	private static final LogLine WARNING = new LogLine(Level.WARN, MESSAGE);
	private static final Component LINE = Component.translatableWithFallback("reterraforged.server.hydrology.inactiveStore", MESSAGE);

	// The chat line goes out by key, so an operator sees it in the client's language; a client without RTF shows the English fallback.
	// The log stays English.
	@Test
	void theOperatorsLineIsTranslatedWithAnEnglishFallback() throws IOException {
		TranslatableContents contents = assertInstanceOf(TranslatableContents.class, DedicatedHydrologyWarning.chatLine().getContents());
		assertEquals("reterraforged.server.hydrology.inactiveStore", contents.getKey());
		assertEquals(MESSAGE, contents.getFallback(), "clients without RTF read the English line");
		assertEquals(0, contents.getArgs().length);
		assertEquals(MESSAGE, lang("en_us").get(contents.getKey()).getAsString(), "the English file says what the fallback says");
		assertEquals("此世界保存了真实水文数据，但服务器当前的预设不是真实水文，新生成的地形不会使用这些数据。若要恢复，请把世界改回创建时使用的真实水文预设，然后重启服务器。",
			lang("zh_cn").get(contents.getKey()).getAsString());
	}

	private static JsonObject lang(String code) throws IOException {
		try (var in = DedicatedHydrologyWarningTest.class.getResourceAsStream("/assets/reterraforged/lang/" + code + ".json")) {
			assertNotNull(in, code);
			return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}

	@Test
	void flatStartupWarnsOnceAtWarnAndLeavesSavedStoreUntouched(@TempDir Path worldRoot) throws IOException {
		createSealedStore(worldRoot);
		var before = tree(worldRoot);
		withCapturedLogs(logs -> {
			assertNotNull(DedicatedHydrologyWarning.start(worldRoot, HydrologyMode.FLAT));
			assertEquals(List.of(WARNING), logs);
		});
		assertEquals(before, tree(worldRoot));
	}

	@Test
	void unmarkedRouterRemindsEachOperatorOncePerStartup(@TempDir Path worldRoot) throws IOException {
		createSealedStore(worldRoot);
		var before = tree(worldRoot);
		var firstPlayer = new UUID(0, 1);
		var secondPlayer = new UUID(0, 2);
		var firstMessages = new ArrayList<Component>();
		var secondMessages = new ArrayList<Component>();
		withCapturedLogs(logs -> {
			var warning = DedicatedHydrologyWarning.start(worldRoot, null);
			assertNotNull(warning);
			assertEquals(List.of(WARNING), logs);

			warning.joined(firstPlayer, false, firstMessages::add);
			assertTrue(firstMessages.isEmpty());
			warning.joined(firstPlayer, true, firstMessages::add);
			warning.joined(firstPlayer, true, firstMessages::add);
			warning.joined(secondPlayer, true, secondMessages::add);
			assertEquals(List.of(LINE), firstMessages);
			assertEquals(List.of(LINE), secondMessages);
			assertEquals(List.of(WARNING), logs);

			var restarted = DedicatedHydrologyWarning.start(worldRoot, null);
			assertNotNull(restarted);
			restarted.joined(firstPlayer, true, firstMessages::add);
			assertEquals(List.of(LINE, LINE), firstMessages);
			assertEquals(List.of(WARNING, WARNING), logs);
		});
		assertEquals(before, tree(worldRoot));
	}

	@Test
	void realisticAndWorldsWithoutAnOverworldCommitStayQuiet(@TempDir Path root) throws IOException {
		Path active = root.resolve("active");
		Path record = createSealedStore(active);
		Path missing = Files.createDirectory(root.resolve("missing"));
		Path incomplete = root.resolve("incomplete");
		Path storeRoot = WorldFluvialRepositoryLoader.storeRoot(incomplete, WorldFluvialBinding.DIMENSION_ID);
		Files.createDirectories(LandmassStore.directory(storeRoot));
		Path otherDimension = WorldFluvialRepositoryLoader.storeRoot(incomplete, "minecraft:the_nether");
		Path otherDirectory = Files.createDirectories(LandmassStore.directory(otherDimension));
		Files.copy(record, otherDirectory.resolve(WorldRecord.FILE_NAME));
		var before = tree(root);
		withCapturedLogs(logs -> {
			assertNull(DedicatedHydrologyWarning.start(active, HydrologyMode.REALISTIC));
			assertNull(DedicatedHydrologyWarning.start(missing, HydrologyMode.FLAT));
			assertNull(DedicatedHydrologyWarning.start(missing, null));
			assertNull(DedicatedHydrologyWarning.start(incomplete, HydrologyMode.FLAT));
			assertNull(DedicatedHydrologyWarning.start(incomplete, null));
			assertTrue(logs.isEmpty(), logs::toString);
		});
		assertEquals(before, tree(root));
	}

	private static Path createSealedStore(Path worldRoot) throws IOException {
		String dimension = WorldFluvialBinding.DIMENSION_ID;
		Path storeRoot = WorldFluvialRepositoryLoader.storeRoot(worldRoot, dimension);
		var repository = StoreLandmasses.identity();
		var transport = new FluvialTransportIdentity(repository.seed(), dimension, ArtifactFingerprint.hashUtf8("preset"),
			repository.inputFingerprint(), repository.settingsFingerprint(), ArtifactFingerprint.hashUtf8("registry"),
			repository.unitsPerNormalized(), repository.seaLevel(), FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		var seal = new WorldRecord.Seal(transport, ArtifactFingerprint.hashUtf8("binding"));
		LandmassStore.createSealed(storeRoot, repository, StoreLandmasses.NODE_BUDGET, seal).finish();
		return LandmassStore.directory(storeRoot).resolve(WorldRecord.FILE_NAME);
	}

	private static Map<Path, String> tree(Path root) throws IOException {
		var contents = new HashMap<Path, String>();
		var hex = HexFormat.of();
		try (var paths = Files.walk(root)) {
			for (Path path : paths.toList()) {
				contents.put(root.relativize(path), Files.isDirectory(path) ? "directory" : hex.formatHex(Files.readAllBytes(path)));
			}
		}
		return contents;
	}

	private static void withCapturedLogs(Consumer<List<LogLine>> assertions) {
		var logger = (Logger) LogManager.getLogger("ReTerraForged");
		long testThread = Thread.currentThread().threadId();
		var logs = new ArrayList<LogLine>();
		var appender = new AbstractAppender("DedicatedHydrologyWarningCapture", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				if (event.getThreadId() == testThread) {
					logs.add(new LogLine(event.getLevel(), event.getMessage().getFormattedMessage()));
				}
			}
		};
		Level originalLevel = logger.getLevel();
		appender.start();
		logger.addAppender(appender);
		logger.setLevel(Level.DEBUG);
		try {
			assertions.accept(logs);
		} finally {
			logger.removeAppender(appender);
			logger.setLevel(originalLevel);
			appender.stop();
		}
	}

	private record LogLine(Level level, String message) {}
}
