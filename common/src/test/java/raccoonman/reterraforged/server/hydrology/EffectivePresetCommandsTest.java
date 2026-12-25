package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;

class EffectivePresetCommandsTest {
	@Test
	void registersAdminOnlyShowAndCopyActions() {
		CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
		HydrologyCommands.register(dispatcher);

		var preset = dispatcher.getRoot().getChild("rtf").getChild("preset");
		assertTrue(preset.getChild("show") != null);
		assertTrue(preset.getChild("copy") != null);
		assertTrue(preset.getChild("copy").getChild("name") != null, "copy requires a preset name");
	}

	@Test
	void acceptsOnlySingleSafePresetNames() {
		assertTrue(EffectivePresetCommands.isSafeName("Active preset-1"));
		assertFalse(EffectivePresetCommands.isSafeName("../outside"));
		assertFalse(EffectivePresetCommands.isSafeName("name.json"));
		assertFalse(EffectivePresetCommands.isSafeName(""));
		assertFalse(EffectivePresetCommands.isSafeName("x".repeat(65)));
	}

	@Test
	void writesNewPresetAndNeverReplacesAnExistingFile(@TempDir Path directory) throws Exception {
		Path target = directory.resolve("active-copy.json");
		EffectivePresetCommands.writeNew(target, "{\"world\":{}}");
		assertEquals("{\"world\":{}}" + System.lineSeparator(), Files.readString(target));

		assertThrows(java.nio.file.FileAlreadyExistsException.class,
			() -> EffectivePresetCommands.writeNew(target, "replacement"));
		assertEquals("{\"world\":{}}" + System.lineSeparator(), Files.readString(target));
		try (var files = Files.list(directory)) {
			assertEquals(1, files.count(), "temporary copy files must be removed after failure");
		}
	}
}
