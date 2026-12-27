package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings.Terrain;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** A preset save writes a temporary file next to the preset and replaces the old file in one step; a failure keeps the old file. */
class PresetFilesTest {
	private static final Path DIRECTORY = Path.of("presets");
	private static final Path TARGET = DIRECTORY.resolve("Mine.json");
	private static final String OLD = "{ \"old\": true }";

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aSaveReplacesTheFileWithTheCodecFormThroughATemporaryFile() throws IOException {
		FakePresetStorage storage = new FakePresetStorage();
		storage.put(TARGET, OLD);
		PresetEntry entry = entry();
		entry.getPreset().world().continent.continentScale += 100;

		new PresetFiles(() -> DIRECTORY, storage).save(entry, entry.getPreset());

		assertEquals(PresetFiles.text(PresetEntry.encode(entry.getPreset())), storage.text(TARGET), "the file holds the edited preset");
		assertEquals(List.of(TARGET), List.copyOf(storage.files.keySet()), "no temporary file is left");
		assertEquals(2, storage.operations.size(), "one write and one replace: " + storage.operations);
		String temporary = storage.operations.get(0).substring("write ".length());
		assertTrue(PresetFiles.isTemporary(Path.of(temporary)), "the write goes to a temporary name: " + temporary);
		assertEquals("replace " + temporary + " -> Mine.json", storage.operations.get(1));
		assertFalse(entry.isDirty(), "a save makes the written preset the saved copy");
	}

	@Test
	void aFileSystemWithoutAnAtomicReplaceFailsTheSaveInsteadOfMovingInTwoSteps() {
		List<String> moves = new java.util.ArrayList<>();
		IOException failure = assertThrows(IOException.class, () -> PresetFiles.replaceAtomically(Path.of("a.tmp"), TARGET, (source, target, options) -> {
			moves.add(java.util.Arrays.toString(options));
			if (java.util.Arrays.asList(options).contains(java.nio.file.StandardCopyOption.ATOMIC_MOVE)) {
				throw new java.nio.file.AtomicMoveNotSupportedException(source.toString(), target.toString(), "other volume");
			}
		}));
		assertEquals(List.of("[ATOMIC_MOVE, REPLACE_EXISTING]"), moves, "no second, non-atomic move");
		assertTrue(failure.getCause() instanceof java.nio.file.AtomicMoveNotSupportedException);
		assertTrue(failure.getMessage().contains("Mine.json"), failure.getMessage());

		List<String> atomic = new java.util.ArrayList<>();
		assertDoesNotThrow(() -> PresetFiles.replaceAtomically(Path.of("a.tmp"), TARGET, (source, target, options) -> atomic.add(target.toString())));
		assertEquals(List.of(TARGET.toString()), atomic);
	}

	@Test
	void aFailedReplaceKeepsTheOldFileAndReportsTheFailure() {
		FakePresetStorage storage = new FakePresetStorage();
		storage.put(TARGET, OLD);
		storage.failReplace = true;
		PresetEntry entry = entry();
		entry.getPreset().world().continent.continentScale += 100;

		IOException failure = assertThrows(IOException.class, () -> new PresetFiles(() -> DIRECTORY, storage).save(entry, entry.getPreset()),
			"the failure reaches the caller, which tells the player");
		assertEquals("The process cannot access the file because it is being used by another process", failure.getMessage());
		assertEquals(OLD, storage.text(TARGET), "the failed replace keeps the old file");
		assertEquals(List.of(TARGET), List.copyOf(storage.files.keySet()), "the temporary file is removed after the failure");
		assertTrue(entry.isDirty(), "the edits are still unsaved");
	}

	@Test
	void aFailedWriteNeverTouchesTheOldFile() {
		FakePresetStorage storage = new FakePresetStorage();
		storage.put(TARGET, OLD);
		storage.failWrite = true;
		PresetEntry entry = entry();
		entry.getPreset().world().continent.continentScale += 100;

		assertThrows(IOException.class, () -> new PresetFiles(() -> DIRECTORY, storage).save(entry, entry.getPreset()));
		assertEquals(OLD, storage.text(TARGET), "the old file is kept");
		assertEquals(List.of(TARGET), List.copyOf(storage.files.keySet()), "the partial temporary file is removed");
		assertFalse(storage.operations.stream().anyMatch((operation) -> operation.startsWith("replace")), "nothing replaced the old file");
	}

