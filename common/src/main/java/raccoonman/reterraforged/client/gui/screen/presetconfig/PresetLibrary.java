package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.platform.ConfigUtil;

/** Every preset there is to choose from: those in the player's folder and in that of TerraForged, and those RTF ships. */
final class PresetLibrary {
	static final Path PRESET_PATH = ConfigUtil.rtf("presets");
	static final Path EXPORT_PATH = ConfigUtil.rtf("exports");
	static final PresetFiles USER_PRESETS = new PresetFiles(() -> PRESET_PATH, PresetFiles.DISK);
	private static final Path LEGACY_PRESET_PATH = ConfigUtil.legacy("presets");

	private final PresetFolders folders = new PresetFolders(List.of(PRESET_PATH, LEGACY_PRESET_PATH));

	PresetLibrary() {
		for (Path folder : List.of(PRESET_PATH, EXPORT_PATH)) {
			try {
				Files.createDirectories(folder);
			} catch (IOException failure) {
				RTFCommon.LOGGER.error("Could not create {}", folder, failure);
			}
		}
	}

	/** @param entries the default preset, the player's own ones with the last changed first, then the others RTF ships */
	record Contents(List<PresetEntry> entries, List<String> unreadable) {
	}

	/** Reads the folders. {@code chosen} is told of the entry the player clicks. */
	Contents read(@Nullable Consumer<PresetEntry> chosen) {
		PresetFolders.Contents own = this.folders.read(chosen);
		return new Contents(inOrder(own.presets(), PresetEntry.builtins(chosen)), own.unreadable());
	}

	/** The player's files as they lie in the folders now. */
	Set<PresetFolders.Listed> listed() {
		return this.folders.listed();
	}

	static List<PresetEntry> inOrder(List<PresetEntry> own, List<PresetEntry> shipped) {
		List<PresetEntry> entries = new ArrayList<>(own.size() + shipped.size());
		entries.add(shipped.getFirst());
		entries.addAll(own);
		entries.addAll(shipped.subList(1, shipped.size()));
		return entries;
	}

	/** The entry with this {@link #key}, or the default preset. */
	PresetEntry find(@Nullable String key) {
		List<PresetEntry> entries = this.read(null).entries();
		return entries.stream().filter(entry -> key(entry).equals(key)).findFirst().orElse(entries.getFirst());
	}

	/** What tells a preset from every other one: its file, or for one RTF ships its name. */
	static String key(PresetEntry entry) {
		if (entry.file() != null) return entry.file().toString();
		return entry.getName().getContents() instanceof TranslatableContents name ? name.getKey() : entry.getName().getString();
	}

	/** Whether a file has this name already, also one that cannot be read. */
	static boolean isFile(String name) {
		return Files.exists(PRESET_PATH.resolve(name + PresetFiles.SUFFIX));
	}
}
