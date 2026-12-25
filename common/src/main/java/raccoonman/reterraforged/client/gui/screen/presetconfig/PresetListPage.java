package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.apache.commons.compress.utils.FileNameUtils;
import org.jetbrains.annotations.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DataResult.Error;
import com.mojang.serialization.JsonOps;

import io.netty.util.internal.StringUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.page.BisectedPage;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.client.gui.widget.WidgetList.Entry;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.platform.ConfigUtil;

class PresetListPage extends BisectedPage<PresetConfigScreen, PresetEntry, AbstractWidget> {
	private static final Path PRESET_PATH = ConfigUtil.rtf("presets");
	private static final PresetFiles USER_PRESETS = new PresetFiles(() -> PRESET_PATH, PresetFiles.DISK);
	private static final Path EXPORT_PATH = ConfigUtil.rtf("exports");
	private static final Path LEGACY_PRESET_PATH = ConfigUtil.legacy("presets");
	
	private static final Predicate<String> IS_VALID = Pattern.compile("^[A-Za-z0-9\\-_ ]+$").asPredicate();

	private EditBox input;
	private Button createPreset;
	private Button deletePreset;
	private Button exportAsDatapack;
	private Button copyPreset;
	private Button openPresetFolder;
	private Button openExportFolder;
	
	public PresetListPage(PresetConfigScreen screen) {
		super(screen);
		
		try {
			if(!Files.exists(PRESET_PATH)) Files.createDirectory(PRESET_PATH);
			if(!Files.exists(EXPORT_PATH)) Files.createDirectory(EXPORT_PATH);
		} catch(IOException e) {
			e.printStackTrace();
		}
	}

	@Override
	public Component title() {
		return Component.translatable(RTFTranslationKeys.GUI_SELECT_PRESET_TITLE);
	}

