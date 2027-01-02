package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.net.URI;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.apache.commons.io.file.PathUtils;
import org.jetbrains.annotations.Nullable;

import com.google.common.collect.ImmutableMap;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.datafixers.util.Pair;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.DataGenerator;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.WorldDataConfiguration;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraftSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.Datapacks;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache;

//FIXME pressing the create world screen before the pack is copied will fuck the game up (surprisingly noone seems to have run into this?)
public class PresetConfigScreen extends Screen {
	// The estimate takes about 14 seconds, so it waits until the seed, preset and options have stopped changing.
	private static final long ESTIMATE_DEBOUNCE_MILLIS = 800L;
	private CreateWorldScreen parent;
	private final EditorHydrology hydrology = new EditorHydrology(this);
	private final SettingsPanel settings = new SettingsPanel(this, this.hydrology);
	/** Null until the screen is first laid out, as it holds textures. */
	@Nullable
	private PreviewPanel preview;
	private EditorLayout layout;
	private EditorTabs tabs;
	private EditorFooter footer;
	/** Reads the presets there are; null for a screen that was given its preset (tests). */
	@Nullable
	private final PresetLibrary library;
	@Nullable
	private EditedPreset edited;
	// What the list of the presets shows as the one being edited.
	@Nullable
	private PresetEntry listed;
	private final FluvialPreviewCoordinator fluvialCoordinator;
	private final RealisticPublication realisticPublication;
	private final DatapackExport datapackExport;
	private final BiomeOverviewLoader biomeOverview;
	private final BiomeAuditView biomeCheck = new BiomeAuditView(biome -> BiomeMap.name(biome).getString());
	private FluvialDraftSource draftSource = RealisticPreparation::draft;
	private FluvialPreparationOptions fluvialPreparationOptions = FluvialPreparationOptions.DEFAULT;
	private RealisticPreparation realisticPreparation;
	private PreviewCacheClearing previewCacheClearing;
	private FluvialEstimateSession estimateSession;
	// Why Done could not save the preset, under the editor until Done is pressed again or another tab opens.
	@Nullable
	private Component saveFailure;
	private boolean resourcesClosed;
	private boolean resizing;
	private final PresetFiles presetFiles;
	// The Create World screen's editor state, which outlives this screen; null for a screen that owns its own (tests).
	@Nullable
	private final PresetEditorSession session;
	// The editor's own, which Create World gets with the datapack; and the one it has until then.
	private long seed, createWorldSeed;

	public PresetConfigScreen(CreateWorldScreen parent) {
		this(((DatapackApplicationBridge) parent).reterraforged$editorSession(), Util.backgroundExecutor(), (task) -> Minecraft.getInstance().execute(task));
		this.parent = parent;
		this.takeSeed(this.getSettings().options().seed());
		this.edit(this.library.find(this.session.openPreset));
	}

	private PresetConfigScreen(PresetEditorSession session, Executor background, Executor client) {
		this(session.coordinator(), background, client, null, PresetLibrary.USER_PRESETS, session, new PresetLibrary());
	}

	PresetConfigScreen(FluvialPreviewCoordinator fluvialCoordinator, Executor background, Executor client, @Nullable PresetEntry preset) {
		this(fluvialCoordinator, background, client, preset, PresetLibrary.USER_PRESETS);
	}

	PresetConfigScreen(FluvialPreviewCoordinator fluvialCoordinator, Executor background, Executor client, @Nullable PresetEntry preset, PresetFiles presetFiles) {
		this(fluvialCoordinator, background, client, preset, presetFiles, null);
	}

	PresetConfigScreen(FluvialPreviewCoordinator fluvialCoordinator, Executor background, Executor client, @Nullable PresetEntry preset, PresetFiles presetFiles,
		@Nullable PresetEditorSession session) {
		this(fluvialCoordinator, background, client, preset, presetFiles, session, null);
	}

