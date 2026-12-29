package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Reads the player's presets from the folders they lie in. A file that cannot be read is left out and named; the others come all the same. */
final class PresetFolders {
	private final List<Path> folders;
	// The list is read again after every change and with every new size of the window.
	private final Set<String> logged = new HashSet<>();

	PresetFolders(List<Path> folders) {
		this.folders = folders;
	}

	/** @param unreadable the names of files and folders that are left out */
	record Contents(List<PresetEntry> presets, List<String> unreadable) {
	}

	/** A preset file as the folder lists it. */
	record Listed(Path file, FileTime modified, long bytes) {
	}

	/** What lies in the folders now, without reading it: another answer means that the list on display is an old one. */
	Set<Listed> listed() {
		Set<Listed> files = new HashSet<>();
		for (Path folder : this.folders) {
			if (!Files.exists(folder)) continue;
			try (Stream<Path> listed = Files.list(folder)) {
				for (Path file : listed.filter(PresetFolders::isPreset).toList()) files.add(new Listed(file, Files.getLastModifiedTime(file), Files.size(file)));
			} catch (IOException | RuntimeException failure) {
				// A file that is being moved in or out. The next look sees it, and read() names what stays unreadable.
			}
		}
		return files;
	}

	/** The presets of all folders, the last changed first. */
	Contents read(@Nullable Consumer<PresetEntry> chosen) {
		Contents contents = new Contents(new ArrayList<>(), new ArrayList<>());
		for (Path folder : this.folders) {
			if (!Files.exists(folder)) continue;
			List<Path> files;
			try (Stream<Path> listed = Files.list(folder)) {
				files = listed.filter(PresetFolders::isPreset).toList();
			} catch (IOException | RuntimeException failure) {
				this.leaveOut(folder, failure, contents);
				continue;
			}
			for (Path file : files) {
				try {
					contents.presets().add(read(file, chosen));
				} catch (IOException | RuntimeException failure) {
					this.leaveOut(file, failure, contents);
				}
			}
		}
		contents.presets().sort(Comparator.comparing(PresetEntry::lastModified).reversed().thenComparing(entry -> entry.getName().getString()));
		return contents;
	}

	private static boolean isPreset(Path file) {
		return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(PresetFiles.SUFFIX) && !PresetFiles.isTemporary(file) && Files.isRegularFile(file);
	}

	private static PresetEntry read(Path file, @Nullable Consumer<PresetEntry> chosen) throws IOException {
		Preset preset;
		try (Reader reader = Files.newBufferedReader(file)) {
			preset = PresetListPage.readFile(reader).getOrThrow(IOException::new);
		}
		String name = file.getFileName().toString();
		PresetEntry entry = PresetEntry.of(Component.literal(name.substring(0, name.length() - PresetFiles.SUFFIX.length())), preset, false, chosen);
		entry.setFile(file, Files.getLastModifiedTime(file));
		return entry;
	}

	private void leaveOut(Path path, Exception failure, Contents contents) {
		contents.unreadable().add(path.getFileName().toString());
		if (this.logged.add(path + ": " + failure)) RTFCommon.LOGGER.warn("Left {} out of the list of presets", path, failure);
	}
}
