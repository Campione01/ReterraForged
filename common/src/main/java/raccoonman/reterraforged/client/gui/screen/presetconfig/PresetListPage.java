package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.LinkOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import org.apache.commons.compress.utils.FileNameUtils;
import org.jetbrains.annotations.Nullable;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DataResult.Error;
import com.mojang.serialization.JsonOps;

import io.netty.util.internal.StringUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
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
import raccoonman.reterraforged.platform.ConfigUtil;

class PresetListPage extends BisectedPage<PresetConfigScreen, PresetEntry, AbstractWidget> {
	private static final Path PRESET_PATH = ConfigUtil.rtf("presets");
	private static final Path LEGACY_PRESET_PATH = ConfigUtil.legacy("presets");
	private static final PresetFiles USER_PRESETS = new PresetFiles(() -> PRESET_PATH, PresetFiles.DISK);
	private static final Path EXPORT_PATH = ConfigUtil.rtf("exports");
	private static final TypeAdapter<JsonElement> JSON = new Gson().getAdapter(JsonElement.class);

	private final List<String> skipped = new ArrayList<>();
	private EditBox input;
	private Button createPreset;
	private Button deletePreset;
	private Button exportAsDatapack;
	private Button copyPreset;
	private Button renamePreset;
	private Button openPresetFolder;
	private Button openExportFolder;
	@Nullable
	private PresetEntry renameTarget;
	
	public PresetListPage(PresetConfigScreen screen) {
		super(screen);
		
		try {
			Files.createDirectories(PRESET_PATH);
			Files.createDirectories(EXPORT_PATH);
		} catch (IOException | SecurityException failure) {
			RTFCommon.LOGGER.warn("Could not initialize preset directories", failure);
		}
	}

	@Override
	public Component title() {
		return Component.translatable(RTFTranslationKeys.GUI_SELECT_PRESET_TITLE);
	}

