package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The player's presets on disk: one bad file never hides the others, the last changed comes first, and a rename replaces nothing. */
class PresetFoldersTest {
	private static final long YEAR_2023 = 1_700_000_000_000L;
	private static String preset;

	@TempDir
	Path folder;

	@BeforeAll
	static void bootstrap() throws IOException {
		TestContexts.bootstrapMinecraft();
		preset = PresetFiles.text(PresetEntry.encode(TestContexts.preset()));
	}

	@Test
	void aFileThatCannotBeReadIsLeftOutAndNamed() throws IOException {
		this.file("good.json", preset, 0);
		this.file("capitals.JSON", preset, 1);
		this.file("syntax.json", "{ not json", 0);
		this.file("empty.json", "", 0);
		this.file("shape.json", "{}", 0);
		this.file("trailing.json", preset + "{}", 0);
		Files.write(this.folder.resolve("bytes.json"), new byte[] { (byte) 0xC3, 0x28 });
		this.file("notes.txt", "no preset", 0);
		this.file(".good.json.1.tmp", preset, 0);
		Files.createDirectory(this.folder.resolve("folder.json"));

		var read = new PresetFolders(List.of(this.folder.resolve("missing"), this.folder)).read(null);
		assertEquals(List.of("capitals", "good"), names(read.presets()));
		assertEquals(new TreeSet<>(List.of("bytes.json", "empty.json", "shape.json", "syntax.json", "trailing.json")), new TreeSet<>(read.unreadable()));
	}

	@Test
	void aFilePutInTakenOutOrChangedMakesTheListAnOldOne() throws IOException {
		var folders = new PresetFolders(List.of(this.folder.resolve("missing"), this.folder));
		var empty = folders.listed();
		this.file("a.json", preset, 0);
		var one = folders.listed();
		assertNotEquals(empty, one);
		assertEquals(one, folders.listed());
		this.file("notes.txt", "no preset", 0);
		this.file(".a.json.1.tmp", preset, 0);
		assertEquals(one, folders.listed(), "neither of them is a preset");
		this.file("a.json", preset, 1);
		assertNotEquals(one, folders.listed());
		Files.delete(this.folder.resolve("a.json"));
		assertEquals(empty, folders.listed());
	}

	@Test
	void theLastChangedComesFirstOutOfBothFolders() throws IOException {
		Path old = Files.createDirectory(this.folder.resolve("old"));
		this.file("b.json", preset, 2);
		this.file("a.json", preset, 2);
		this.file("older.json", preset, 0);
		this.file("old/legacy.json", preset, 1);
		this.file("newest.json", preset, 3);
		assertEquals(List.of("newest", "a", "b", "legacy", "older"), names(new PresetFolders(List.of(this.folder, old)).read(null).presets()));
	}

	@Test
	void aPresetIsSavedToTheFileItCameFrom() throws IOException {
		this.file("Mine.JSON", preset, 0);
		PresetEntry entry = this.read("Mine");
		entry.getPreset().world().continent.continentScale += 100;
		new PresetFiles(() -> this.folder, PresetFiles.DISK).save(entry, entry.getPreset());
		try (var files = Files.list(this.folder)) {
			assertEquals(List.of("Mine.JSON"), files.map(file -> file.getFileName().toString()).toList());
		}
		assertFalse(this.read("Mine").differsFromSaved(entry.getPreset()));
	}

	@Test
	void aPresetOfTheOldFolderIsSavedToTheNewOne() throws IOException {
		Path old = Files.createDirectory(this.folder.resolve("old"));
		this.file("old/Mine.json", preset, 0);
		PresetEntry entry = new PresetFolders(List.of(old)).read(null).presets().getFirst();
		entry.getPreset().world().continent.continentScale += 100;
		new PresetFiles(() -> this.folder, PresetFiles.DISK).save(entry, entry.getPreset());
		assertEquals(preset, Files.readString(old.resolve("Mine.json")));
		assertEquals(this.folder.resolve("Mine.json"), entry.file());
		assertTrue(Files.exists(entry.file()));
	}

	@Test
	void aPresetOfTheOldFolderNeverReplacesOneOfTheSameName() throws IOException {
		Path old = Files.createDirectory(this.folder.resolve("old"));
		this.file("Mine.json", "keep", 0);
		this.file("old/Mine.json", preset, 0);
		var files = new PresetFiles(() -> this.folder, PresetFiles.DISK);
		PresetEntry entry = new PresetFolders(List.of(old)).read(null).presets().getFirst();
		for (int edit = 0; edit < 2; edit++) {
			entry.getPreset().world().continent.continentScale += 100;
			files.save(entry, entry.getPreset());
			assertEquals(this.folder.resolve("Mine (1).json"), entry.file());
			assertEquals("Mine (1)", entry.getName().getString());
			assertEquals("Mine (1)", entry.getMessage().getString(), "the list shows the name of the file");
			assertFalse(this.read("Mine (1)").differsFromSaved(entry.getPreset()));
		}
		PresetEntry again = new PresetFolders(List.of(old)).read(null).presets().getFirst();
		files.save(again, again.getPreset());
		assertEquals("Mine (2)", again.getName().getString(), "the old preset opened anew");
		assertFalse(this.read("Mine (1)").differsFromSaved(entry.getPreset()), "what was saved before stays");
		assertEquals("keep", Files.readString(this.folder.resolve("Mine.json")));
		assertEquals(preset, Files.readString(old.resolve("Mine.json")));
	}