	@Test
	void everyPresetInTheEditorIsForANewWorld() {
		for (PresetEntry builtin : PresetEntry.builtins(null)) {
			assertEquals(WorldRules.CURRENT, builtin.getPreset().rulesVersion(), builtin.getName().getString());
			assertFalse(builtin.isDirty());
		}
		Preset file = TestContexts.preset();
		PresetEntry entry = new PresetEntry(Component.literal("Mine"), file, false, (button) -> {});
		assertEquals(WorldRules.ORIGINAL, file.rulesVersion(), "a file saved before the number");
		assertEquals(WorldRules.CURRENT, entry.getPreset().rulesVersion());
		assertFalse(entry.isDirty(), "a player who changes nothing is not asked to save");
	}

	@Test
	void aFileFromBeforeTheTerrainScalesShowsTheLandItsPlayerKnows() throws IOException {
		Preset preset = TestContexts.preset();
		TerrainSettings terrain = preset.terrain();
		for (Terrain landform : List.of(terrain.plains, terrain.hills, terrain.dales, terrain.plateau, terrain.badlands, terrain.torridonian,
			terrain.mountains, terrain.volcano)) {
			landform.baseScale = 1.25F;
			landform.verticalScale = 3.0F;
			landform.horizontalScale = 4.5F;
		}
		String chosen = PresetFiles.text(PresetEntry.encode(preset.forNewWorld()));
		assertEquals(chosen, PresetFiles.text(PresetEntry.encode(read(chosen))), "a file with the number keeps what its player chose");

		String old = PresetFiles.text(PresetEntry.encode(preset));
		for (Terrain landform : List.of(terrain.hills, terrain.dales, terrain.plateau, terrain.badlands, terrain.torridonian, terrain.volcano)) {
			landform.horizontalScale = 1.0F;
		}
		terrain.volcano.baseScale = 1.0F;
		terrain.volcano.verticalScale = 1.0F;
		assertEquals(PresetFiles.text(PresetEntry.encode(preset)), PresetFiles.text(PresetEntry.encode(read(old))), "only the eight scales go to 1.0");
	}

	@Test
	void aFileFromBeforeTheSnowDecoratorsStartsWithBothOff() throws IOException {
		Preset preset = TestContexts.preset();
		preset.miscellaneous().naturalSnowDecorator = preset.miscellaneous().smoothLayerDecorator = true;
		var old = read(PresetFiles.text(PresetEntry.encode(preset))).miscellaneous();
		assertFalse(old.naturalSnowDecorator || old.smoothLayerDecorator, "they did nothing when this file was saved");
		var chosen = read(PresetFiles.text(PresetEntry.encode(preset.forNewWorld()))).miscellaneous();
		assertTrue(chosen.naturalSnowDecorator && chosen.smoothLayerDecorator, "a file with the number keeps what its player chose");
		for (PresetEntry builtin : PresetEntry.builtins(null)) {
			var miscellaneous = builtin.getPreset().miscellaneous();
			assertFalse(miscellaneous.naturalSnowDecorator || miscellaneous.smoothLayerDecorator, builtin.getName().getString());
		}
	}

	private static Preset read(String file) {
		return PresetListPage.readFile(new StringReader(file)).getOrThrow();
	}

	@Test
	void aBuiltInPresetHasNoFile() {
		FakePresetStorage storage = new FakePresetStorage();
		PresetEntry builtin = new PresetEntry(Component.literal("Default"), TestContexts.preset(), true, (button) -> {});
		assertThrows(IOException.class, () -> new PresetFiles(() -> DIRECTORY, storage).save(builtin, builtin.getPreset()));
		assertTrue(storage.files.isEmpty());
	}

	@Test
	void temporaryNamesAreHiddenFromThePresetList() {
		Path temporary = PresetFiles.temporaryPath(TARGET);
		assertEquals(DIRECTORY, temporary.getParent(), "the temporary file sits in the preset's own folder");
		assertTrue(PresetFiles.isTemporary(temporary), temporary.toString());
		assertFalse(PresetFiles.isTemporary(TARGET));
		assertFalse(PresetFiles.isTemporary(DIRECTORY.resolve("tmp.json")));
	}

	/** A preset as the list reads it from {@link #TARGET}. */
	private static PresetEntry entry() {
		PresetEntry entry = new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, (button) -> {});
		entry.setFile(TARGET, FileTime.fromMillis(0L));
		return entry;
	}
}