	private PresetConfigScreen(FluvialPreviewCoordinator fluvialCoordinator, Executor background, Executor client, @Nullable PresetEntry preset, PresetFiles presetFiles,
		@Nullable PresetEditorSession session, @Nullable PresetLibrary library) {
		super(CommonComponents.EMPTY);
		this.library = library;
		this.fluvialCoordinator = fluvialCoordinator;
		this.realisticPublication = new RealisticPublication(background, client, new DatapackPublicationTransaction(fluvialCoordinator::stateRevision,
			() -> FluvialStartLabel.of(fluvialCoordinator.state(), fluvialCoordinator.hasResult())));
		this.datapackExport = new DatapackExport(background, client);
		fluvialCoordinator.holdStarts(this::writing);
		this.biomeOverview = new BiomeOverviewLoader(BiomeOverview::read, background, client);
		this.presetFiles = presetFiles;
		this.session = session;
		if (preset != null) this.edit(preset);
	}

	@Override
	protected void init() {
		if (this.preview == null) {
			this.preview = new PreviewPanel(this, this.hydrology, this.settings);
			this.fluvialCoordinator.setDrawnChangedListener(this.preview::drawnChanged);
		}
		this.layout = this.preview.layout(this.width, this.height);
		this.tabs = new EditorTabs(this.settings.open(), this.layout, this::openTab);
		this.addRenderableWidget(this.tabs.bar());
		this.addRenderableWidget(this.settings.init(this.minecraft, this.layout));
		this.preview.init(this.layout, this.font, this.resizing(), this::addRenderableWidget);
		this.footer = new EditorFooter(this.layout, this.font, this::onClose, this::donePressed, this.hydrology::whyNotDone, this.hydrology.action());
		this.footer.buttons().forEach(this::addRenderableWidget);
	}

	@Override
	public void setFocused(@Nullable GuiEventListener focused) {
		super.setFocused(focused);
		this.settings.focusMoved(focused);
	}

	/** Lays the editor out again, as one of its settings decides which controls there are. */
	void refresh() {
		this.rebuildWidgets();
	}

	private void openTab(EditorTab tab) {
		this.clearFailures();
		this.settings.show(tab);
		this.preview.tabChanged();
	}

	private void clearFailures() {
		this.realisticPublication.transaction().clearFailure();
		this.saveFailure = null;
	}

	/** Shows the page of the biome check, which comes back through {@link #reshow}. */
	void checkBiomes() {
		this.show(new BiomeAuditScreen(this, this.preview.audit(), this.biomeCheck));
	}

	/** A setting that the preview shows has been changed. */
	void mapEdited() {
		this.preview.changed();
	}

	/** A setting that only the computation reads has been changed. */
	void computationEdited() {
		if (this.preview == null) this.hydrology.updateDraft();
		else this.preview.computationChanged();
	}

	/** The open tab has a map of the biome mods now, or none any more. {@code arrived}: the mods had not been read before. */
	void biomeModsChanged(boolean arrived) {
		this.preview.biomeModsChanged(arrived);
	}

	PresetLibrary library() {
		return this.library;
	}

	/** What the settings read and write, and the preview shows. */
	Preset editedPreset() {
		return this.edited.preset();
	}

	/** Goes on with this preset. What has been changed in the one before is lost unless it has been saved. */
	void edit(PresetEntry preset) {
		this.clearFailures();
		this.edited = new EditedPreset(preset, this::copyName);
		this.listed = preset;
		this.rememberPreset();
		this.settings.presetChanged();
		if (this.preview == null) return;
		this.preview.presetChanged();
		// Otherwise the question about unsaved changes is on the screen, and this one is laid out when it comes back.
		if (this.minecraft.screen == this) this.refresh();
	}

	private String copyName(String name) {
		if (this.library == null) return PresetListPage.freeName(name, taken -> false);
		List<PresetEntry> presets = this.library.read(null).entries();
		return PresetListPage.freeName(name, taken -> PresetListPage.isTaken(taken, presets));
	}