	@Override
	public void init() {
		super.init();
		
		this.input = PresetWidgets.createEditBox(this.screen.font, (text) -> {
			boolean isValid = this.isValidPresetName(text);
			final int white = 14737632;
			final int red = 0xFFFF3F30;
			this.createPreset.active = isValid;
			this.input.setTextColor(isValid ? white : red);
		}, Component.translatable(RTFTranslationKeys.GUI_INPUT_PROMPT).withStyle(ChatFormatting.DARK_GRAY));
		this.createPreset = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_CREATE, () -> {
			new PresetEntry(Component.literal(this.input.getValue()), Presets.makeNewPreset(), false, this).save();
			this.rebuildPresets();
			this.input.setValue(StringUtil.EMPTY_STRING);
		});
		this.createPreset.active = this.isValidPresetName(this.input.getValue());
		this.copyPreset = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_COPY, () -> {
			PresetEntry preset = this.left.getSelected().getWidget();
			String name = preset.getName().getString();
			int counter = 1;
			String uniqueName;
			while(Files.exists(PRESET_PATH.resolve((uniqueName = name + " (" + counter + ")") + ".json"))) { 
				counter++;
			}
			new PresetEntry(Component.literal(uniqueName), preset.getPreset().copy(), false, this).save();
			this.rebuildPresets();
		});
		this.deletePreset = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_DELETE, () -> {
			PresetEntry preset = this.left.getSelected().getWidget();
			Files.delete(preset.getPath());
			this.rebuildPresets();
		});
		this.openPresetFolder = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_OPEN_PRESET_FOLDER, () -> {
			Util.getPlatform().openUri(PRESET_PATH.toUri());
			this.rebuildPresets();
		});
		this.openExportFolder = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_OPEN_EXPORT_FOLDER, () -> {
			Util.getPlatform().openUri(EXPORT_PATH.toUri());
			this.rebuildPresets();
		});
		this.exportAsDatapack = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK, () -> {
			PresetEntry preset = this.left.getSelected().getWidget();
			Path path = EXPORT_PATH.resolve(preset.getName().getString() + ".zip");
			// The toast shows the outcome; the list is read again once the zip is written, as it was after the export before.
			this.screen.exportInBackground(path, preset, () -> Toasts.tryOrToast(Tooltips.failTranslationKey(RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK),
				this::rebuildPresets));
		});

		this.right.addWidget(this.input);
		this.right.addWidget(this.createPreset);
		this.right.addWidget(this.copyPreset);
		this.right.addWidget(this.deletePreset);
		this.right.addWidget(this.openPresetFolder);
		this.right.addWidget(this.openExportFolder);
		this.right.addWidget(this.exportAsDatapack);
		
		this.left.setRenderSelected(true);
		
		try {
			this.rebuildPresets();
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	@Override
	public Optional<Page> previous() {
		return Optional.empty();
	}

	static Path presetDirectory() {
		return PRESET_PATH;
	}

	@Override
	public Optional<Page> next() {
		return Optional.ofNullable(this.left).map(WidgetList::getSelected).map((e) -> {
			PresetEntry entry = e.getWidget();
			if(entry.isBuiltin()) {
				entry = new PresetEntry(entry.name, entry.preset.copy(), true, (b) -> {});
			}
			return new WorldSettingsPage(this.screen, entry);
		});
	}
	
	// Export is greyed out while an export is being written.
	@Override
	public List<? extends AbstractWidget> lockedControls() {
		return this.exportAsDatapack == null ? List.of() : List.of(this.exportAsDatapack);
	}

	@Override
	public boolean onDone() {
		Entry<PresetEntry> selected = this.left.getSelected();
		if(selected != null) {
			return this.screen.done(selected.getWidget());
		}
		return true;
	}
	
	private void selectPreset(@Nullable PresetEntry entry) {
		boolean active = entry != null;
		
		this.screen.doneButton.active = active;
		this.copyPreset.active = active;
		this.deletePreset.active = active && !entry.isBuiltin();
		this.exportAsDatapack.active = active;
		this.screen.nextButton.active = active;
	}
	
	private void rebuildPresets() throws IOException {
		this.selectPreset(null);
		
		List<PresetEntry> entries = new ArrayList<>();
		entries.addAll(this.listPresets(PRESET_PATH));
		entries.addAll(this.listPresets(LEGACY_PRESET_PATH));

		entries.addAll(PresetEntry.builtins(this));
		this.left.replaceEntries(entries.stream().map(WidgetList.Entry::new).toList());
	}
	
	private boolean isValidPresetName(String text) {
		return IS_VALID.test(text) && !this.hasPresetWithName(text);
	}
	
	private boolean hasPresetWithName(String name) {
		return this.left.children().stream().filter((entry) -> {
			return entry.getWidget().getName().getString().equals(name);
		}).findAny().isPresent();
	}
	
	private List<PresetEntry> listPresets(Path path) throws IOException	{
		List<PresetEntry> presets = new ArrayList<>();
		if(Files.exists(path)) {
			for(Path presetPath : Files.list(path)
				.filter(Files::isRegularFile)
				.filter((file) -> !PresetFiles.isTemporary(file))
				.toList()
			) {
				try(Reader reader = Files.newBufferedReader(presetPath)) {
					String base = FileNameUtils.getBaseName(presetPath.toString());
					DataResult<Preset> result = readFile(reader);
					Optional<Error<Preset>> error = result.error();
					if(error.isPresent()) {
						RTFCommon.LOGGER.error(error.get().message());
						continue;
					}
					Preset preset = result.result().get();
					presets.add(new PresetEntry(Component.literal(base), preset, false, this));
				}
			}
		}
		return presets;
	}

	/**
	 * A player's preset file as the editor shows it. The Terrain scales in a file older than their effect were never seen, so the land the player knows
	 * comes from 1.0. The same goes for the two snow decorators: the snow the player knows has them off, whatever the file says.
	 */
	static DataResult<Preset> readFile(Reader reader) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).map((preset) -> {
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
		// The codec form of the preset as it was last read or written; null when it could not be encoded.
		@Nullable
		private JsonElement saved;
		
		public PresetEntry(Component name, Preset preset, boolean builtin, OnPress onPress) {
			super(-1, -1, -1, -1, onPress, PresetCategory.of(builtin).style(name));
			
			this.name = PresetCategory.of(builtin).style(name);
			// Whatever the editor shows, previews, applies or exports is for a world that does not exist yet.
			this.preset = preset.forNewWorld();
			this.builtin = builtin;
			this.saved = encodeOrNull(this.preset);
		}
		
		public PresetEntry(Component name, Preset preset, boolean builtin, @Nullable PresetListPage page) {
			this(name, preset, builtin, (b) -> {
				if(page != null && b instanceof PresetEntry entry) {
					page.selectPreset(entry);
				}
			});
		}

		/** The presets RTF ships, in list order. */
		static List<PresetEntry> builtins(@Nullable PresetListPage page) {
			return List.of(
				new PresetEntry(Component.translatable(RTFTranslationKeys.GUI_DEFAULT_PRESET_NAME), Presets.makeRTFDefault(), true, page),
				new PresetEntry(Component.translatable(RTFTranslationKeys.GUI_DEFAULT_LEGACY_PRESET_NAME), Presets.makeLegacyDefault(), true, page),
				new PresetEntry(Component.translatable(RTFTranslationKeys.GUI_BEAUTIFUL_PRESET_NAME), Presets.makeLegacyBeautiful(), true, page),
				new PresetEntry(Component.translatable(RTFTranslationKeys.GUI_HUGE_BIOMES_PRESET_NAME), Presets.makeLegacyHugeBiomes(), true, page),
				new PresetEntry(Component.translatable(RTFTranslationKeys.GUI_LITE_PRESET_NAME), Presets.makeLegacyLite(), true, page),
				new PresetEntry(Component.translatable(RTFTranslationKeys.GUI_VANILLAISH_PRESET_NAME), Presets.makeLegacyVanillaish(), true, page));
		}

		public Component getName() {
			return this.name;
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
		
		public Path getPath() {
			return USER_PRESETS.path(this);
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
				USER_PRESETS.save(this, this.preset);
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