	@Test
	void aFileThatAppearsWhileAPresetIsFirstSavedIsNotReplaced() throws IOException {
		var late = new PresetFiles.Storage() {
			@Override
			public void write(Path path, byte[] bytes) throws IOException {
				PresetFiles.DISK.write(path, bytes);
				Files.writeString(PresetFoldersTest.this.folder.resolve("Mine.json"), "keep");
			}

			@Override
			public void replace(Path source, Path target) throws IOException {
				PresetFiles.DISK.replace(source, target);
			}

			@Override
			public void moveNew(Path source, Path target) throws IOException {
				PresetFiles.DISK.moveNew(source, target);
			}

			@Override
			public void deleteIfExists(Path path) throws IOException {
				PresetFiles.DISK.deleteIfExists(path);
			}
		};
		PresetEntry entry = new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, (button) -> {});
		new PresetFiles(() -> this.folder, late).save(entry, entry.getPreset());
		assertEquals("keep", Files.readString(this.folder.resolve("Mine.json")));
		assertEquals(this.folder.resolve("Mine (1).json"), entry.file());
		assertFalse(this.read("Mine (1)").differsFromSaved(entry.getPreset()));
		try (var files = Files.list(this.folder)) {
			assertEquals(2, files.count(), "no temporary file is left");
		}
	}

	@Test
	void aRenameMovesTheFileAndReplacesNoOther() throws IOException {
		this.file("Mine.json", preset, 0);
		this.file("Taken.json", "keep", 0);
		PresetEntry entry = this.read("Mine");
		for (String name : List.of("", "  ", "../escape", "sub/path", "sub\\path", "NUL", "com1", "dot.", "z".repeat(PresetFiles.MAX_NAME_LENGTH + 1))) {
			assertThrows(IOException.class, () -> PresetFiles.rename(entry, name), "'" + name + "'");
		}
		assertThrows(FileAlreadyExistsException.class, () -> PresetFiles.rename(entry, "Taken"));
		assertEquals("keep", Files.readString(this.folder.resolve("Taken.json")));
		assertTrue(Files.exists(this.folder.resolve("Mine.json")));

		PresetFiles.rename(entry, "\u4e16\u754c (1)");
		assertEquals(List.of("\u4e16\u754c (1)"), names(new PresetFolders(List.of(this.folder)).read(null).presets()));
		assertThrows(IOException.class, () -> PresetFiles.rename(PresetEntry.builtins(null).getFirst(), "Other"));
	}

	@Test
	void aRenameCanChangeCapitalsAlone() throws IOException {
		this.file("mine.json", preset, 0);
		PresetFiles.rename(this.read("mine"), "Mine");
		assertEquals(List.of("Mine"), names(new PresetFolders(List.of(this.folder)).read(null).presets()));
	}

	@Test
	void aCopyTakesTheFirstFreeName() {
		assertEquals("Default (1)", PresetListPage.freeName("Default", name -> false));
		assertEquals("Default (3)", PresetListPage.freeName("Default", List.of("Default (1)", "Default (2)")::contains));
		for (PresetEntry shipped : PresetEntry.builtins(null)) {
			for (String language : List.of("en_us", "zh_cn")) {
				String name = PresetListPage.freeName(shippedName(shipped, language), taken -> false);
				assertTrue(PresetFiles.isValidName(name), "the name of a copy can be edited: " + name);
			}
		}
	}

	@Test
	void theDateFollowsTheLanguage() {
		var time = FileTime.from(Instant.parse("2026-12-25T07:05:00Z"));
		assertEquals("Dec 25, 2026, 7:05 AM", PresetListPage.date(time, Locale.US, ZoneOffset.UTC));
		assertEquals("2026\u5e7412\u670825\u65e5 07:05", PresetListPage.date(time, Locale.CHINA, ZoneOffset.UTC));
	}

	private static String shippedName(PresetEntry shipped, String language) {
		var name = shipped.getName();
		String key = ((net.minecraft.network.chat.contents.TranslatableContents) name.getContents()).getKey();
		try {
			return TranslationCoverageTest.lang(language).get(key).getAsString();
		} catch (Exception failure) {
			throw new AssertionError(failure);
		}
	}

	private PresetEntry read(String name) {
		return new PresetFolders(List.of(this.folder)).read(null).presets().stream().filter(entry -> entry.getName().getString().equals(name)).findFirst().orElseThrow();
	}

	private static List<String> names(List<PresetEntry> presets) {
		return presets.stream().map(entry -> entry.getName().getString()).toList();
	}

	private void file(String name, String text, int minutes) throws IOException {
		Path file = Files.writeString(this.folder.resolve(name), text);
		Files.setLastModifiedTime(file, FileTime.fromMillis(YEAR_2023 + minutes * 60_000L));
	}
}