	/**
	 * Opens the editor on the seed of Create World. As long as that has not changed, the editor goes on with the seed it was left with, for
	 * which a computed result may be waiting.
	 */
	void takeSeed(long createWorldSeed) {
		var unapplied = this.session == null ? null : this.session.unappliedSeed;
		this.createWorldSeed = createWorldSeed;
		this.seed = unapplied != null && unapplied.createWorld() == createWorldSeed ? unapplied.editor() : createWorldSeed;
	}

	private void rememberSeed() {
		if (this.session != null) this.session.unappliedSeed = this.seed == this.createWorldSeed ? null : new PresetEditorSession.UnappliedSeed(this.seed, this.createWorldSeed);
	}

	/** The next editor opens with the preset this one has open. */
	void rememberPreset() {
		if (this.session != null && this.edited != null) this.session.openPreset = this.presetKey();
	}

	/** The file of the preset being edited is another one than when its {@link #presetKey} was {@code before}. */
	void presetFileChanged(String before) {
		this.fluvialCoordinator.renamed(before, this.presetKey());
		this.rememberPreset();
	}

	/** What tells the preset being edited from the others; a shipped one and its unsaved copy have the same. */
	String presetKey() {
		return PresetLibrary.key(this.edited.stored());
	}

	/** The player has clicked a preset of the list. */
	void choose(PresetEntry preset) {
		if (preset == this.editedEntry() || this.locked()) return;
		this.leave(PresetExitGuard.Exit.SWITCH, () -> this.edit(preset));
	}

	/** A setting has been changed. With the first change the copy of a shipped preset takes its place in the list. */
	void presetEdited() {
		// World and computation settings can change without asking the map for a new picture.
		if (this.preview != null) this.preview.audit().invalidate();
		if (this.listed == null || !this.listed.isBuiltin()) return;
		PresetEntry entry = this.editedEntry();
		if (entry == this.listed) return;
		this.listed = entry;
		this.settings.presetsChanged();
	}

	@Override
	public void resize(Minecraft minecraft, int width, int height) {
		boolean wasResizing = this.resizing;
		this.resizing = true;
		try {
			super.resize(minecraft, width, height);
		} finally {
			this.resizing = wasResizing;
		}
	}

	/** Whether the editor is laid out again only because its size may have changed. */
	boolean resizing() {
		return this.resizing;
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return !this.locked();
	}

	// Escape, Cancel and every other close. Done closes through commitAndClose.
	@Override
	public void onClose() {
		if (this.writing()) {
			return;
		}
		this.leave(PresetExitGuard.Exit.CLOSE, this::closeNow);
	}

	private void closeNow() {
		if (this.writing()) {
			return;
		}
		this.clearFailures();
		this.rememberPreset();
		this.rememberSeed();
		if (this.estimateSession != null) {
			this.estimateSession.close();
		}
		if (!this.resourcesClosed) {
			this.resourcesClosed = true;
			this.fluvialCoordinator.holdStarts(() -> false);
			this.settings.close();
			if (this.preview != null) {
				this.fluvialCoordinator.setDrawnChangedListener(null);
				this.preview.close();
			}
			if (this.session != null) {
				// The result stays with Create World for the next editor and for Export on the preset list.
				this.session.editorClosed();
			} else {
				this.fluvialCoordinator.close();
				if (this.realisticPreparation != null) {
					this.realisticPreparation.close();
				}
			}
		}

		this.show(this.parent);
	}

	void donePressed() {
		if (this.locked()) return;
		this.clearFailures();
		PresetEntry entry = this.editedEntry();
		if (entry == null) {
			this.commitAndClose(null, null);
			return;
		}
		this.done(entry);
		// Before the next frame, as a second click can come first.
		if (this.footer != null && this.locked()) {
			this.lockControls(true);
			this.footer.update(true);
		}
	}

	private void lockControls(boolean locked) {
		this.tabs.setLocked(locked);
		this.settings.update(locked);
		this.preview.setLocked(locked);
	}

