package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DataResult.Error;
import com.mojang.serialization.JsonOps;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;

/** The presets to choose from, and what can be done with the chosen one. */
class PresetListPage extends SettingsGroup {
	private static final long LOOK_EVERY_MILLIS = 1000L;

	private final PresetConfigScreen screen;
	private final PresetEntry chosen;
	private final EditBox input;
	// Creates a preset of the name in the field, or gives that name to the chosen preset while it is being renamed.
	private final Button createPreset;
	private boolean renaming;
	private final Button renamePreset;
	private final Button deletePreset;
	private final Button exportAsDatapack;
	private final Button copyPreset;
	private final Button openPresetFolder;
	private final Button openExportFolder;
	private List<PresetEntry> entries = List.of();
	private List<PresetRow> presets = List.of();
	// The files the list was made from, and when the folders were last looked at.
	private Set<PresetFolders.Listed> listed = Set.of();
	private long lookedAt;

	PresetListPage(SettingsHost editor, PresetConfigScreen screen) {
		super(editor);
		this.screen = screen;
		this.chosen = screen.editedEntry();

		this.input = PresetWidgets.createEditBox(screen.font, this::typed, Component.translatable(RTFTranslationKeys.GUI_INPUT_PROMPT).withStyle(ChatFormatting.DARK_GRAY));
		this.input.setMaxLength(PresetFiles.MAX_NAME_LENGTH);
		this.createPreset = Button.builder(Component.translatable(RTFTranslationKeys.GUI_BUTTON_CREATE), (button) -> {
			String action = this.renaming ? RTFTranslationKeys.GUI_BUTTON_RENAME : RTFTranslationKeys.GUI_BUTTON_CREATE;
			Toasts.tryOrToast(Tooltips.failTranslationKey(action), this::createOrRename);
		}).build();
		this.createPreset.active = false;
		this.copyPreset = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_COPY, () -> {
			this.add(freeName(this.chosen.getName().getString(), this::isTaken), this.chosen.getPreset().copy());
		});
		this.renamePreset = Button.builder(Component.translatable(RTFTranslationKeys.GUI_BUTTON_RENAME), (button) -> {
			if (this.renaming) this.endRename();
			else this.beginRename();
		}).build();
		this.renamePreset.active = this.chosen.file() != null;
		this.deletePreset = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_DELETE, () -> {
			Files.delete(this.chosen.file());
			screen.edit(screen.library().find(null));
		});
		this.deletePreset.active = this.chosen.file() != null;
		this.openPresetFolder = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_OPEN_PRESET_FOLDER, () -> {
			Util.getPlatform().openUri(PresetLibrary.PRESET_PATH.toUri());
			this.readPresets();
		});
		this.openExportFolder = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_OPEN_EXPORT_FOLDER, () -> {
			Util.getPlatform().openUri(PresetLibrary.EXPORT_PATH.toUri());
			this.readPresets();
		});
		this.exportAsDatapack = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK, () -> {
			Path path = PresetLibrary.EXPORT_PATH.resolve(this.chosen.getName().getString() + ".zip");
			// The toast shows the outcome; the list is read again once the zip is written.
			screen.exportInBackground(path, this.chosen, () -> Toasts.tryOrToast(Tooltips.failTranslationKey(RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK),
				this::readPresets));
		});
		this.readPresets();
	}

	@Override
	void show(Rows rows) {
		rows.heading(RTFTranslationKeys.GUI_TAB_PRESETS).add(this.presets);
	}

	/** A file the player puts into the open folder comes into the list by itself. */
	@Override
	void update() {
		if (Util.getMillis() - this.lookedAt < LOOK_EVERY_MILLIS) return;
		this.lookedAt = Util.getMillis();
		if (!this.screen.library().listed().equals(this.listed)) this.readPresets();
	}

	/** The group of what can be done with the presets. */
	SettingsGroup actions() {
		var fold = new FoldButton(this.editor, RTFTranslationKeys.GUI_SECTION_MANAGE_PRESETS);
		return new SettingsGroup(this.editor) {
			@Override
			void show(Rows rows) {
				PresetListPage page = PresetListPage.this;
				if (rows.unfolded(fold)) rows.add(page.input, page.createPreset, page.copyPreset, page.renamePreset, page.deletePreset, page.openPresetFolder, page.openExportFolder, page.exportAsDatapack);
			}
		};
	}

	private void typed(String text) {
		boolean isValid = PresetFiles.isValidName(text) && !this.isTaken(text);
		final int white = 14737632;
		final int red = 0xFFFF3F30;
		this.createPreset.active = isValid;
		this.input.setTextColor(isValid ? white : red);
	}

	private void beginRename() {
		this.renaming = true;
		// Only the button that gives the name is called so.
		this.renamePreset.setMessage(CommonComponents.GUI_CANCEL);
		String name = this.chosen.getName().getString();
		// A name from outside the game may be longer than one that can be typed.
		this.input.setMaxLength(Math.max(PresetFiles.MAX_NAME_LENGTH, name.length()));
		this.input.setValue(name);
		this.createPreset.setMessage(Component.translatable(RTFTranslationKeys.GUI_BUTTON_RENAME));
	}

	private void endRename() {
		this.renaming = false;
		this.renamePreset.setMessage(Component.translatable(RTFTranslationKeys.GUI_BUTTON_RENAME));
		this.createPreset.setMessage(Component.translatable(RTFTranslationKeys.GUI_BUTTON_CREATE));
		this.input.setMaxLength(PresetFiles.MAX_NAME_LENGTH);
		this.input.setValue("");
	}

	private void createOrRename() throws IOException {
		String name = this.input.getValue();
		if (!this.renaming) {
			this.add(name, Presets.makeNewPreset());
			return;
		}
		String before = this.screen.presetKey();
		PresetFiles.rename(this.chosen, name);
		this.screen.presetFileChanged(before);
		this.readPresets();
		this.endRename();
	}

	/** Writes a new preset and goes on with it. It is in the list also when the player stays with the one before. */
	private void add(String name, Preset preset) throws IOException {
		PresetEntry added = PresetEntry.of(Component.literal(name), preset, false, null);
		added.save();
		this.readPresets();
		this.input.setValue("");
		this.screen.choose(added);
	}

	// The preset being edited keeps its row and what has been changed in it, whatever its file says.
	private void readPresets() {
		// Before the files are read, so that one that changes meanwhile is seen at the next look.
		this.listed = this.screen.library().listed();
		this.lookedAt = Util.getMillis();
		PresetLibrary.Contents read = this.screen.library().read(this.screen::choose);
		Locale locale = RealisticRefusalScreen.locale(this.screen.minecraft.getLanguageManager().getSelected());
		String key = PresetLibrary.key(this.chosen);
		boolean listed = read.entries().stream().anyMatch(entry -> PresetLibrary.key(entry).equals(key));
		List<PresetEntry> entries = new ArrayList<>();
		for (PresetEntry entry : read.entries()) {
			entries.add(PresetLibrary.key(entry).equals(key) ? this.chosen : entry);
			if (!listed && entries.size() == 1) entries.add(this.chosen);
		}
		for (PresetEntry entry : entries) {
			if (entry.file() != null) entry.setTooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_PRESET_LAST_MODIFIED, date(entry.lastModified(), locale, ZoneId.systemDefault()))));
		}
		this.openPresetFolder.setTooltip(read.unreadable().isEmpty() ? null
			: Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_PRESET_UNREADABLE, String.join("\n", read.unreadable()))));
		this.entries = entries;
		this.presets = entries.stream().map(entry -> new PresetRow(entry, entry == this.chosen)).toList();
		// The name may be free now, or taken.
		if (!this.input.getValue().isEmpty()) this.typed(this.input.getValue());
		this.editor.showRows();
	}

	/** A preset in the list; the chosen one in the frame that the game draws round a selected row. */
	private static final class PresetRow extends WidgetList.Entry<AbstractWidget> {
		private static final int TEXT_X = 5;
		private static final int FRAME_ABOVE = 1;
		private static final int FRAME_HEIGHT = 22;
		private static final int GROUND = 0xCD000000;
		private static final int FRAME = 0xFFFFFFFF;

		private final boolean chosen;

		private PresetRow(PresetEntry entry, boolean chosen) {
			super(entry);
			this.chosen = chosen;
		}

		@Override
		public void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
			if (this.chosen) {
				guiGraphics.fill(left, top - FRAME_ABOVE, left + width, top - FRAME_ABOVE + FRAME_HEIGHT, GROUND);
				guiGraphics.renderOutline(left, top - FRAME_ABOVE, width, FRAME_HEIGHT, FRAME);
			}
			super.render(guiGraphics, index, top, left + TEXT_X, width - 2 * TEXT_X, height, mouseX, mouseY, hovered, partialTicks);
		}
	}

	static String date(FileTime time, Locale locale, ZoneId zone) {
		// Java puts a narrow space before AM and PM that the game's font does not have.
		return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).withZone(zone).format(time.toInstant()).replace('\u202F', ' ');
	}
	
	private boolean isTaken(String name) {
		if (this.renaming && this.chosen.getName().getString().equalsIgnoreCase(name)) return false;
		return isTaken(name, this.entries);
	}

	/** Also by a file that is not among the entries as it cannot be read. Whether capitals count is up to the file system, so they do not here. */
	static boolean isTaken(String name, List<PresetEntry> entries) {
		return PresetLibrary.isFile(name) || entries.stream().anyMatch((entry) -> entry.getName().getString().equalsIgnoreCase(name));
	}

	static String freeName(String name, Predicate<String> taken) {
		int counter = 1;
		while (taken.test(name + " (" + counter + ")")) counter++;
		return name + " (" + counter + ")";
	}

	/**
	 * A player's preset file as the editor shows it. Control points without a shore get the narrowest one the sliders allow.
	 * Our unversioned presets only had droplets and ignored the added terrain scales and snow switches. Love's presets
	 * can also lack a version, but their fourteen Phacelle fields distinguish them and their explicit settings apply.
	 */
	static DataResult<Preset> readFile(Reader reader) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).map((preset) -> {
			preset.world().controlPoints.keepShore();
			if (preset.filters().erosion.isPhacelle()) return preset;
			if (preset.rulesVersion() < WorldRules.TERRAIN_SCALES) {
				preset.terrain().resetAddedScales();
			}
			if (preset.rulesVersion() < WorldRules.SURFACE_SETTINGS) {
				preset.miscellaneous().naturalSnowDecorator = false;
				preset.miscellaneous().smoothLayerDecorator = false;
			}
			return preset;
		});
	}

	/**
	 * The kinds of preset the list shows: the presets RTF ships in light grey (#AAAAAA, chosen over Love's darker
	 * built-in grey, which read too dim), the player's own in Love's User gold. Love's Modern and Community kinds have no preset here.
	 */
	enum PresetCategory {
		BUILT_IN(ChatFormatting.GRAY),
		USER(ChatFormatting.GOLD);

		private final ChatFormatting color;

		PresetCategory(ChatFormatting color) {
			this.color = color;
		}

		static PresetCategory of(boolean builtin) {
			return builtin ? BUILT_IN : USER;
		}

		ChatFormatting color() {
			return this.color;
		}

		Component style(Component name) {
			return name.copy().withStyle(this.color);
		}
	}

	public static class PresetEntry extends Label {
		private Component name;
		private Preset preset;
		private boolean builtin;
		@Nullable
		private Path file;
		private FileTime lastModified = FileTime.fromMillis(0L);
		// The codec form of the preset as it was last read or written; null when it could not be encoded.
		@Nullable
		private JsonElement saved;
		
		public PresetEntry(Component name, Preset preset, boolean builtin, OnPress onPress) {
			super(-1, -1, -1, -1, onPress, PresetCategory.of(builtin).style(name));
			
			this.name = PresetCategory.of(builtin).style(name);
			// Whatever the editor shows, previews, applies or exports is for a world that does not exist yet. It writes into its own groups only: one
			// that a file lacks is the same object for every preset the codec reads, those of worlds too.
			this.preset = preset.copy().forNewWorld();
			this.builtin = builtin;
			this.saved = encodeOrNull(this.preset);
		}
		
		/** @param chosen told of this entry when the player clicks it */
		static PresetEntry of(Component name, Preset preset, boolean builtin, @Nullable Consumer<PresetEntry> chosen) {
			return new PresetEntry(name, preset, builtin, (b) -> {
				if(chosen != null && b instanceof PresetEntry entry) {
					chosen.accept(entry);
				}
			});
		}

		/** The presets RTF ships, in list order. */
		static List<PresetEntry> builtins(@Nullable Consumer<PresetEntry> chosen) {
			return List.of(
				of(Component.translatable(RTFTranslationKeys.GUI_DEFAULT_PRESET_NAME), Presets.makeRTFDefault(), true, chosen),
				of(Component.translatable(RTFTranslationKeys.GUI_DEFAULT_LEGACY_PRESET_NAME), Presets.makeLegacyDefault(), true, chosen),
				of(Component.translatable(RTFTranslationKeys.GUI_BEAUTIFUL_PRESET_NAME), Presets.makeLegacyBeautiful(), true, chosen),
				of(Component.translatable(RTFTranslationKeys.GUI_HUGE_BIOMES_PRESET_NAME), Presets.makeLegacyHugeBiomes(), true, chosen),
				of(Component.translatable(RTFTranslationKeys.GUI_LITE_PRESET_NAME), Presets.makeLegacyLite(), true, chosen),
				of(Component.translatable(RTFTranslationKeys.GUI_VANILLAISH_PRESET_NAME), Presets.makeLegacyVanillaish(), true, chosen));
		}

		public Component getName() {
			return this.name;
		}

		void setName(Component name) {
			this.name = this.category().style(name);
			this.setMessage(this.name);
		}
		
		public Preset getPreset() {
			return this.preset;
		}
		
		public boolean isBuiltin() {
			return this.builtin;
		}

		PresetCategory category() {
			return PresetCategory.of(this.builtin);
		}
		
		/** The file the preset was read from or last written to; null for a preset RTF ships and for one that has not been saved yet. */
		@Nullable
		Path file() {
			return this.file;
		}

		FileTime lastModified() {
			return this.lastModified;
		}

		void setFile(Path file, FileTime lastModified) {
			this.file = file;
			this.lastModified = lastModified;
		}

		/** Whether the edited preset differs from the copy last read or written, by codec form. */
		public boolean isDirty() {
			return this.differsFromSaved(this.preset);
		}

		boolean differsFromSaved(Preset preset) {
			JsonElement current = encodeOrNull(preset);
			return current == null || this.saved == null || !this.saved.equals(current);
		}

		void markSaved(JsonElement form) {
			this.saved = form;
		}

		//FIXME delete old pack before save
		public void save() throws IOException {
			if(!this.builtin) {
				PresetLibrary.USER_PRESETS.save(this, this.preset);
			}
		}

		static JsonElement encode(Preset preset) throws IOException {
			DataResult<JsonElement> result = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset);
			Optional<JsonElement> form = result.result();
			if (form.isEmpty()) {
				throw new IOException(result.error().map(Error::message).orElse("The preset could not be encoded"));
			}
			return form.get();
		}

		@Nullable
		private static JsonElement encodeOrNull(Preset preset) {
			try {
				return encode(preset);
			} catch (IOException unencodable) {
				RTFCommon.LOGGER.error("Could not encode preset: {}", unencodable.getMessage());
				return null;
			}
		}
	}
}
