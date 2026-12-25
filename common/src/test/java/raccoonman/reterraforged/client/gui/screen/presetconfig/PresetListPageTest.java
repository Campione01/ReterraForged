package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class PresetListPageTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void readsOnlyJsonFilesAndIsolatesInvalidEntries(@TempDir Path directory) throws Exception {
		String presetText = PresetFiles.text(PresetEntry.encode(TestContexts.preset()));
		Files.writeString(directory.resolve("valid.json"), presetText);
		Files.writeString(directory.resolve("uppercase.JSON"), presetText);
		Files.writeString(directory.resolve("notes.txt"), presetText);
		Files.writeString(directory.resolve("broken.json"), "{ not valid json");
		Files.writeString(directory.resolve("wrong-shape.json"), "{}");
		Files.writeString(directory.resolve(".leftover.tmp"), presetText);
		Files.createDirectory(directory.resolve("folder.json"));
		Files.write(directory.resolve("unreadable.json"), new byte[] {(byte) 0xC3, 0x28});
		Files.writeString(directory.resolve("commented.json"), "/* not JSON */" + presetText);
		Files.writeString(directory.resolve("trailing.json"), presetText + "{}");
		Files.writeString(directory.resolve("legacy.json"), "{\"version\":\"legacy\"}");
		var invalid = PresetEntry.encode(TestContexts.preset()).getAsJsonObject();
		var points = invalid.getAsJsonObject("world").getAsJsonObject("controlPoints");
		for (String key : List.of("islandInland", "islandCoast", "deepOcean", "shallowOcean", "beach", "coast", "inland")) {
			points.addProperty(key, 0);
		}
		Files.writeString(directory.resolve("zero.json"), invalid.toString());
		var sameTime = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L);
		Files.setLastModifiedTime(directory.resolve("valid.json"), sameTime);
		Files.setLastModifiedTime(directory.resolve("uppercase.JSON"), sameTime);

		List<PresetEntry> entries = PresetListPage.loadPresets(directory, null);

		assertEquals(List.of("uppercase", "valid"), entries.stream()
			.map(entry -> entry.getName().getString())
			.toList());
	}

	@Test
	void newestFirstAndSavingPreservesTheExactSourceFile(@TempDir Path directory) throws Exception {
		String presetText = PresetFiles.text(PresetEntry.encode(TestContexts.preset()));
		Path older = Files.writeString(directory.resolve("A.json"), presetText);
		Path newer = Files.writeString(directory.resolve("Z.JSON"), presetText);
		Files.setLastModifiedTime(older, java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L));
		Files.setLastModifiedTime(newer, java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L));
		List<PresetEntry> entries = PresetListPage.loadPresets(directory, null);
		assertEquals(List.of(newer, older), entries.stream().map(PresetEntry::getPath).toList());
		var entry = entries.getFirst();
		org.junit.jupiter.api.Assertions.assertNotNull(entry.getTooltip());
		entry.getPreset().world().continent.continentScale += 100;
		new PresetFiles(() -> directory, PresetFiles.DISK).save(entry, entry.getPreset());
		assertEquals(PresetFiles.text(PresetEntry.encode(entry.getPreset())), Files.readString(newer));
		assertEquals(2, PresetListPage.loadPresets(directory, null).size());
		assertEquals(presetText, Files.readString(older));
	}

	@Test
	void renamePrefillsTheWholeNameInsteadOfTheDefaultEditBoxLimit(@TempDir Path directory) throws Exception {
		String name = "长预设" + "x".repeat(55) + " (1)";
		Files.writeString(directory.resolve(name + ".json"), PresetFiles.text(PresetEntry.encode(TestContexts.preset())));
		var entry = PresetListPage.loadPresets(directory, null).getFirst();
		var box = new net.minecraft.client.gui.components.EditBox(null, 308, 20, net.minecraft.network.chat.Component.empty());
		PresetListPage.prefillRename(box, entry);
		assertEquals(name, box.getValue());
	}

	@Test
	void templateCopyUsesFirstAvailableNameWithoutOverwritingExistingPresets() {
		assertEquals("Default", PresetListPage.uniqueCopyName("Default", name -> false));
		assertEquals("Default (2)", PresetListPage.uniqueCopyName("Default", name -> name.equals("Default") || name.equals("Default (1)")));
		assertEquals("Default", PresetListPage.copyBaseName("默认预设 - Default"));
		assertEquals("Preset", PresetListPage.copyBaseName("默认预设"));
	}

	@Test
	void returnsNoEntriesForMissingDirectory(@TempDir Path directory) throws Exception {
		Path missing = directory.resolve("does-not-exist");

		assertEquals(List.of(), PresetListPage.loadPresets(missing, null));
	}
}