	// Done saves the preset it published without asking. A failed save keeps the editor open under the reason: Done tries
	// again, and Cancel asks whether to leave without saving.
	void commitAndClose(@Nullable PresetEntry entry, @Nullable Preset preset) {
		if (this.writing()) {
			return;
		}
		if (entry != null && preset != null
			&& PresetExitGuard.decide(PresetExitGuard.Exit.DONE, true, entry.differsFromSaved(preset), entry.isBuiltin()) == PresetExitGuard.Outcome.COMMIT
			&& !this.save(entry, preset)) {
			// A publication may have shown the game's datapack screens in the meantime.
			if (this.minecraft == null || this.minecraft.screen != this) this.reshow();
			return;
		}
		this.closeNow();
	}

	/** The entry being edited: that of a shipped preset as long as nothing in it is changed. */
	@Nullable
	PresetEntry editedEntry() {
		return this.edited == null ? null : this.edited.entry();
	}

	private void leave(PresetExitGuard.Exit exit, Runnable leave) {
		PresetEntry entry = this.editedEntry();
		boolean editing = entry != null;
		PresetExitGuard.Outcome outcome = PresetExitGuard.decide(exit, editing, editing && entry.isDirty(), editing && entry.isBuiltin());
		if (outcome == PresetExitGuard.Outcome.ASK) {
			this.openExitDialog(new PresetExitScreen.Request(Component.literal(entry.getName().getString()), (choice) -> this.exitChosen(choice, exit, entry, leave)));
		} else {
			leave.run();
		}
	}

	private void exitChosen(PresetExitGuard.Choice choice, PresetExitGuard.Exit exit, PresetEntry entry, Runnable leave) {
		if (PresetExitGuard.resolve(choice, () -> this.save(entry, entry.getPreset())) == PresetExitGuard.Resolution.STAY) {
			this.reshow();
			return;
		}
		leave.run();
		if (exit != PresetExitGuard.Exit.CLOSE) {
			// This screen replaces the dialog, with the other preset.
			this.show(this);
		}
	}

	boolean save(PresetEntry entry, Preset preset) {
		String before = this.edited == null ? null : this.presetKey();
		try {
			this.presetFiles.save(entry, preset);
			this.saveFailure = null;
			if (before != null) this.presetFileChanged(before);
			return true;
		} catch (IOException | RuntimeException failure) {
			RTFCommon.LOGGER.error("Failed to save preset {}", entry.getName().getString(), failure);
			this.saveFailure = Component.translatable(RTFTranslationKeys.GUI_PRESET_SAVE_FAILED_STAY, entry.getName().getString(), saveReason(failure));
			this.reportSaveFailure(entry, failure);
			return false;
		}
	}

	void reportSaveFailure(PresetEntry entry, Exception failure) {
		Toasts.notify(RTFTranslationKeys.GUI_PRESET_SAVE_FAILED, Component.literal(entry.getName().getString() + ": " + saveReason(failure).getString()),
			SystemToastId.PACK_LOAD_FAILURE, StatusTone.FAILED);
	}

	// A read-only or locked file names only its path; the player is told what that means.
	static Component saveReason(Exception failure) {
		return failure instanceof AccessDeniedException ? Component.translatable(RTFTranslationKeys.GUI_PRESET_SAVE_READ_ONLY) : Component.literal(reason(failure));
	}

	// The datapack of a preset without computed rivers could not be written or applied: the editor stays open and nothing is saved.
	private static void reportApplyFailure(PresetEntry entry, String reason) {
		Toasts.notify(RTFTranslationKeys.GUI_PRESET_APPLY_FAILED, Component.literal(entry.getName().getString() + ": " + reason), SystemToastId.PACK_LOAD_FAILURE,
			StatusTone.FAILED);
	}

	private static String reason(Exception failure) {
		return failure.getMessage() == null || failure.getMessage().isBlank() ? failure.toString() : failure.getMessage();
	}

	void openExitDialog(PresetExitScreen.Request request) {
		this.show(new PresetExitScreen(request));
	}

