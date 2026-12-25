package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.net.URI;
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
import com.mojang.datafixers.util.Pair;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.DataGenerator;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.WorldDataConfiguration;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraftSource;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.Datapacks;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache;

//FIXME pressing the create world screen before the pack is copied will fuck the game up (surprisingly noone seems to have run into this?)
public class PresetConfigScreen extends LinkedPageScreen {
	private CreateWorldScreen parent;
	private int[] previewPixels;
	private int[] preview3DPixels;
	private int preview3DWidth;
	private int preview3DHeight;
	private final FluvialPreviewCoordinator fluvialCoordinator;
	private final RealisticPublication realisticPublication;
	private FluvialDraftSource draftSource = RealisticPreparation::draft;
	private RealisticPreparation realisticPreparation;
	private PreviewCacheClearing previewCacheClearing;
	private Object lastAnnouncedFluvialFailure;
	private boolean resourcesClosed;
	private boolean resizing;
	private final PresetFiles presetFiles;

	public PresetConfigScreen(CreateWorldScreen parent) {
		this(new FluvialPreviewCoordinator((task) -> Minecraft.getInstance().execute(task), Util::getMillis),
			Util.backgroundExecutor(), (task) -> Minecraft.getInstance().execute(task), null);
		this.parent = parent;
		this.currentPage = new PresetListPage(this);
	}

	PresetConfigScreen(FluvialPreviewCoordinator fluvialCoordinator, Executor background, Executor client, @Nullable Page page) {
		this(fluvialCoordinator, background, client, page, new PresetFiles(PresetListPage::presetDirectory, PresetFiles.DISK));
	}