	@Override
	public void init() {
		super.init();
		
		this.input = PresetWidgets.createEditBox(Minecraft.getInstance().font, (text) -> {
			boolean isValid = this.isValidPresetName(text);
			final int white = 14737632;
			final int red = 0xFFFF3F30;
			this.createPreset.active = isValid;
			this.input.setTextColor(isValid ? white : red);
		}, Component.translatable(RTFTranslationKeys.GUI_INPUT_PROMPT).withStyle(ChatFormatting.DARK_GRAY));
		this.input.setMaxLength(64);
		this.createPreset = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_CREATE, this::createOrRenamePreset);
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
		this.renamePreset = PresetWidgets.createThrowingButton(RTFTranslationKeys.GUI_BUTTON_RENAME, this::beginRename);
		this.renamePreset.setTooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_RENAME)));
		this.renamePreset.active = false;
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
			this.screen.exportAsDatapack(path, preset);
			this.rebuildPresets();
			
			Toasts.notify(RTFTranslationKeys.GUI_BUTTON_EXPORT_SUCCESS, Component.literal(path.toString()), SystemToastId.WORLD_BACKUP);
		});

		this.right.addWidget(this.input);
		this.right.addWidget(this.createPreset);
		this.right.addWidget(this.copyPreset);
		this.right.addWidget(this.renamePreset);
		this.right.addWidget(this.deletePreset);
		this.right.addWidget(this.openPresetFolder);
		this.right.addWidget(this.openExportFolder);
		this.right.addWidget(this.exportAsDatapack);
		
		this.left.setRenderSelected(true);
		
		this.rebuildPresets();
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
		return Optional.ofNullable(this.left).map(WidgetList::getSelected).map(Entry::getWidget).filter(PresetEntry.class::isInstance)
			.map(PresetEntry.class::cast).map(entry -> {
				if (!entry.isBuiltin()) return new WorldSettingsPage(this.screen, entry);
				String name = this.findUniqueCopyName(copyBaseName(entry.getName().getString()));
				PresetEntry copy = new PresetEntry(Component.literal(name), entry.getPreset().copy(), false, this);
				try {
					copy.save();
					this.rebuildPresets(name);
					return new WorldSettingsPage(this.screen, copy);
				} catch (IOException failure) {
					RTFCommon.LOGGER.error("Failed to create editable preset copy from template {}", entry.getName().getString(), failure);
					return null;
				}
			});
	}
	
	@Override
	public boolean onDone() {
		Entry<PresetEntry> selected = this.left.getSelected();
		if(selected != null) {
			return this.screen.done(selected.getWidget());
		}
		return true;
	}
	
	private void createOrRenamePreset() throws IOException {
		if (!this.isValidPresetName(this.input.getValue())) throw new IOException("Invalid or conflicting preset name");
		if (this.renameTarget == null) {
			new PresetEntry(Component.literal(this.input.getValue()), Presets.makeNewPreset(), false, this).save();
		} else {
			this.renameTarget.rename(this.input.getValue());
		}
		this.renameTarget = null;
		this.createPreset.setMessage(Component.translatable(RTFTranslationKeys.GUI_BUTTON_CREATE));
		this.rebuildPresets();
		this.input.setValue(StringUtil.EMPTY_STRING);
	}

	private void beginRename() {
		Entry<PresetEntry> selected = this.left.getSelected();
		if (selected == null || selected.getWidget().isBuiltin()) return;
		this.renameTarget = selected.getWidget();
		prefillRename(this.input, this.renameTarget);
		this.createPreset.setMessage(Component.translatable(RTFTranslationKeys.GUI_BUTTON_RENAME));
	}

	static void prefillRename(EditBox input, PresetEntry target) {
		String name = target.getName().getString();
		// Imported filenames can exceed the normal edit limit. Never silently cut off their suffix.
		input.setMaxLength(Math.max(64, name.length()));
		input.setValue(name);
	}

	private void selectPreset(@Nullable PresetEntry entry) {
		if (this.renameTarget != null && this.renameTarget != entry) {
			this.renameTarget = null;
			this.createPreset.setMessage(Component.translatable(RTFTranslationKeys.GUI_BUTTON_CREATE));
			this.input.setValue("");
		}
		boolean active = entry != null;
		this.screen.doneButton.active = active;
		this.copyPreset.active = active;
		this.renamePreset.active = active && !entry.isBuiltin();
		this.deletePreset.active = active && !entry.isBuiltin();
		this.exportAsDatapack.active = active;
		this.screen.nextButton.active = active;
	}
	
	private void rebuildPresets() {
		this.rebuildPresets(null);
	}

	private void rebuildPresets(@Nullable String selectName) {
		this.selectPreset(null);
		
		List<PresetEntry> entries = new ArrayList<>();
		this.skipped.clear();
		try {
			entries.addAll(loadPresets(PRESET_PATH, this));
		} catch (IOException | UncheckedIOException | SecurityException failure) {
			RTFCommon.LOGGER.warn("Could not list preset directory {}; showing built-ins only", PRESET_PATH, failure);
			this.skipped.add(failure.toString());
		}
		this.openPresetFolder.setMessage(Component.translatable(RTFTranslationKeys.GUI_BUTTON_OPEN_PRESET_FOLDER)
			.append(this.skipped.isEmpty() ? "" : " ⚠ " + this.skipped.size()));
		this.openPresetFolder.setTooltip(this.skipped.isEmpty() ? null : Tooltips.create(Component.literal(
			String.join("\n", this.skipped.subList(0, Math.min(3, this.skipped.size()))))));
		entries.addAll(PresetEntry.builtins(this));
		this.left.setEntries(entries.stream().map(WidgetList.Entry::new).toList());
		if (selectName != null) {
			this.left.children().stream()
				.filter(entry -> entry.getWidget() instanceof PresetEntry preset && !preset.isBuiltin()
					&& preset.getName().getString().equalsIgnoreCase(selectName))
				.findFirst().ifPresent(entry -> {
					this.left.setSelected(entry);
					this.selectPreset((PresetEntry) entry.getWidget());
				});
		}
	}

	static String copyBaseName(String displayName) {
		String safe = displayName.replaceAll("[^A-Za-z0-9 _()\\-]", "").trim();
		return safe.isEmpty() ? "Preset" : safe;
	}

	static String uniqueCopyName(String baseName, java.util.function.Predicate<String> occupied) {
		String candidate = baseName;
		for (int suffix = 1; occupied.test(candidate); suffix++) {
			candidate = baseName + " (" + suffix + ")";
		}
		return candidate;
	}

	private String findUniqueCopyName(String baseName) {
		return uniqueCopyName(baseName, name -> this.hasPresetWithName(name)
			|| Files.exists(PRESET_PATH.resolve(name + ".json"), LinkOption.NOFOLLOW_LINKS)
			|| Files.exists(LEGACY_PRESET_PATH.resolve(name + ".json"), LinkOption.NOFOLLOW_LINKS));
	}
	
	private boolean isValidPresetName(String text) {
		return PresetFiles.validName(text) && !this.hasPresetWithName(text)
			&& (!Files.exists(PRESET_PATH.resolve(text + ".json"), LinkOption.NOFOLLOW_LINKS) || this.renameTarget != null && this.renameTarget.getName().getString().equalsIgnoreCase(text));
	}

	private boolean hasPresetWithName(String name) {
		return this.left.children().stream().filter((entry) -> entry.getWidget() != this.renameTarget)
			.anyMatch((entry) -> entry.getWidget().getName().getString().equalsIgnoreCase(name));
	}
	
	/**
	 * Reads only current-format JSON preset files. A bad file is isolated so one broken entry cannot hide the other presets.
	 * Directory access errors still propagate because the directory itself could not be inspected.
	 */
	static List<PresetEntry> loadPresets(Path path, @Nullable PresetListPage page) throws IOException {
		List<PresetEntry> presets = new ArrayList<>();
		if(!Files.exists(path)) {
			return presets;
		}
		try(Stream<Path> files = Files.list(path)) {
			files.filter(PresetListPage::isJsonPreset)
				.filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
				.forEach(presetPath -> loadPreset(presetPath, page, presets));
		}
		presets.sort(Comparator.comparingLong((PresetEntry entry) -> entry.modifiedMillis).reversed()
			.thenComparing(entry -> entry.getPath().getFileName().toString()));
		return presets;
	}

	private static boolean isJsonPreset(Path path) {
		String name = path.getFileName().toString();
		return name.toLowerCase(Locale.ROOT).endsWith(".json");
	}

	private static void loadPreset(Path presetPath, @Nullable PresetListPage page, List<PresetEntry> presets) {
		try (JsonReader reader = new JsonReader(Files.newBufferedReader(presetPath))) {
			String base = FileNameUtils.getBaseName(presetPath.toString());
			// JsonParser.parseReader implicitly enables lenient syntax. Require one strict JSON document.
			JsonElement json = JSON.read(reader);
			if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing data after preset JSON");
			DataResult<Preset> result = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json);
			Preset preset = result.result().orElseThrow(() -> new IOException(
				result.error().map(Error::message).orElse("The preset codec returned no value")));
			PresetEntry entry = new PresetEntry(Component.literal(base), preset, false, page);
			entry.setSourcePath(presetPath);
			try {
				entry.setLastModified(Files.getLastModifiedTime(presetPath).toMillis());
			} catch (IOException metadataFailure) {
				RTFCommon.LOGGER.debug("Could not read last-modified time for preset {}", presetPath, metadataFailure);
			}
			presets.add(entry);
		} catch(IOException | RuntimeException failure) {
			String reason = failure.getMessage() == null || failure.getMessage().isBlank()
				? failure.getClass().getSimpleName()
				: failure.getMessage();
			RTFCommon.LOGGER.warn("Skipping preset file {}: {}", presetPath, reason);
			if (page != null) {
				String summary = reason.length() > 160 ? reason.substring(0, 160) + "…" : reason;
				page.skipped.add(presetPath.getFileName() + ": " + summary);
			}
		}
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
		private Path sourcePath;
		// The codec form of the preset as it was last read or written; null when it could not be encoded.
		@Nullable
		private JsonElement saved;
		
		public PresetEntry(Component name, Preset preset, boolean builtin, OnPress onPress) {
			super(-1, -1, -1, -1, onPress, PresetCategory.of(builtin).style(name));
			
			this.name = PresetCategory.of(builtin).style(name);
			this.preset = preset;
			this.builtin = builtin;
			this.saved = encodeOrNull(preset);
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
			return this.sourcePath == null ? USER_PRESETS.path(this) : this.sourcePath;
		}

		@Nullable
		Path sourcePath() {
			return this.sourcePath;
		}

		void setSourcePath(Path sourcePath) {
			this.sourcePath = sourcePath;
		}

		void rename(String newName) throws IOException {
			USER_PRESETS.rename(this, newName);
			this.name = PresetCategory.USER.style(Component.literal(newName));
			this.sourcePath = this.sourcePath == null
				? USER_PRESETS.path(this)
				: this.sourcePath.resolveSibling(newName + ".json");
		}

		private long modifiedMillis = Long.MIN_VALUE;

		void setLastModified(long modifiedMillis) {
			this.modifiedMillis = modifiedMillis;
			String timestamp = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(Locale.getDefault())
				.withZone(java.time.ZoneId.systemDefault()).format(Instant.ofEpochMilli(modifiedMillis));
			this.setTooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_PRESET_LAST_MODIFIED, timestamp)));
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