	// Coming back to the same preset lays the editor out again as a window resize does, so the preview and its result stay.
	void reshow() {
		boolean wasResizing = this.resizing;
		this.resizing = true;
		try {
			this.show(this);
		} finally {
			this.resizing = wasResizing;
		}
	}

	void show(@Nullable Screen screen) {
		this.minecraft.setScreen(screen);
	}

	/** While something is computed or written, no setting can change and the editor cannot be left, by any button or by Escape. */
	boolean locked() {
		return this.writing() || this.fluvialCoordinator.state().busy();
	}

	// Done's publication or the Export button's zip is being written off the client thread from this screen's result.
	private boolean writing() {
		return this.realisticPublication.busy() || this.datapackExport.busy();
	}

	/** What the biome settings show of the mods. */
	PreviewPanel preview() {
		return this.preview;
	}

	BiomeOverviewLoader biomeOverview() {
		return this.biomeOverview;
	}

	DatapackExport datapackExport() {
		return this.datapackExport;
	}

	RealisticPublication publication() {
		return this.realisticPublication;
	}

	@Override
	public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
		this.fluvialCoordinator.tick();
		this.tickEstimate();
		boolean locked = this.locked();
		this.lockControls(locked);
		this.preview.beginRenderPass(mouseX, mouseY);
		this.footer.update(locked);
		Component message = this.publicationStatus();
		var status = message == null ? null : PublicationStatusLine.fit(this.layout, message.getString(), this.font::width,
			RealisticRefusalScreen.locale(this.minecraft.getLanguageManager().getSelected()));
		this.settings.endAt(status == null ? this.height : status.listBottom());
		super.render(guiGraphics, mouseX, mouseY, partialTicks);
		this.preview.renderAround(guiGraphics, this.font, mouseX, mouseY);
		RenderSystem.enableBlend();
		guiGraphics.blit(Screen.FOOTER_SEPARATOR, 0, this.layout.footerY(), 0.0F, 0.0F, this.width, 2, 32, 2);
		RenderSystem.disableBlend();
		if (status != null) status.draw(guiGraphics, this.font, this.realisticPublication.transaction().busy());
	}

	// The header as Create World draws it, behind the same tabs.
	@Override
	protected void renderMenuBackground(GuiGraphics guiGraphics) {
		guiGraphics.blit(CreateWorldScreen.TAB_HEADER_BACKGROUND, 0, 0, 0.0F, 0.0F, this.width, EditorLayout.HEADER_HEIGHT, 16, 16);
		this.renderMenuBackground(guiGraphics, 0, EditorLayout.HEADER_HEIGHT, this.width, this.height);
	}

	/** The line under the editor: the publication's state or failure, else a save that failed. */
	@Nullable Component publicationStatus() {
		DatapackPublicationTransaction transaction = this.realisticPublication.transaction();
		transaction.clearFailureAfterPreviewChange();
		Component status = transaction.status();
		return status != null ? status : this.saveFailure;
	}

	public FluvialPreviewCoordinator fluvialCoordinator() {
		return this.fluvialCoordinator;
	}

	// The full-mode forecast of this editor; closing the editor cancels a run in progress.
	FluvialEstimateSession estimateSession() {
		if (this.estimateSession == null) {
			this.estimateSession = new FluvialEstimateSession(Util::getMillis, ESTIMATE_DEBOUNCE_MILLIS,
				failure -> RTFCommon.LOGGER.debug("The full-mode estimate failed", failure));
		}
		return this.estimateSession;
	}

	// Start is there on every tab, and it needs the check of the memory.
	private void tickEstimate() {
		if (this.estimateSession != null) this.estimateSession.tick(this.fluvialCoordinator.state().busy() || !this.hydrology.realistic());
	}

	// One preview store, service and executor for the editor, made when REALISTIC is first started.
	RealisticPreparation realisticPreparation() {
		if (this.session != null) {
			return this.session.preparation();
		}
		if (this.realisticPreparation == null) {
			this.realisticPreparation = new RealisticPreparation(RealisticPreparation.previewRoot(Minecraft.getInstance().gameDirectory.toPath()));
		}
		return this.realisticPreparation;
	}

	// The Clear action of the preview cache the editor's preparation stores into. Its store's pins are the cache's own,
	// so Clear keeps the files of the result on screen.
	PreviewCacheClearing previewCacheClearing() {
		if (this.previewCacheClearing == null) {
			Minecraft minecraft = Minecraft.getInstance();
			HydrologyPreviewCache cache = HydrologyPreviewCache.open(minecraft.gameDirectory.toPath());
			this.previewCacheClearing = new PreviewCacheClearing(cache::clear, Util.ioPool(), minecraft);
		}
		return this.previewCacheClearing;
	}

	// The fingerprints and anchor of a preset come with the REALISTIC settings; until then there is no draft and REALISTIC Done is refused.
	public void setFluvialDraftSource(FluvialDraftSource draftSource) {
		this.draftSource = draftSource;
	}

	/** Request-only options shared by draft updates, Start and Done. */
	public FluvialPreparationOptions fluvialPreparationOptions() {
		return this.session == null ? this.fluvialPreparationOptions : this.session.preparationOptions;
	}

	public void setFluvialPreparationOptions(FluvialPreparationOptions options) {
		java.util.Objects.requireNonNull(options);
		if (this.session == null) this.fluvialPreparationOptions = options;
		else this.session.preparationOptions = options;
		if (this.edited != null) this.computationEdited();
	}

	@Nullable
	FluvialDraft fluvialDraft(Preset preset, long seed) {
		var draft = this.draftSource.draft(preset, seed);
		return draft == null ? null : draft.withTimeBudgetSeconds(this.fluvialPreparationOptions().timeBudgetSeconds());
	}

	/** Done of the editor: publishes the preset as it is now. The publication saves it and closes the screen once Create World has loaded the datapack. */
	void done(PresetEntry entry) {
		Preset frozen = entry.getPreset().copy();
		long seed = this.seed();
		// Without computed rivers any seed will do. One that was not changed here stays in Create World as the player wrote it, or left it empty.
		DoneRouting.done(frozen, () -> this.publication().publishPreset(this.publicationHost(entry, frozen), seed == this.createWorldSeed ? null : seed), () -> {
			this.publication().publish(this.publicationHost(entry, frozen), this.fluvialCoordinator.readyResult(this.fluvialDraft(frozen, seed)), seed);
		});
	}

	RealisticPublication.Host publicationHost(PresetEntry entry, Preset frozen) {
		return new PublicationHost(entry, frozen, entry.getName().getString(), this.getSettings().worldgenLoadContext());
	}

	/** The seed that the previews show and the computation takes. Create World gets it only once it has loaded the datapack of Done. */
	void setSeed(long seed) {
		this.seed = seed;
	}

	/** Create World has loaded the datapack: the world is made with the seed the previews show. */
	void applySeed(long seed) {
		this.writeCreateWorldSeed(seed);
		this.createWorldSeed = seed;
		this.seed = seed;
	}

	void writeCreateWorldSeed(long seed) {
		writePublishedSeed(this.parent.getUiState(), this.parent.children(), seed);
	}

	public WorldCreationContext getSettings() {
		return this.parent.getUiState().getSettings();
	}

	private static RealisticPublication.PackSelection packs(PackRepository repository) {
		return new RealisticPublication.PackSelection() {
			@Override
			public void reload() {
				repository.reload();
			}

			@Override
			public Collection<String> selected() {
				return repository.getSelectedIds();
			}

			@Override
			public boolean add(String id) {
				return repository.addPack(id);
			}

			@Override
			public void select(Collection<String> ids) {
				repository.setSelected(ids);
			}
		};
	}

	/**
	 * The Export button: the same datapack, written off the client thread under one toast whose text changes when it is written
	 * (DatapackExport); the screen cannot be left meanwhile. A REALISTIC preset without its result fails here, before anything starts.
	 */
	void exportInBackground(Path outputPath, PresetEntry presetEntry, Runnable written) throws IOException {
		this.datapackExport.start(outputPath, this.datapackWriter(outputPath, presetEntry), this.exportNotice(), written);
	}

	DatapackExport.Notice exportNotice() {
		ToastComponent toasts = this.minecraft.getToasts();
		return ExportToast.notice(toasts);
	}

	// Writes the preset's datapack to the path, with all it needs from this screen taken now. With REALISTIC on, the zip carries the
	// current result's bundle; without one nothing is written.
	DatapackExport.Writer datapackWriter(Path outputPath, PresetEntry presetEntry) throws IOException {
		Preset frozen = presetEntry.getPreset().copy();
		String name = presetEntry.getName().getString();
		RegistryAccess registryAccess = this.getSettings().worldgenLoadContext();
		if (frozen.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			return () -> writePresetDatapack(outputPath, frozen, name, registryAccess);
		}
		FluvialResult result = this.exportableResult(frozen, this.seed());
		if (result == null) {
			throw new IOException(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_EXPORT_NEEDS_RESULT,
				FluvialStartLabel.of(this.fluvialCoordinator.state(), this.fluvialCoordinator.hasResult())).getString());
		}
		PublicationHost host = new PublicationHost(presetEntry, frozen, name, registryAccess);
		FluvialBundle bundle = result.bundle();
		return () -> writeRealistic(host, bundle, outputPath);
	}

	private static void writeRealistic(RealisticPublication.Host host, FluvialBundle bundle, Path outputPath) throws IOException {
		Path staged = DatapackZipPublication.stagedPath(outputPath);
		try {
			RealisticPublication.writeZip(host, bundle, staged);
			DatapackZipPublication.commit(DatapackZipPublication.install(staged, outputPath));
		} finally {
			DatapackZipPublication.deleteIfExists(staged);
		}
		RTFCommon.LOGGER.info("Exported REALISTIC datapack to {}", outputPath);
	}

	/**
	 * The result Export writes for this preset: the one computed for exactly it, whether the editor was left by Escape, Cancel,
	 * Done or for another preset since, and whatever the editor drew last. Null once Create World closed, or for settings never computed.
	 */
	@Nullable
	FluvialResult exportableResult(Preset preset, long seed) {
		return this.fluvialCoordinator.resultFor(this.fluvialDraft(preset, seed));
	}

	long seed() {
		return this.seed;
	}

	// The zip is built under a staged name and installed in one step, so a failure leaves the previous datapack in place.
	private static void writePresetDatapack(Path outputPath, Preset preset, String presetName, RegistryAccess registryAccess) throws IOException {
		Path datagenPath = Files.createTempDirectory("datagen-target-");
		Path staged = DatapackZipPublication.stagedPath(outputPath);
		try {
			Path datagenOutputPath = datagenPath.resolve("output");
			DataGenerator dataGenerator = Datapacks.makePreset(preset, registryAccess, datagenPath, datagenOutputPath, presetName);
			dataGenerator.run();
			copyToZip(datagenOutputPath, staged);
			DatapackZipPublication.commit(DatapackZipPublication.install(staged, outputPath));
		} finally {
			DatapackZipPublication.deleteIfExists(staged);
			try {
				PathUtils.deleteDirectory(datagenPath);
			} catch (IOException cleanup) {
				RTFCommon.LOGGER.warn("Failed to delete temporary datagen directory {}", datagenPath, cleanup);
			}
		}
		RTFCommon.LOGGER.info("Exported datapack to {}", outputPath);
	}
	
	public static void writePublishedSeed(WorldCreationUiState state, List<? extends GuiEventListener> screenChildren, long seed) {
		String text = Long.toString(seed);
		// Returning to an initialized Create World screen repositions its existing tabs, including inactive ones.
		for (GuiEventListener child : screenChildren) {
			if (child instanceof TabNavigationBar tabs) {
				for (GuiEventListener button : tabs.children()) {
					if (button instanceof TabButton tab) {
						tab.tab().visitChildren(widget -> {
							if (widget instanceof EditBox box && box.getMessage().getContents() instanceof TranslatableContents label
								&& label.getKey().equals("selectWorld.enterSeed") && !text.equals(box.getValue())) {
								box.setValue(text);
							}
						});
					}
				}
			}
		}
		// Vanilla's box normally updates the model through its responder; the model also works without the widget.
		if (!text.equals(state.getSeed()) || state.getSettings().options().seed() != seed) {
			state.setSeed(text);
		}
	}

	private final class PublicationHost implements RealisticPublication.Host {
		private final PresetEntry entry;
		private final Preset preset;
		private final String name;
		private final RegistryAccess registryAccess;
		private Pair<Path, PackRepository> selection;

		PublicationHost(PresetEntry entry, Preset preset, String name, RegistryAccess registryAccess) {
			this.entry = entry;
			this.preset = preset;
			this.name = name;
			this.registryAccess = registryAccess;
		}

		private Pair<Path, PackRepository> selection() {
			if (this.selection == null) {
				this.selection = PresetConfigScreen.this.parent.getDataPackSelectionSettings(PresetConfigScreen.this.getSettings().dataConfiguration());
			}
			return this.selection;
		}

		@Override
		public Path datapackDirectory() {
			return this.selection().getFirst();
		}

		@Override
		public RealisticPublication.PackSelection packs() {
			return PresetConfigScreen.packs(this.selection().getSecond());
		}

		@Override
		public void writePresetDatapack(Path directory) throws IOException {
			Datapacks.makePreset(this.preset, this.registryAccess, directory.getParent(), directory, this.name).run();
		}

		@Override
		public void apply(boolean forceReload, Consumer<Throwable> completion) {
			DatapackApplicationBridge bridge = (DatapackApplicationBridge) PresetConfigScreen.this.parent;
			AtomicBoolean reported = new AtomicBoolean();
			Consumer<Throwable> once = (failure) -> {
				if (reported.compareAndSet(false, true)) {
					completion.accept(failure);
				}
			};
			// Vanilla calls this only when the player leaves the reload without applying (declined confirmation, back after a failure).
			Consumer<WorldDataConfiguration> abandoned = (configuration) -> {
				bridge.reterraforged$clearDatapackApplicationListener();
				once.accept(new IllegalStateException("The datapack was not applied"));
			};
			bridge.reterraforged$setDatapackApplicationListener(once);
			try {
				PackRepository repository = this.selection().getSecond();
				if (forceReload) {
					bridge.reterraforged$reloadSelectedDataPacks(repository, abandoned);
				} else {
					PresetConfigScreen.this.parent.tryApplyNewDataPacks(repository, false, abandoned);
				}
			} catch (RuntimeException failure) {
				bridge.reterraforged$clearDatapackApplicationListener();
				throw failure;
			}
		}

		@Override
		public void writeSeed(long seed) {
			PresetConfigScreen.this.applySeed(seed);
		}

		@Override
		public void showFailure(String message, boolean notReady) {
			if (PresetConfigScreen.this.minecraft.screen != PresetConfigScreen.this) {
				PresetConfigScreen.this.minecraft.setScreen(PresetConfigScreen.this);
			}
			if (this.preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
				reportApplyFailure(this.entry, message);
				return;
			}
			Component description = PresetConfigScreen.this.realisticPublication.transaction().status();
			Toasts.notify(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED, description, SystemToastId.PACK_LOAD_FAILURE, StatusTone.FAILED);
		}

		@Override
		public void close() {
			PresetConfigScreen.this.commitAndClose(this.entry, this.preset);
		}
	}

	private static void copyToZip(Path input, Path output) throws IOException {
		Map<String, String> env = ImmutableMap.of("create", "true");
	    URI uri = URI.create("jar:" + output.toUri());
	    try (FileSystem fs = FileSystems.newFileSystem(uri, env)) {
	        PathUtils.copyDirectory(input, fs.getPath("/"), StandardCopyOption.REPLACE_EXISTING);
	    }
	}
}