	PresetConfigScreen(FluvialPreviewCoordinator fluvialCoordinator, Executor background, Executor client, @Nullable Page page, PresetFiles presetFiles) {
		this.fluvialCoordinator = fluvialCoordinator;
		this.realisticPublication = new RealisticPublication(background, client, new DatapackPublicationTransaction(fluvialCoordinator::stateRevision));
		this.currentPage = page;
		this.presetFiles = presetFiles;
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

	boolean resizing() {
		return this.resizing;
	}

	// Escape, Cancel and every other close. Done closes through closeAfterDone.
	@Override
	public void onClose() {
		if (this.realisticPublication.busy()) {
			return;
		}
		this.leave(PresetExitGuard.Exit.CLOSE, this::closeNow);
	}

	private void closeNow() {
		if (this.realisticPublication.busy()) {
			return;
		}
		this.realisticPublication.transaction().clearFailure();
		super.onClose();
		if (!this.resourcesClosed) {
			this.resourcesClosed = true;
			this.fluvialCoordinator.close();
			if (this.realisticPreparation != null) {
				this.realisticPreparation.close();
			}
		}

		this.show(this.parent);
	}

	@Override
	protected void closeAfterDone() {
		PresetEntry entry = this.editedEntry();
		this.commitAndClose(entry, entry == null ? null : entry.getPreset());
	}

	// Done saves the preset it applied or published without asking; the editor closes as it did before, even when the save failed.
	void commitAndClose(@Nullable PresetEntry entry, @Nullable Preset preset) {
		if (this.realisticPublication.busy()) {
			return;
		}
		if (entry != null && preset != null
			&& PresetExitGuard.decide(PresetExitGuard.Exit.DONE, true, entry.differsFromSaved(preset), entry.isBuiltin()) == PresetExitGuard.Outcome.COMMIT) {
			this.save(entry, preset);
		}
		this.closeNow();
	}

	@Override
	public void setPage(Page page) {
		PresetExitGuard.Exit exit = this.currentPage instanceof PresetEditorPage && !(page instanceof PresetEditorPage)
			? PresetExitGuard.Exit.BACK : PresetExitGuard.Exit.PAGE;
		this.leave(exit, () -> this.turnPage(page));
	}

	private void turnPage(Page page) {
		if (page != this.currentPage) {
			this.preparePreviewPage(page);
			this.realisticPublication.transaction().clearFailure();
		}
		super.setPage(page);
	}

	@Nullable
	PresetEntry editedEntry() {
		return this.currentPage instanceof PresetEditorPage editor ? editor.preset : null;
	}

	private void leave(PresetExitGuard.Exit exit, Runnable leave) {
		PresetEntry entry = this.editedEntry();
		boolean editing = entry != null;
		PresetExitGuard.Outcome outcome = PresetExitGuard.decide(exit, editing, editing && entry.isDirty(), editing && entry.isBuiltin());
		if (outcome == PresetExitGuard.Outcome.ASK) {
			this.openExitDialog(new PresetExitScreen.Request(Component.literal(entry.getName().getString()), !entry.isBuiltin(),
				(choice) -> this.exitChosen(choice, exit, entry, leave)));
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
			// Back to the preset list: this screen, now on the list page, replaces the dialog.
			this.reshow();
		}
	}

	boolean save(PresetEntry entry, Preset preset) {
		try {
			this.presetFiles.save(entry, preset);
			return true;
		} catch (IOException | RuntimeException failure) {
			RTFCommon.LOGGER.error("Failed to save preset {}", entry.getName().getString(), failure);
			this.reportSaveFailure(entry, failure);
			return false;
		}
	}

	void reportSaveFailure(PresetEntry entry, Exception failure) {
		String reason = failure.getMessage() == null || failure.getMessage().isBlank() ? failure.toString() : failure.getMessage();
		Toasts.notify(RTFTranslationKeys.GUI_PRESET_SAVE_FAILED, Component.literal(entry.getName().getString() + ": " + reason), SystemToastId.PACK_LOAD_FAILURE);
	}

	void openExitDialog(PresetExitScreen.Request request) {
		this.show(new PresetExitScreen(request));
	}

	// Coming back from the dialog lays the page out again as a window resize does, so the previews and their results stay.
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

	@Override
	public boolean onDone() {
		this.realisticPublication.transaction().clearFailure();
		return super.onDone();
	}

	@Override
	protected boolean interactionLocked() {
		return this.realisticPublication.busy();
	}

	RealisticPublication publication() {
		return this.realisticPublication;
	}

	@Override
	public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
		this.fluvialCoordinator.tick();
		if (this.currentPage instanceof PresetEditorPage editor) {
			editor.beginRenderPass();
		}
		super.render(guiGraphics, mouseX, mouseY, partialTicks);
		var cancellation = this.fluvialCoordinator.takeCancellationOutcome();
		if (cancellation != null) {
			Component description = cancellation.previousResultShown() && this.currentPage instanceof PresetEditorPage
				? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CANCELLED_PREVIOUS) : null;
			Toasts.notify(RTFTranslationKeys.GUI_FLUVIAL_CANCELLED_TOAST, description, SystemToastId.WORLD_BACKUP);
		}
		DatapackPublicationTransaction transaction = this.realisticPublication.transaction();
		Component status = this.publicationStatus();
		if (status != null) {
			int color = transaction.state() == DatapackPublicationTransaction.State.FAILED ? 0xFF5555 : 0xFFFFFF;
			guiGraphics.drawCenteredString(this.font, status, this.width / 2, this.height - 38, color);
		}
	}

	@Nullable Component publicationStatus() {
		DatapackPublicationTransaction transaction = this.realisticPublication.transaction();
		transaction.clearFailureAfterPreviewChange();
		return transaction.status();
	}

	public FluvialPreviewCoordinator fluvialCoordinator() {
		return this.fluvialCoordinator;
	}

	// One preview store, service and executor for the editor, made when REALISTIC is first started.
	RealisticPreparation realisticPreparation() {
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

	Object lastAnnouncedFluvialFailure() {
		return this.lastAnnouncedFluvialFailure;
	}

	void setLastAnnouncedFluvialFailure(Object failure) {
		this.lastAnnouncedFluvialFailure = failure;
	}

	// The fingerprints and anchor of a preset come with the REALISTIC settings; until then there is no draft and REALISTIC Done is refused.
	public void setFluvialDraftSource(FluvialDraftSource draftSource) {
		this.draftSource = draftSource;
	}

	/** Done of the editor: whether the screen closes now. REALISTIC presets publish and close the screen themselves. */
	public boolean done(PresetEntry preset) {
		if (this.currentPage instanceof PresetEditorPage editor && !editor.isSeedInputCurrent()) {
			Toasts.notify(RTFTranslationKeys.GUI_WORLD_SEED_INVALID, Component.empty(), SystemToastId.PACK_LOAD_FAILURE);
			return false;
		}
		try {
			preset.getPreset().world().controlPoints.requireValid();
		} catch (IllegalArgumentException invalid) {
			Toasts.notify(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED, Component.literal(invalid.getMessage()), SystemToastId.PACK_LOAD_FAILURE);
			return false;
		}
		return DoneRouting.done(preset.getPreset(), () -> this.applyPreset(preset), () -> {
			this.publishRealistic(preset);
			return false;
		});
	}

	private void publishRealistic(PresetEntry entry) {
		long seed = this.getSettings().options().seed();
		Preset frozen = entry.getPreset().copy();
		PublicationHost host = new PublicationHost(entry, frozen, entry.getName().getString(), this.getSettings().worldgenLoadContext());
		this.publication().publish(host, this.fluvialCoordinator.readyResult(this.draftSource.draft(frozen, seed)), seed);
	}
	
	public <T extends GuiEventListener & Renderable & NarratableEntry> T addWidgetToScreen(T widget) {
		return this.addRenderableWidget(widget);
	}

	// Keep only the last painted images of this editor, never a different preset's terrain or live tiles.
	private void preparePreviewPage(Page page) {
		if (this.currentPage instanceof PresetEditorPage current && page instanceof PresetEditorPage next && current.preset == next.preset) {
			next.viewport = current.viewport;
			return;
		}
		this.previewPixels = null;
		this.preview3DPixels = null;
	}

	public int[] getPreviewPixels(int size) {
		return this.previewPixels != null && this.previewPixels.length == size ? this.previewPixels.clone() : null;
	}

	public void setPreviewPixels(int[] pixels) {
		this.previewPixels = pixels.clone();
	}

	public int[] getPreview3DPixels(int width, int height) {
		if (this.preview3DPixels == null || width <= 0 || height <= 0 || this.preview3DWidth <= 0 || this.preview3DHeight <= 0) return null;
		if (this.preview3DWidth == width && this.preview3DHeight == height) return this.preview3DPixels.clone();
		// Temporary background only; picking waits for a new tile and projection.
		int[] scaled = new int[width * height];
		for (int y = 0; y < height; y++) {
			int row = y * this.preview3DHeight / height * this.preview3DWidth;
			for (int x = 0; x < width; x++) {
				scaled[y * width + x] = this.preview3DPixels[row + x * this.preview3DWidth / width];
			}
		}
		return scaled;
	}

	public void setPreview3DPixels(int width, int height, int[] pixels) {
		if (pixels.length != width * height) {
			throw new IllegalArgumentException("3D preview pixel count does not match its dimensions");
		}
		this.preview3DWidth = width;
		this.preview3DHeight = height;
		this.preview3DPixels = pixels.clone();
	}
	
	void writeEditorSeed(long seed) {
		writePublishedSeed(this.parent.getUiState(), this.parent.children(), seed);
	}

	public void setSeed(long seed) {
		long previousSeed = this.getSettings().options().seed();
		this.writeEditorSeed(seed);
		if (this.currentPage instanceof PresetEditorPage editor) {
			editor.syncSeedInput(seed);
			if (previousSeed != seed) editor.worldSeedChanged();
		}
	}
	
	public WorldCreationContext getSettings() {
		return this.parent.getUiState().getSettings();
	}

	public void applyPreset(PresetEntry preset) throws IOException {		
		Pair<Path, PackRepository> path = this.parent.getDataPackSelectionSettings(this.parent.getUiState().getSettings().dataConfiguration());
		Path exportPath = path.getFirst().resolve("reterraforged-preset.zip");
		this.exportAsDatapack(exportPath, preset);
		PackRepository repository = path.getSecond();
		repository.reload();
		if(repository.addPack("file/" + exportPath.getFileName())) {
			this.parent.tryApplyNewDataPacks(repository, false, (data) -> {
			});
		}
	}
	
	// The Export button and applyPreset; with REALISTIC on the zip carries the current result's bundle, or nothing is written.
	public void exportAsDatapack(Path outputPath, PresetEntry presetEntry) throws IOException {
		if (presetEntry.getPreset().rivers().hydrologyMode == HydrologyMode.REALISTIC) {
			this.exportRealistic(outputPath, presetEntry);
			return;
		}
		this.exportPresetDatapack(outputPath, presetEntry);
	}

	private void exportRealistic(Path outputPath, PresetEntry presetEntry) throws IOException {
		if (this.currentPage instanceof PresetEditorPage editor && !editor.isSeedInputCurrent()) {
			throw new IOException(Component.translatable(RTFTranslationKeys.GUI_WORLD_SEED_INVALID).getString());
		}
		long seed = this.getSettings().options().seed();
		Preset frozen = presetEntry.getPreset().copy();
		FluvialResult result = this.fluvialCoordinator.readyResult(this.draftSource.draft(frozen, seed));
		if (result == null) {
			throw new IOException(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_EXPORT_NEEDS_RESULT).getString());
		}
		PublicationHost host = new PublicationHost(presetEntry, frozen, presetEntry.getName().getString(), this.getSettings().worldgenLoadContext());
		Path staged = DatapackZipPublication.stagedPath(outputPath);
		try {
			RealisticPublication.writeZip(host, result.bundle(), staged);
			DatapackZipPublication.commit(DatapackZipPublication.install(staged, outputPath));
		} finally {
			DatapackZipPublication.deleteIfExists(staged);
		}
		RTFCommon.LOGGER.info("Exported REALISTIC datapack to {}", outputPath);
	}

	private void exportPresetDatapack(Path outputPath, PresetEntry presetEntry) throws IOException {
		Path datagenPath = Files.createTempDirectory("datagen-target-");
		Path datagenOutputPath = datagenPath.resolve("output");
		
		RegistryAccess registryAccess = this.getSettings().worldgenLoadContext();

		Preset preset = presetEntry.getPreset();
		Component presetName = presetEntry.getName();
		
		DataGenerator dataGenerator = Datapacks.makePreset(preset, registryAccess, datagenPath, datagenOutputPath, presetName.getString());
		dataGenerator.run();
		copyToZip(datagenOutputPath, outputPath);
		PathUtils.deleteDirectory(datagenPath);
		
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

	// Reload success alone is not enough: a higher priority pack can supply a different preset.
	static void requireAppliedPreset(Preset frozen, @Nullable Preset applied) throws IOException {
		if (applied == null || applied.rivers().hydrologyMode != HydrologyMode.REALISTIC
			|| !PresetEntry.encode(frozen).equals(PresetEntry.encode(applied))) {
			throw new IOException("The active world preset after reload does not match the published REALISTIC preset");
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
			PackRepository repository = this.selection().getSecond();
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
					if (failure == null) {
						try {
							var loaded = PresetConfigScreen.this.getSettings().worldgenLoadContext();
							Preset active = loaded.lookup(RTFRegistries.PRESET).flatMap(presets -> presets.get(Preset.KEY))
								.map(holder -> holder.value()).orElse(null);
							requireAppliedPreset(this.preset, active);
						} catch (IOException | RuntimeException mismatch) {
							failure = mismatch;
						}
					}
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
			CreateWorldScreen parent = PresetConfigScreen.this.parent;
			writePublishedSeed(parent.getUiState(), parent.children(), seed);
		}

		@Override
		public void showFailure(String message, boolean notReady) {
			if (PresetConfigScreen.this.minecraft.screen != PresetConfigScreen.this) {
				PresetConfigScreen.this.minecraft.setScreen(PresetConfigScreen.this);
			}
			Component description = PresetConfigScreen.this.realisticPublication.transaction().status();
			Toasts.notify(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED, description, SystemToastId.PACK_LOAD_FAILURE);
		}

		@Override
		public void close() {
			PresetConfigScreen.this.commitAndClose(this.entry, this.preset);
		}
	}

	private static void copyToZip(Path input, Path output) {
		Map<String, String> env = ImmutableMap.of("create", "true");
	    URI uri = URI.create("jar:" + output.toUri());
	    try (FileSystem fs = FileSystems.newFileSystem(uri, env)) {
	        PathUtils.copyDirectory(input, fs.getPath("/"), StandardCopyOption.REPLACE_EXISTING);
	    } catch (IOException e) {
	        e.printStackTrace();
	    }
	}
}
