package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import com.google.common.collect.ImmutableList;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.biome.BiomeSource;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.page.BisectedPage;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.ValueButton;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

public abstract class PresetEditorPage extends BisectedPage<PresetConfigScreen, AbstractWidget, AbstractWidget> {
	private PreviewZoomSlider zoom;
	private PreviewZoomSlider zoom3D;
	PreviewViewport viewport = new PreviewViewport();
	private CycleButton<RenderMode> renderMode;
	private CycleButton<RenderMode> renderMode3D;
	private EditBox seed;
	private boolean invalidSeed;
	private Button randomSeed;
	private Preview preview;
	private Preview3D preview3D;
	private Button fitIsland;
	private final PreviewRevealLatch reveal = new PreviewRevealLatch();
	// Viewport requests while the player drags either preview; both follow the shared centre.
	private final ViewportRequests mapRequests = new ViewportRequests();
	private final ViewportRequests isometricRequests = new ViewportRequests();
	protected PresetEntry preset;

	public PresetEditorPage(PresetConfigScreen screen, PresetEntry preset) {
		super(screen);

		this.preset = preset;
	}

	protected final Optional<Page> previous(PresetEditorRoute route) {
		if (route == PresetEditorRoute.WORLD) {
			return Optional.of(new PresetListPage(this.screen));
		}
		return route.previous().map(this::createPage);
	}

	protected final Optional<Page> next(PresetEditorRoute route) {
		return route.next().map(this::createPage);
	}

	private Page createPage(PresetEditorRoute route) {
		return switch (route) {
			case WORLD -> new WorldSettingsPage(this.screen, this.preset);
			case SURFACE -> new SurfaceSettingsPage(this.screen, this.preset);
			case CAVE -> new CaveSettingsPage(this.screen, this.preset);
			case CLIMATE -> new ClimateSettingsPage(this.screen, this.preset);
			case TERRAIN -> new TerrainSettingsPage(this.screen, this.preset);
			case FAKE_WATER -> new FakeWaterBiomeSettingsPage(this.screen, this.preset);
			case ISLAND -> new IslandSettingsPage(this.screen, this.preset);
			case RIVER -> new RiverSettingsPage(this.screen, this.preset);
			case REALISTIC -> new RealisticHydrologySettingsPage(this.screen, this.preset);
			case REALISTIC_ADVANCED -> new RealisticAdvancedSettingsPage(this.screen, this.preset);
			case FILTER -> new FilterSettingsPage(this.screen, this.preset);
			case MISCELLANEOUS -> new MiscellaneousPage(this.screen, this.preset);
		};
	}

	protected void regenerate() {
		this.updateFluvialDraft();
		if (this.preview != null) {
			this.preview.regenerate();
		}
		if (this.preview3D != null) {
			this.preview3D.regenerate();
		}
	}

	@Override
	public void init() {
		super.init();
		boolean resize = this.screen.resizing();
		if (!resize) this.closePreviews();
		this.seed = null; // The new input is initialized from the current Create World model below.
		this.updateFluvialDraft();
		this.reveal.latch(this.fluvialCoordinator());
		this.screen.fluvialCoordinator().setDrawnChangedListener(() -> {
			this.updateFitAvailability();
			this.regenerate();
		});

		int startX = this.left.getColumnLeft();
		int totalWidth = (this.right.getColumnLeft() + this.right.getColumnWidth()) - startX;
		PreviewColumnsLayout layout = PreviewColumnsLayout.fit(this.screen.width, this.screen.height, startX, totalWidth,
			this.left.getColumnTop(), this.realisticPreset());

		this.right.setX(-9999);
		this.right.setColumnWidth(0);

		this.createPreviewControls();
		this.initLeftPreviewColumn(layout.left(), layout.size(), resize);
		this.initRightPreviewColumn(layout.right(), layout.size(), resize);

		this.left.setX(layout.settingsX());
		this.left.setColumnWidth(layout.settingsWidth());
	}

	private void createPreviewControls() {
		this.zoom = new PreviewZoomSlider(this.viewport, false, () -> {
			if (this.preview != null) this.preview.regenerate();
		});
		this.renderMode = PresetWidgets.createEnumCycle(ImmutableList.copyOf(RenderMode.values()), this.viewport.mapMode, RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, (button, value) -> {
			this.viewport.mapMode = value;
			this.preview.redraw();
		});
		this.zoom3D = new PreviewZoomSlider(this.viewport, true, () -> {
			if (this.preview3D != null) this.preview3D.regenerate();
		});
		this.renderMode3D = PresetWidgets.createEnumCycle(ImmutableList.copyOf(RenderMode.values()), this.viewport.isometricMode, RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, (button, value) -> {
			this.viewport.isometricMode = value;
			this.preview3D.redraw();
		});
		this.bindSeedInput(new EditBox(Minecraft.getInstance().font, -1, -1, -1, -1, CommonComponents.EMPTY));
		this.randomSeed = Button.builder(Component.literal("↻"), button -> this.screen.setSeed(java.util.concurrent.ThreadLocalRandom.current().nextLong()))
			.tooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_RANDOM_SEED)))
			.bounds(0, 0, 1, PreviewColumnsLayout.CONTROL_HEIGHT).build();
		this.fitIsland = Button.builder(Component.translatable(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND), (button) -> this.fitIsland()).bounds(0, 0, 1, 20).build();
		this.fitIsland.setTooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND)));
	}

	private void initLeftPreviewColumn(PreviewColumnsLayout.Column column, int width, boolean resize) {
		if (resize && this.preview != null) {
			this.preview.setX(column.x());
			this.preview.setY(column.previewY());
			this.preview.setSize(width, width);
			this.preview.dragging = false;
			this.preview.hoveredCoords = "";
		} else {
			this.preview = new Preview(column.x(), column.previewY(), width, width);
		}
		this.position(this.zoom, column.x(), column.controlY(0), width);
		this.position(this.renderMode, column.x(), column.controlY(1), width);
		this.screen.addWidgetToScreen(this.preview);
		this.screen.addWidgetToScreen(this.zoom);
		this.screen.addWidgetToScreen(this.renderMode);
	}

	private void initRightPreviewColumn(PreviewColumnsLayout.Column column, int width, boolean resize) {
		boolean reuse = resize && this.preview3D != null;
		if (reuse) {
			this.preview3D.setX(column.x());
			this.preview3D.setY(column.previewY());
			this.preview3D.setSize(width, width);
			this.preview3D.dragging = false;
			this.preview3D.hoveredCoords = "";
		} else {
			this.preview3D = new Preview3D(column.x(), column.previewY(), width, width);
		}
		this.position(this.seed, column.x(), column.controlY(0), Math.max(1, width - 34));
		this.position(this.randomSeed, column.x() + Math.max(1, width - 30), column.controlY(0), Math.min(30, width));
		this.position(this.zoom3D, column.x(), column.controlY(1), width);
		this.position(this.renderMode3D, column.x(), column.controlY(2), width);
		if (this.realisticPreset()) {
			this.position(this.fitIsland, column.x(), column.controlY(3), width);
			this.updateFitAvailability();
			this.screen.addWidgetToScreen(this.fitIsland);
		}
		this.screen.addWidgetToScreen(this.preview3D);
		this.screen.addWidgetToScreen(this.seed);
		this.screen.addWidgetToScreen(this.randomSeed);
		this.screen.addWidgetToScreen(this.zoom3D);
		this.screen.addWidgetToScreen(this.renderMode3D);
		this.preview.regenerate();
		this.preview3D.regenerate(reuse);
	}

	private void position(AbstractWidget widget, int x, int y, int width) {
		widget.setX(x);
		widget.setY(y);
		widget.setWidth(width);
		widget.setHeight(PreviewColumnsLayout.CONTROL_HEIGHT);
	}

	// Preview tiles run on the pool for contexts that only predict terrain, through the executor of their request. The overlay is
	// always passed explicitly: the overload without it would take the overlay of a running server level with an equal preset.
	static GeneratorContext makePreviewContext(Preset preset, HolderGetter<Noise> noises, long worldSeed, int tileSize, int batchCount, Executor executor, @Nullable FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeUncached(preset, noises, worldSeed, tileSize, 0, batchCount, overlay);
		context.generator.setExecutor(executor);
		return context;
	}

	// The overlay previews generate with: none unless a computed REALISTIC result is current or being published.
	@Nullable
	protected FluvialOverlay previewOverlay() {
		return this.screen.fluvialCoordinator().drawnOverlay();
	}

	// What a frame reports when it is shown: the identity of the overlay its context was built with.
	protected String previewOverlayIdentity() {
		return this.screen.fluvialCoordinator().drawnIdentity();
	}
	
	protected final boolean realisticPreset() {
		return this.preset.getPreset().rivers().hydrologyMode == HydrologyMode.REALISTIC;
	}

	// The current request identity of what the editor shows; changes of anything in the fingerprints make a READY result STALE.
	protected final void updateFluvialDraft() {
		Preset current = this.preset.getPreset();
		long seed = this.screen.getSettings().options().seed();
		this.screen.fluvialCoordinator().updateDraft(this.realisticPreset(), this.isSeedInputCurrent() ? RealisticPreparation.draft(current, seed) : null);
	}

	protected final FluvialPreviewCoordinator fluvialCoordinator() {
		return this.screen.fluvialCoordinator();
	}

	private CycleButton<SpawnType> spawnControl;

	final CycleButton<SpawnType> createSpawnControl(WorldSettings.Properties properties) {
		this.spawnControl = PresetWidgets.createCycle(SpawnType.values(), properties.spawnType, RTFTranslationKeys.GUI_BUTTON_SPAWN_TYPE, (button, value) -> {
			properties.spawnType = value;
			this.regenerate();
		});
		return this.spawnControl;
	}

	final boolean selectPreviewSpawn(int x, int z) {
		if (this.fluvialCoordinator().state().busy()) return false;
		Preset current = this.preset.getPreset();
		if (this.preview != null) this.viewport.pan(this.preview.centerX, this.preview.centerZ);
		if (this.spawnControl != null) this.spawnControl.setValue(SpawnType.USER_SELECTED);
		boolean realistic = selectSpawn(current, x, z, this::updateFluvialDraft, this::previewOverlayIdentity, () -> {
			if (this.preview != null) this.preview.regenerate();
			if (this.preview3D != null) this.preview3D.regenerate();
		});
		if (realistic) this.updateFitAvailability();
		if (this.preview != null) {
			this.preview.showsSpawnCenter = false;
			this.preview.updateSpawnLegend(current.world().properties);
		}
		return true;
	}

	static boolean selectSpawn(Preset preset, int x, int z, Runnable updateDraft, Supplier<String> drawnIdentity, Runnable redraw) {
		var spawn = preset.world().properties;
		boolean realistic = preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
		String before = realistic ? drawnIdentity.get() : null;
		spawn.spawnType = SpawnType.USER_SELECTED;
		spawn.spawnX = x;
		spawn.spawnZ = z;
		if (realistic) {
			updateDraft.run();
			if (!before.equals(drawnIdentity.get())) redraw.run();
		}
		return realistic;
	}

	private void reportFrameFailure(PreviewSession session, long generation, String identity, Throwable failure) {
		session.reportFailure(generation, failure, task -> Minecraft.getInstance().execute(task), cause -> {
			RTFCommon.LOGGER.error("Failed to generate preset preview", cause);
			var coordinator = this.fluvialCoordinator();
			if (identity.equals(coordinator.drawnIdentity())) {
				coordinator.frameFailed(cause.getMessage() == null ? cause.toString() : cause.getMessage());
			}
		});
	}

	void bindSeedInput(EditBox box) {
		this.seed = box;
		this.invalidSeed = false;
		// EditBox clips pasted text. Keep an overflow digit so a valid prefix cannot become the seed.
		box.setMaxLength(WorldSeedInput.MAX_LENGTH + 1);
		box.setFilter(value -> value.matches("-?\\d*"));
		box.setHint(Component.translatable(RTFTranslationKeys.GUI_BUTTON_SEED));
		// Merely opening the page should not convert the parent's blank or textual seed to a number.
		box.setValue(Long.toString(this.screen.getSettings().options().seed()));
		box.setResponder(this::seedEdited);
	}

	private void seedEdited(String text) {
		OptionalLong parsed = WorldSeedInput.parse(text);
		this.seed.setTextColor(parsed.isPresent() ? 0xFFFFFFFF : 0xFFFF5555);
		if (parsed.isPresent()) {
			boolean restored = this.invalidSeed && parsed.getAsLong() == this.screen.getSettings().options().seed();
			this.invalidSeed = false;
			this.screen.setSeed(parsed.getAsLong());
			if (restored) this.regenerate();
		} else {
			this.invalidSeed = true;
			this.screen.fluvialCoordinator().updateDraft(this.realisticPreset(), null);
			if (this.preview != null) this.preview.regenerate();
			if (this.preview3D != null) this.preview3D.regenerate();
		}
	}

	void syncSeedInput(long worldSeed) {
		if (this.seed != null) {
			String text = Long.toString(worldSeed);
			if (!text.equals(this.seed.getValue())) {
				this.seed.setValue(text);
			}
		}
	}

	void worldSeedChanged() {
		this.regenerate();
	}

	boolean isSeedInputCurrent() {
		if (this.seed == null) return true;
		OptionalLong parsed = WorldSeedInput.parse(this.seed.getValue());
		return parsed.isPresent() && parsed.getAsLong() == this.screen.getSettings().options().seed();
	}

	protected final void setSeedInputLocked(boolean locked) {
		if (this.seed != null) this.seed.active = !locked;
		if (this.randomSeed != null) this.randomSeed.active = !locked;
	}

	private void updateFitAvailability() {
		if (this.fitIsland != null) {
			var coordinator = this.fluvialCoordinator();
			FluvialResult drawn = coordinator.drawnResult();
			this.fitIsland.active = fitBox(drawn) != null && !coordinator.state().busy();
		}
	}

	// Start or Recompute: the preset and its noise lookup are frozen as the previews build them.
	protected final void startFluvial() {
		if (!this.isSeedInputCurrent()) return;
		this.updateFluvialDraft();
		WorldCreationContext settings = this.screen.getSettings();
		HolderLookup.Provider provider = this.preset.getPreset().buildPatch(settings.worldgenLoadContext());
		Preset frozen = provider.lookupOrThrow(RTFRegistries.PRESET).getOrThrow(Preset.KEY).value();
		HolderGetter<Noise> noises = provider.lookupOrThrow(RTFRegistries.NOISE);
		this.fluvialCoordinator().start(this.screen.realisticPreparation().computation(frozen, noises));
	}

	/** Whether this page covers its previews with the computation's status while there is no current result (the REALISTIC page). */
	protected boolean showsFluvialMask() {
		return false;
	}

	/** Before the screen draws its widgets: the 3D pane paints a waiting frame, then both panes take one reading of the state. */
	void beginRenderPass() {
		long now = Util.getMillis();
		if (this.preview != null && this.mapRequests.poll(now)) this.preview.regenerate();
		if (this.preview3D != null && this.isometricRequests.poll(now)) this.preview3D.regenerate();
		this.reveal.beginPass(() -> {
			if (this.preview3D != null) this.preview3D.paintPending();
		}, this.fluvialCoordinator());
	}

	final boolean navigatePreview(int button, Supplier<PreviewPan.Centre> pick) {
		return this.viewport.navigate(button, pick, () -> {
			if (this.preview == null) return;
			var properties = this.preset.getPreset().world().properties;
			PreviewPan.Centre view = properties.spawnType == SpawnType.USER_SELECTED
				? this.viewport.center(properties.spawnX, properties.spawnZ)
				: this.viewport.center(this.preview.spawnCenterX, this.preview.spawnCenterZ);
			this.preview.centerX = view.x();
			this.preview.centerZ = view.z();
			this.viewReleased();
		});
	}

	// The shared centre moved during a drag: both previews ask for the new viewport once the drag pauses.
	private void viewMoved() {
		long now = Util.getMillis();
		this.mapRequests.changed(now);
		this.isometricRequests.changed(now);
	}

	// The drag ended: the final viewport is submitted on the next render pass.
	private void viewReleased() {
		long now = Util.getMillis();
		this.mapRequests.released(now);
		this.isometricRequests.released(now);
	}

	// A frame of the current generation arrived, failed or needed no work.
	private void frameSettled(ViewportRequests requests, PreviewSession session, long generation) {
		if (session.isCurrent(generation)) requests.finished();
	}

	/** What Fit Island frames: island 0's sampling bounds, with its shore and guard band, else its owned box. */
	@Nullable
	static int[] fitBox(@Nullable FluvialResult result) {
		if (result == null) return null;
		int[] sampling = result.primarySamplingBox();
		return sampling != null ? sampling : result.primaryIslandBox();
	}

	// Centre both previews on island 0's sampling bounds, with a margin, beyond the normal zoom range when necessary.
	private void fitIsland() {
		int[] box = fitBox(this.fluvialCoordinator().drawnResult());
		if (box == null || this.preview == null) {
			return;
		}
		this.preview.centerX = (int) (((long) box[0] + box[2]) / 2);
		this.preview.centerZ = (int) (((long) box[1] + box[3]) / 2);
		this.viewport.pan(this.preview.centerX, this.preview.centerZ);
		FitIslandView.Choice choice = FitIslandView.choose(box);
		double sliderValue = (choice.zoom() - 1.0D) / 99.0D;
		this.zoom.setValue(sliderValue);
		this.zoom.applyValue();
		this.zoom3D.setValue(sliderValue);
		this.zoom3D.applyValue();
		this.viewport.mapFit.fit(choice);
		this.viewport.isometricFit.fit(choice);
		this.regenerate();
	}

	static final class PreviewZoomSlider extends Slider {
		private final FitIslandView fit;
		private final Runnable regenerate;

		PreviewZoomSlider(PreviewViewport viewport, boolean isometric, Runnable regenerate) {
			super(-1, -1, -1, -1, 68, 1, 100, Component.translatable(RTFTranslationKeys.GUI_SLIDER_ZOOM), Slider.Format.INT,
				(slider, value) -> {
					if (isometric) viewport.isometricZoom = value;
					else viewport.mapZoom = value;
					return value;
				});
			this.setValue(isometric ? viewport.isometricZoom : viewport.mapZoom);
			this.fit = isometric ? viewport.isometricFit : viewport.mapFit;
			this.regenerate = regenerate;
			this.setTooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_SLIDER_ZOOM)));
		}

		boolean scroll(double scrollY) {
			if (scrollY == 0) return false;
			double previous = this.getValue();
			this.setValue(Math.clamp(previous + Math.copySign(0.05D, scrollY), 0.0D, 1.0D));
			this.applyValue();
			this.manualZoom(previous);
			return true;
		}

		@Override
		public void onClick(double mouseX, double mouseY) {
			double previous = this.getValue();
			super.onClick(mouseX, mouseY);
			this.manualZoom(previous);
		}

		@Override
		protected void onDrag(double mouseX, double mouseY, double dx, double dy) {
			double previous = this.getValue();
			super.onDrag(mouseX, mouseY, dx, dy);
			this.manualZoom(previous);
		}

		@Override
		public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
			double previous = this.getValue();
			boolean consumed = super.keyPressed(keyCode, scanCode, modifiers);
			if (consumed && (keyCode == GLFW.GLFW_KEY_LEFT || keyCode == GLFW.GLFW_KEY_RIGHT)) this.manualZoom(previous);
			return consumed;
		}

		private void manualZoom(double previous) {
			// Vanilla skips its change callback at a clamped value, but the first zoom gesture still leaves Fit.
			if (this.fit.manualZoom() || this.getValue() != previous) this.regenerate.run();
		}
	}

	// The computation's status in place of a preview: progress while it runs, the state and any message otherwise.
	private boolean renderFluvialStatus(GuiGraphics guiGraphics, int x, int y, int width, int height) {
		FluvialPreviewCoordinator coordinator = this.fluvialCoordinator();
		this.announceFailure(coordinator);
		PreviewRevealLatch.Cover cover = this.reveal.cover(this.showsFluvialMask());
		if (cover == PreviewRevealLatch.Cover.NONE) {
			return false;
		}
		Font font = Minecraft.getInstance().font;
		FluvialPreviewState state = this.reveal.state();
		if (cover == PreviewRevealLatch.Cover.STATUS_LINE) {
			guiGraphics.drawString(font, Component.translatable(RTFTranslationKeys.fluvialStatus(state)), x + 4, y + 4, 0xFFFFFF55);
			return false;
		}
		guiGraphics.fill(x, y, x + width, y + height, 0xFF000000);
		List<FormattedCharSequence> title = font.split(Component.translatable(RTFTranslationKeys.fluvialStatus(state)), width - 8);
		int textColor = 0xFFFFFF;
		// Computing, cancelling and publishing all keep the bar and its details, read from the snapshot latched for this pass.
		if (this.reveal.showsProgress()) {
			FluvialProgressSnapshot progress = this.reveal.progress();
			FluvialProgressText text = FluvialProgressText.of(progress);
			var island = font.split(text.island(), width - 8);
			var stage = font.split(text.stage(), width - 8);
			var time = font.split(text.time(), width - 8);
			var layout = FluvialProgressLayout.fit(height, title.size(), stage.size(), island.size(), time.size());
			int barWidth = Math.max(1, width - 24);
			int barX = x + (width - barWidth) / 2;
			int barY = y + Math.round(layout.barY());
			guiGraphics.fill(barX, barY, barX + barWidth, barY + FluvialProgressLayout.BAR, 0xFF1D291D);
			int completed = (int) Math.round(barWidth * progress.totalProgress());
			if (completed > 0) guiGraphics.fill(barX, barY, barX + completed, barY + FluvialProgressLayout.BAR, 0xFF32CD32);
			int center = x + width / 2;
			float scale = layout.textScale();
			drawProgressLines(guiGraphics, font, title, center, y + layout.titleY(), scale, textColor);
			float detailY = y + layout.detailsY();
			if (layout.showIsland()) {
				detailY = drawProgressLines(guiGraphics, font, island, center, detailY, scale, 0xA0FFA0);
			}
			detailY = drawProgressLines(guiGraphics, font, stage, center, detailY, scale, 0xA0FFA0);
			if (layout.showTime()) drawProgressLines(guiGraphics, font, time, center, detailY, scale, 0xA0FFA0);
			return true;
		}
		List<FormattedCharSequence> lines = new ArrayList<>(title);
		if (state == FluvialPreviewState.FAILED || (state == FluvialPreviewState.STALE && !coordinator.error().isEmpty())) {
			lines.addAll(font.split(FluvialMessages.describe(coordinator.failure(), coordinator.error()), width - 8));
			textColor = 0xFF8080;
		}
		float scale = Math.min(1.0F, (float) Math.max(1, height - 8) / (Math.max(1, lines.size()) * FluvialProgressLayout.LINE));
		float textHeight = lines.size() * FluvialProgressLayout.LINE * scale;
		drawProgressLines(guiGraphics, font, lines, x + width / 2, y + (height - textHeight) / 2, scale, textColor);
		return true;
	}

	private static float drawProgressLines(GuiGraphics graphics, Font font, List<FormattedCharSequence> lines,
		int center, float y, float scale, int color) {
		PoseStack pose = graphics.pose();
		pose.pushPose();
		try {
			pose.translate(center, y, 0.0F);
			pose.scale(scale, scale, 1.0F);
			for (int i = 0; i < lines.size(); i++) {
				graphics.drawCenteredString(font, lines.get(i), 0, i * FluvialProgressLayout.LINE, color);
			}
		} finally {
			pose.popPose();
		}
		return y + lines.size() * FluvialProgressLayout.LINE * scale;
	}

	// Announce each failure once. The mask or the result can still display it after the toast disappears.
	private void announceFailure(FluvialPreviewCoordinator coordinator) {
		Throwable failure = coordinator.failure();
		String error = coordinator.error();
		if (error.isEmpty() || coordinator.state().busy()) {
			return;
		}
		Object token = failure != null ? failure : error;
		if (token == this.screen.lastAnnouncedFluvialFailure()) {
			return;
		}
		this.screen.setLastAnnouncedFluvialFailure(token);
		Toasts.notify(RTFTranslationKeys.fluvialStatus(FluvialPreviewState.FAILED), FluvialMessages.describe(failure, error), SystemToastId.PACK_LOAD_FAILURE);
	}

	// Leaving a page keeps its edits in memory; the screen saves them on Done or when the player chooses Save.
	@Override
	public void onClose() {
		super.onClose();
		this.screen.fluvialCoordinator().setDrawnChangedListener(null);
		this.closePreviews();
	}

	private void closePreviews() {
		this.mapRequests.reset();
		this.isometricRequests.reset();
		try {
			if (this.preview != null) this.preview.close();
		} catch (Exception e) {
			RTFCommon.LOGGER.error("Failed to release preset preview", e);
		}
		this.preview = null;
		try {
			if (this.preview3D != null) this.preview3D.close();
		} catch (Exception e) {
			RTFCommon.LOGGER.error("Failed to release preset preview", e);
		}
		this.preview3D = null;
	}

	@Override
	public boolean onDone() {
		return this.screen.done(this.preset);
	}

	private static void drawPreviewLegend(GuiGraphics graphics, Component[] labels, String[] values, int x, int previewBottom,
		int columnWidth, boolean rightAligned) {
		List<String> text = java.util.Arrays.stream(labels).map(Component::getString).toList();
		float scale = legendScale(text);
		int lineHeight = PreviewLegendLayout.LINE_HEIGHT;
		int availableWidth = PreviewLegendLayout.textWidth(columnWidth, scale);
		Font font = Minecraft.getInstance().font;
		int labelWidth = rightAligned ? 0 : PreviewLegendLayout.labelWidth(text, availableWidth, font::width);
		PoseStack pose = graphics.pose();
		pose.pushPose();
		try {
			float topOffset = PreviewLegendLayout.topOffset(PreviewColumnsLayout.LEGEND_HEIGHT, labels.length, scale);
			pose.translate(x + PreviewLegendLayout.INSET, previewBottom + topOffset, 0);
			pose.scale(scale, scale, 1);
			for (int i = 0; i < labels.length; i++) {
				int y = i * lineHeight;
				if (rightAligned) {
					var line = PreviewLegendLayout.fitRight(text.get(i), values[i], availableWidth, font::width);
					graphics.drawString(font, line.value(), line.valueX(), y, 0xFFFFFF);
					graphics.drawString(font, line.suffix(), line.suffixX(), y, 0xAAAAAA);
				} else {
					String label = PreviewLegendLayout.shorten(text.get(i), labelWidth, font::width);
					String value = PreviewLegendLayout.shorten(values[i], availableWidth - labelWidth, font::width);
					graphics.drawString(font, label, 0, y, 0xFFFFFF);
					graphics.drawString(font, value, labelWidth, y, 0xFFFFFF);
				}
			}
		} finally {
			pose.popPose();
		}
	}

	// The strip at the top of both previews: a held failure, or else the islands a READY result left to RTF's own terrain, or else
	// the islands its Start left for the world to compute.
	private void renderHeldFluvialFailure(GuiGraphics graphics, int x, int y, int width) {
		var coordinator = this.fluvialCoordinator();
		if (!this.reveal.realistic() || this.reveal.state() != FluvialPreviewState.READY) {
			return;
		}
		Font font = Minecraft.getInstance().font;
		if (coordinator.error().isEmpty()) {
			int tooLarge = tooLargeIslands(coordinator.drawnResult());
			if (tooLarge == 0) {
				Component deferred = deferredNotice(dispatch(coordinator.drawnResult()));
				if (deferred == null) return;
				Preview.renderStrip(graphics, font, deferred, 0xCC0C1418, 0xE0E8F0, x, y, width);
				return;
			}
			Preview.renderStrip(graphics, font, tooLargeNotice(tooLarge), 0xCC18180C, 0xFFFF55, x, y, width);
			return;
		}
		var message = FluvialMessages.describe(coordinator.failure(), coordinator.error());
		Preview.renderStrip(graphics, font, message, 0xCC180C0C, 0xFF8080, x, y, width);
	}

	// The legend entry for uncomputed ground, in the preview's lower left corner: a hatched swatch and its name.
	private static void renderUncomputedKey(GuiGraphics graphics, int x, int y, int width, int height) {
		Font font = Minecraft.getInstance().font;
		String label = Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_UNCOMPUTED).getString();
		float scale = legendScale(List.of(label));
		int swatch = 7;
		// The text wraps when it no longer fits beside the swatch, as it can at a low GUI scale, where it is drawn larger.
		int textSpace = (int) ((width - 4 - (swatch + 5) - 2) / scale);
		Locale locale = RealisticRefusalScreen.locale(Minecraft.getInstance().getLanguageManager().getSelected());
		List<String> lines = PreviewLegendLayout.keyLines(label, font::width, textSpace, locale);
		int textWidth = lines.stream().mapToInt(font::width).max().orElse(0);
		int textHeight = (int) Math.ceil((9 + (lines.size() - 1) * PreviewLegendLayout.LINE_HEIGHT) * scale);
		int boxWidth = Math.min(width - 4, swatch + 6 + (int) Math.ceil(textWidth * scale) + 2);
		int boxHeight = Math.max(swatch, textHeight) + 4;
		int left = x + 2;
		int top = y + height - boxHeight - 2;
		graphics.fill(left, top, left + boxWidth, top + boxHeight, 0xC0000000);
		int swatchTop = top + (boxHeight - swatch) / 2;
		for (int sz = 0; sz < swatch; sz++) {
			for (int sx = 0; sx < swatch; sx++) {
				int color = UncomputedShade.apply(0xFF5E8C3E, sx, sz);
				graphics.fill(left + 2 + sx, swatchTop + sz, left + 3 + sx, swatchTop + sz + 1, color);
			}
		}
		PoseStack pose = graphics.pose();
		pose.pushPose();
		try {
			pose.translate(left + swatch + 5, top + (boxHeight - textHeight) / 2.0F + 1, 0.0F);
			pose.scale(scale, scale, 1.0F);
			for (int i = 0; i < lines.size(); i++) {
				graphics.drawString(font, lines.get(i), 0, i * PreviewLegendLayout.LINE_HEIGHT, 0xFFFFFF);
			}
		} finally {
			pose.popPose();
		}
	}

	// The legend scale on this screen, from its GUI scale.
	private static float legendScale(List<String> labels) {
		return PreviewLegendLayout.scale(labels, Minecraft.getInstance().getWindow().getGuiScale());
	}

	/** One island has its own sentence; several are counted. */
	static Component tooLargeNotice(int islands) {
		return islands == 1 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLAND)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLANDS, islands);
	}

	/**
	 * The islands a Start left for the world, from its creation receipt: an exploration world's spawn island is ready and its
	 * neighbours are computed in the world; a time limit stops after some. Null when it left none.
	 */
	@Nullable
	static Component deferredNotice(@Nullable FluvialPreparationDispatch dispatch) {
		if (dispatch == null || dispatch.deferredIslands().isEmpty()) {
			return null;
		}
		int deferred = dispatch.deferredIslands().size();
		return switch (dispatch.stopReason()) {
			case DEFERRED_TO_EXPLORATION -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_SPAWN_FIRST, deferred);
			case TIME_BUDGET_EXHAUSTED -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_TIME_BUDGET, dispatch.verifiedCount(), deferred);
			case COMPLETED -> null;
		};
	}

	/** The creation receipt of an editor Start, or null for a result without one. */
	@Nullable
	static FluvialPreparationDispatch dispatch(@Nullable FluvialResult result) {
		return result instanceof RealisticPreparation.ServiceResult service ? service.prepared().dispatch() : null;
	}

	static int tooLargeIslands(@Nullable FluvialResult result) {
		return result instanceof RealisticPreparation.ServiceResult service ? service.prepared().tooLargeIslands().size() : 0;
	}

	// Keep both widgets on the same input path. The current slider is looked up after each resize.
	abstract class PreviewButton extends Button {
		PreviewButton(int x, int y, int width, int height) {
			super(x, y, width, height, CommonComponents.EMPTY, button -> {}, DEFAULT_NARRATION);
		}

		abstract PreviewZoomSlider slider();
		abstract void beginPan(double mouseX, double mouseY);
		@Nullable abstract PreviewPan.Centre pick(int mouseX, int mouseY);

		@Override
		public final boolean mouseClicked(double mouseX, double mouseY, int button) {
			if (!this.isMouseOver(mouseX, mouseY)) return false;
			if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
				return PresetEditorPage.this.navigatePreview(button, () -> this.pick((int) mouseX, (int) mouseY));
			}
			this.beginPan(mouseX, mouseY);
			return true;
		}

		@Override
		public final boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
			return this.isMouseOver(mouseX, mouseY) && this.slider().scroll(scrollY);
		}
	}

	public class Preview extends PreviewButton {
		// The strip over the preview's top: up to two lines at the language's breaks, its background as tall as they are, and a
		// last line that still does not fit scrolling as the single line did before.
		private static void renderStrip(GuiGraphics graphics, Font font, Component text, int background, int color, int x, int y, int width) {
			int left = x + 4;
			int right = x + width - 4;
			Locale locale = RealisticRefusalScreen.locale(Minecraft.getInstance().getLanguageManager().getSelected());
			List<String> lines = PreviewStrip.lines(text.getString(), font::width, right - left, locale);
			int top = y + PreviewStrip.INSET;
			graphics.fill(x + 2, top, x + width - 2, top + PreviewStrip.height(lines.size()), background);
			for (int i = 0; i < lines.size(); i++) {
				int lineY = top + PreviewStrip.TEXT_TOP + i * PreviewStrip.LINE_HEIGHT;
				String line = lines.get(i);
				if (font.width(line) <= right - left) {
					graphics.drawString(font, line, left, lineY, color);
				} else {
					renderScrollingString(graphics, font, Component.literal(line), left, lineY - 2, right, lineY + 9, color);
				}
			}
		}

	    private static final int FACTOR = PreviewScale.MAP_TILE_FACTOR;
	    public static final int SIZE = PreviewScale.MAP_SAMPLE_RESOLUTION;
	    private DynamicTexture texture = new DynamicTexture(new NativeImage(SIZE, SIZE, true));
	    private ResourceLocation textureId = Minecraft.getInstance().getTextureManager().register(RTFCommon.MOD_ID + "-preview-" + Integer.toUnsignedString(System.identityHashCode(this)), this.texture);
	    private final PreviewSession session = new PreviewSession();
	    private Tile tile;
	    @Nullable
	    private RealisticMarks marks;
	    // The final game biomes of the frame on display, for RenderMode.GAME_BIOME; null when the preset's biome source is unreadable.
	    @Nullable
	    private PreviewBiomes biomes;
	    private boolean showsSpawnCenter;
	    private int spawnCenterX, spawnCenterZ;
	    // The view's centre, which a drag moves at once, and the centre of the frame on display, which follows when it arrives.
	    private int centerX, centerZ;
	    private int frameCenterX, frameCenterZ;
	    private int sampleScale;
	    private boolean hasSelectedSpawn;

	    private String hoveredCoords = "";
	    //TODO maybe make this a map or something instead?
	    private String[] legendValues = {"", "", "", ""};
	    private Component[] legendLabels = {
	    	Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_AREA),
	    	Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_TERRAIN),
	    	Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_BIOME),
	    	Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_SPAWN)
	    };

	    // The world block under the mouse, as last picked from the frame on display.
	    private int hoveredWorldX, hoveredWorldZ;
	    private boolean dragging;
	    private double dragStartX;
	    private double dragStartY;
	    private int dragCenterX;
	    private int dragCenterZ;

	    public Preview(int x, int y, int width, int height) {
	        super(x, y, width, height);
	        NativeImage pixels = this.texture.getPixels();
	        int[] cachedPixels = PresetEditorPage.this.screen.getPreviewPixels(SIZE * SIZE);
	        if (cachedPixels != null) {
	        	for (int z = 0; z < SIZE; z++) {
	        		for (int xPos = 0; xPos < SIZE; xPos++) {
	        			pixels.setPixelRGBA(xPos, z, cachedPixels[z * SIZE + xPos]);
	        		}
	        	}
	        }
	        this.texture.upload();
	    }

	    public void regenerate() {
	    	long generation = this.session.begin();
			WorldCreationContext settings = PresetEditorPage.this.screen.getSettings();
	        RegistryAccess.Frozen registries = settings.worldgenLoadContext();
	        HolderLookup.Provider provider = PresetEditorPage.this.preset.getPreset().buildPatch(registries);
	        HolderGetter<Preset> presets = provider.lookupOrThrow(RTFRegistries.PRESET);
	        HolderGetter<Noise> noises = provider.lookupOrThrow(RTFRegistries.NOISE);
	        Preset preset = presets.getOrThrow(Preset.KEY).value();
	        WorldSettings.Properties properties = preset.world().properties;
			PerformanceConfig config = PerformanceConfig.read(PerformanceConfig.DEFAULT_FILE_PATH)
				.resultOrPartial(RTFCommon.LOGGER::error)
				.orElseGet(PerformanceConfig::makeDefault);
	        String overlayIdentity = PresetEditorPage.this.previewOverlayIdentity();
	        FluvialResult frameResult = PresetEditorPage.this.fluvialCoordinator().drawnResult();
	        GeneratorContext generatorContext;
	        try {
	        	generatorContext = makePreviewContext(preset, noises, settings.options().seed(), FACTOR, config.batchCount(), this.session.executor(generation, ThreadPools.BACKGROUND), PresetEditorPage.this.previewOverlay());
	        } catch (RuntimeException | Error failure) {
	        	PresetEditorPage.this.mapRequests.finished();
	        	PresetEditorPage.this.reportFrameFailure(this.session, generation, overlayIdentity, failure);
	        	return;
	        }

	        PreviewLevels levels = new PreviewLevels(properties);
	        int sampleScale;
	        int frameCenterX;
	        int frameCenterZ;
	        try {
				BlockPos center = properties.spawnType.getSearchCenter(generatorContext);
				this.spawnCenterX = center.getX();
				this.spawnCenterZ = center.getZ();
				this.showsSpawnCenter = preset.rivers().hydrologyMode == HydrologyMode.REALISTIC && properties.spawnType != SpawnType.USER_SELECTED;
				this.updateSpawnLegend(properties);
				if (!this.dragging) {
					PreviewPan.Centre view = PresetEditorPage.this.viewport.center(this.spawnCenterX, this.spawnCenterZ);
					this.centerX = view.x();
					this.centerZ = view.z();
				}

		        sampleScale = this.getZoom();
		        frameCenterX = this.centerX;
		        frameCenterZ = this.centerZ;
	        } catch (RuntimeException | Error e) {
	        	GeneratorContext.closeQuietly(generatorContext);
	        	PresetEditorPage.this.mapRequests.finished();
	        	PresetEditorPage.this.reportFrameFailure(this.session, generation, overlayIdentity, e);
	        	return;
	        }
	        float origin = SIZE * sampleScale / 2.0F;
	        int sampleScaleValue = sampleScale;
	        int centerXValue = frameCenterX;
	        int centerZValue = frameCenterZ;
	        boolean needsBiomes = this.needsBiomes();
	        BiomeSource biomeSource = needsBiomes ? PreviewBiomeSource.of(provider) : null;
	        BooleanSupplier current = () -> this.session.isCurrent(generation);
	        // One quick unfiltered frame is generated for each preview request.
	        CompletableFuture<Void> viewport;
	        try {
	        	viewport = PreviewTerrainGenerator.generateRaw(generatorContext, FACTOR, 0, centerXValue, centerZValue, sampleScaleValue,
	        		ThreadPools.BACKGROUND, current)
	        		.thenCompose(rawTile -> {
	        			if (!current.getAsBoolean()) {
	        				rawTile.close();
	        				return CompletableFuture.failedFuture(new CancellationException("Preview generation superseded"));
	        			}
	        			MarkedBiomes bundle = markAndResolve(rawTile, frameResult, centerXValue - origin, centerZValue - origin,
	        				sampleScaleValue, SIZE, needsBiomes, biomeSource, generatorContext.generator.getHeightmap(), current);
	        			Minecraft.getInstance().execute(() -> {
	        				if (this.session.isCurrent(generation)) {
	        					this.applyFrame(generation, bundle.marked().tile(), bundle.marked().marks(), bundle.biomes(), centerXValue,
	        						centerZValue, sampleScaleValue, levels, overlayIdentity);
	        				} else {
	        					bundle.marked().tile().close();
	        				}
	        			});
	        			if (!current.getAsBoolean()) {
	        				return CompletableFuture.failedFuture(new CancellationException("Preview generation superseded"));
	        			}
	        			return CompletableFuture.completedFuture(null);
	        		});
	        } catch (RuntimeException | Error failure) {
	        	GeneratorContext.closeQuietly(generatorContext);
	        	PresetEditorPage.this.mapRequests.finished();
	        	PresetEditorPage.this.reportFrameFailure(this.session, generation, overlayIdentity, failure);
	        	return;
	        }
	        CompletableFuture<Void> tracked = new CompletableFuture<>();
	        viewport.whenComplete((ignored, failure) -> {
	        	GeneratorContext.closeQuietly(generatorContext);
	        	if (failure != null) {
	        		tracked.completeExceptionally(failure);
	        		Minecraft.getInstance().execute(() -> PresetEditorPage.this.frameSettled(PresetEditorPage.this.mapRequests, this.session, generation));
	        		PresetEditorPage.this.reportFrameFailure(this.session, generation, overlayIdentity, failure);
	        	} else {
	        		tracked.complete(null);
	        	}
	        });
	        this.session.track(generation, tracked, () -> {});
	    }

	    private PreviewLevels levels;

	    private void applyFrame(long generation, Tile tile, @Nullable RealisticMarks marks, @Nullable PreviewBiomes biomes, int centerX, int centerZ,
	    		int sampleScale, PreviewLevels levels, String overlayIdentity) {
	    	if (!this.session.isCurrent(generation)) {
	    		tile.close();
	    		return;
	    	}
	    	Tile previous = this.tile;
	    	this.tile = tile;
	    	this.marks = marks;
	    	this.biomes = biomes;
	    	this.frameCenterX = centerX;
	    	this.frameCenterZ = centerZ;
	    	this.sampleScale = sampleScale;
	    	this.levels = levels;
	    	this.paint(tile, PresetEditorPage.this.renderMode.getValue());
	    	if (previous != null && previous != tile) previous.close();
	    	PresetEditorPage.this.mapRequests.finished();
	    	PresetEditorPage.this.screen.fluvialCoordinator().frameShown(false, overlayIdentity);
	    }

	    private void selectSpawn(int x, int z) {
	    	PresetEditorPage.this.selectPreviewSpawn(x, z);
	    }

		@Override
		void beginPan(double mouseX, double mouseY) {
	    	this.dragging = true;
	    	this.dragStartX = mouseX;
	    	this.dragStartY = mouseY;
	    	this.dragCenterX = this.centerX;
	    	this.dragCenterZ = this.centerZ;
	    }

	    private boolean pan(double mouseX, double mouseY, int viewportWidth, int viewportHeight, int worldSpan) {
	    	if (!this.dragging) return false;
	    	int mapWidth = Math.max(1, worldSpan);
	    	this.centerX = this.dragCenterX - NoiseUtil.round((float) ((mouseX - this.dragStartX) * mapWidth / viewportWidth));
	    	this.centerZ = this.dragCenterZ - NoiseUtil.round((float) ((mouseY - this.dragStartY) * mapWidth / viewportHeight));
	    	PresetEditorPage.this.viewMoved();
	    	return true;
	    }

	    private boolean finishPan() {
	    	boolean moved = this.dragging && (Math.abs(this.centerX - this.dragCenterX) > 0 || Math.abs(this.centerZ - this.dragCenterZ) > 0);
	    	this.dragging = false;
			if (moved) {
				PresetEditorPage.this.viewport.pan(this.centerX, this.centerZ);
				PresetEditorPage.this.viewReleased();
			}
	    	return moved;
	    }

	    public void redraw() {
	    	if (this.tile == null) return;
	    	RenderMode mode = PresetEditorPage.this.renderMode.getValue();
	    	if (mode == RenderMode.GAME_BIOME && this.biomes == null) {
	    		// The frame on display was generated for another layer; a frame with biomes has to be generated for this one.
	    		this.regenerate();
	    		return;
	    	}
	    	this.paint(this.tile, mode);
	    }

	    // Whether the layer on display needs the final game biomes of the frame. Only the biome cycle of this preview counts; the
	    // isometric preview asks for its own.
	    private boolean needsBiomes() {
	    	return PresetEditorPage.this.renderMode != null && PresetEditorPage.this.renderMode.getValue() == RenderMode.GAME_BIOME;
	    }

	    private void paint(Tile tile, RenderMode renderMode) {
	        int stroke = 2;
	        int width = tile.getBlockSize().size();
	        int[] cache = new int[width * width];
	        NativeImage pixels = this.texture.getPixels();
	        RealisticMarks marks = this.marks != null && this.marks.size() == width ? this.marks : null;
	        PreviewBiomes biomes = this.biomes;
	        tile.iterate((cell, x, z) -> {
	            int color = x < stroke || z < stroke || x >= width - stroke || z >= width - stroke
	                ? Color.BLACK.getRGB()
	                : pixelColor(renderMode, cell, this.levels, biomes, marks, x, z, width);
	            pixels.setPixelRGBA(x, z, color);
	            cache[z * width + x] = color;
	        });
	        PresetEditorPage.this.screen.setPreviewPixels(cache);
	        this.texture.upload();
	    }

	    public void close() throws Exception {
	    	this.session.close();
	    	if (this.tile != null) {
	    		this.tile.close();
	    		this.tile = null;
	    	}
	    	this.biomes = null;
	    	Minecraft.getInstance().getTextureManager().release(this.textureId);
	    }

		@Override
		PreviewPan.Centre pick(int mouseX, int mouseY) {
			return this.updateLegend(mouseX, mouseY) ? new PreviewPan.Centre(this.hoveredWorldX, this.hoveredWorldZ) : null;
		}

	    @Override
	    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
	    		return button == 0 && this.tile != null
	    			&& this.pan(mouseX, mouseY, this.width, this.height, this.tile.getBlockSize().size() * this.sampleScale);
	    }

	    @Override
	    public boolean mouseReleased(double mouseX, double mouseY, int button) {
	    		if (button != 0 || !this.dragging) return false;
	    		boolean moved = this.finishPan();
	    		if (moved || !this.updateLegend((int) mouseX, (int) mouseY) || this.hoveredCoords.isEmpty()) return true;
	    		if (Screen.hasShiftDown()) {
	    			Minecraft.getInstance().keyboardHandler.setClipboard(this.hoveredCoords);
	    		} else {
	    			this.selectSpawn(this.hoveredWorldX, this.hoveredWorldZ);
	    			PresetEditorPage.this.preview3D.redraw();
	    		}
	    		return true;
	    }

		@Override
		PreviewZoomSlider slider() {
			return PresetEditorPage.this.zoom;
		}

	    @Override
	    public void renderWidget(GuiGraphics guiGraphics, int mx, int my, float partialTicks) {
	    	int x = this.getX();
	    	int y = this.getY();

	    	this.height = this.getWidth();
	        RenderSystem.enableBlend();
	        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
	        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
	    	PreviewPan.Offset shift = this.frameOffset();
	    	if (shift.pixelX() != 0 || shift.pixelY() != 0) {
	    		// Ground the drag has uncovered is grey until the new frame arrives.
	    		guiGraphics.fill(x, y, x + this.width, y + this.height, UNCOVERED);
	    	}
	    	guiGraphics.enableScissor(x, y, x + this.width, y + this.height);
	    	guiGraphics.blit(this.textureId, x + shift.pixelX(), y + shift.pixelY(), 0, 0, this.width, this.height, this.width, this.height);
	    	guiGraphics.disableScissor();
	    	if (PresetEditorPage.this.renderFluvialStatus(guiGraphics, x, y, this.width, this.height)) return;
	    	if (this.showsSpawnCenter && this.tile != null) {
	    		int mapWidth = this.tile.getBlockSize().size() * this.sampleScale;
	    		int markerX = x + this.width / 2 + NoiseUtil.round(((float) (this.spawnCenterX - this.centerX) / mapWidth) * this.width);
	    		int markerY = y + this.height / 2 + NoiseUtil.round(((float) (this.spawnCenterZ - this.centerZ) / mapWidth) * this.height);
	    		if (markerX >= x && markerX <= x + this.width && markerY >= y && markerY <= y + this.height) {
	    			guiGraphics.fill(markerX - 5, markerY, markerX + 6, markerY + 1, 0xFFFFFF40);
	    			guiGraphics.fill(markerX, markerY - 5, markerX + 1, markerY + 6, 0xFFFFFF40);
	    		}
	    	}
	    	if (this.hasSelectedSpawn && this.tile != null) {
	    		WorldSettings.Properties properties = PresetEditorPage.this.preset.getPreset().world().properties;
	    		int mapWidth = this.tile.getBlockSize().size() * this.sampleScale;
	    		int markerX = x + this.width / 2 + NoiseUtil.round(((float) (properties.spawnX - this.centerX) / mapWidth) * this.width);
	    		int markerY = y + this.height / 2 + NoiseUtil.round(((float) (properties.spawnZ - this.centerZ) / mapWidth) * this.height);
	    		if (markerX >= x && markerX <= x + this.width && markerY >= y && markerY <= y + this.height) {
	    			guiGraphics.fill(markerX - 5, markerY, markerX + 6, markerY + 1, 0xFFFF4040);
	    			guiGraphics.fill(markerX, markerY - 5, markerX + 1, markerY + 6, 0xFFFF4040);
	    		}
	    	}

			PresetEditorPage.this.renderHeldFluvialFailure(guiGraphics, x, y, this.width);
			if (this.marks != null && this.marks.anyUncomputed()) renderUncomputedKey(guiGraphics, x, y, this.width, this.height);
	    	this.updateLegend(mx, my);

			drawPreviewLegend(guiGraphics, this.legendLabels, this.legendValues, x, y + this.height, this.width, false);
			if (!this.hoveredCoords.isEmpty()) {
				guiGraphics.drawCenteredString(Minecraft.getInstance().font, this.hoveredCoords, mx, my - 10, 0xFFFFFF);
			}
	    }

	    private boolean updateLegend(int mx, int my) {
	        if (this.tile != null) {
	            int left = this.getX();
	            int top = this.getY();
	            float size = this.width;

	            int zoom = this.sampleScale;
	            int width = Math.max(1, this.tile.getBlockSize().size() * zoom);
	            int height = Math.max(1, this.tile.getBlockSize().size() * zoom);
	            this.legendValues[0] = width + "x" + height;
	            // The pixel shown under the mouse, through the shift a drag gives the frame, read against the frame's own centre.
	            PreviewPan.Offset shift = this.frameOffset();
	            PreviewPicking.Pick pick = PreviewPicking.mapUnderMouse(mx, my, left, top, this.width, shift, this.tile.getBlockSize().size(), zoom,
	            	this.frameCenterX, this.frameCenterZ);
	            if (pick != null) {
	                Cell cell = this.tile.lookup(pick.cellX(), pick.cellZ());
	                this.legendValues[1] = getTerrainName(cell);
	                int index = pick.cellZ() * this.tile.getBlockSize().size() + pick.cellX();
	                PreviewDetails detail = PreviewDetails.forCell(PresetEditorPage.this.renderMode.getValue(), cell, this.levels,
	                	this.biomes == null ? null : this.biomes.idAt(index));
	                this.legendLabels[2] = detail.label();
	                this.legendValues[2] = detail.value();
	                this.hoveredWorldX = pick.worldX();
	                this.hoveredWorldZ = pick.worldZ();
	                this.hoveredCoords = pick.worldX() + ":" + pick.worldZ();
	                return true;
	            } else {
	            	this.hoveredCoords = "";
	            }
	        }
	        return false;
	    }

	    private void updateSpawnLegend(WorldSettings.Properties properties) {
	    	this.hasSelectedSpawn = properties.spawnType == SpawnType.USER_SELECTED;
	    	this.legendValues[3] = this.hasSelectedSpawn
	    		? properties.spawnX + ":" + properties.spawnZ
	    		: properties.spawnType.getSerializedName().toLowerCase();
	    }

	    // Where the frame on display sits while the view has moved on from its centre.
	    PreviewPan.Offset frameOffset() {
	    	if (this.tile == null) return PreviewPan.Offset.NONE;
	    	int span = this.tile.getBlockSize().size() * this.sampleScale;
	    	return PreviewPan.mapOffset(this.frameCenterX, this.frameCenterZ, this.centerX, this.centerZ, span, this.width, this.height);
	    }

	    private int getZoom() {
	        double zoom = PresetEditorPage.this.zoom.getLerpedValue();
	        return PresetEditorPage.this.realisticPreset()
	            ? PresetEditorPage.this.viewport.mapFit.span(zoom) / SIZE : PreviewScale.sampleScale(zoom);
	    }

	    private static String getTerrainName(Cell cell) {
	        if (cell.terrain.isRiver()) {
	            return "river";
	        }
	        return cell.terrain.getName().toLowerCase();
	    }

	    // The intermediate BiomeType name of a cell: what the terrain generator picked, ocean climates included.
	    static String getBiomeName(Cell cell) {
	        String terrain = cell.terrain.getName().toLowerCase();
	        if (terrain.contains("ocean")) {
	            if (cell.temperature < 0.3F) {
	                return "cold_" + terrain;
	            }
	            if (cell.temperature > 0.6F) {
	                return "warm_" + terrain;
	            }
	            return terrain;
	        }
	        if (terrain.contains("river")) {
	            return "river";
	        }
	        return cell.biome.name().toLowerCase();
	    }
	}

	// ABGR, as NativeImage stores pixels: a pale yellow that reads on every render mode.
	private static final int ISLAND_OUTLINE = 0xFF40FFFF;
	// ARGB for GUI fills: the map's ground a drag has uncovered before its frame arrives.
	private static final int UNCOVERED = 0xFF202020;

	static int pixelColor(RenderMode mode, Cell cell, PreviewLevels levels, @Nullable PreviewBiomes biomes,
			@Nullable RealisticMarks marks, int x, int z, int size) {
		if (levels.clipped(cell)) return PreviewLevels.CLIPPED;
		int color = mode == RenderMode.GAME_BIOME ? PreviewBiomes.color(biomes, cell, levels, z * size + x) : mode.getColor(cell, levels);
		if (marks != null && marks.size() == size) {
			if (marks.outline(x, z)) return ISLAND_OUTLINE;
			if (marks.water(x, z)) return RenderMode.waterColor();
			if (!marks.owned(x, z)) return UncomputedShade.apply(color, x, z);
		}
		return color;
	}

	private record PreviewFrame(Tile tile, int centerX, int centerZ, float sampleScale, int visibleSpan, float heightScaleFactor, PreviewLevels levels,
		boolean fitted, boolean realistic, @Nullable PreviewBiomes biomes) {
	}

	private record IsometricInputs(long seed, RegistryAccess.Frozen registries, String overlay, int centerX, int centerZ,
		double zoom, int visibleSpan, boolean fitted) {
	}

	// A marked tile and the game biomes resolved for it, which travel together from the worker thread to the client thread.
	private record MarkedBiomes(PreviewTerrainGenerator.MarkedTile marked, @Nullable PreviewBiomes biomes) {
	}

	// Marks a generated frame and resolves its game biomes for the layer that shows them. A failure of either step releases the
	// tile, so a superseded or failed frame never keeps pooled cells; the caller then owns nothing.
	private static MarkedBiomes markAndResolve(Tile tile, @Nullable FluvialResult result, float originX, float originZ, float step, int size,
		boolean needsBiomes, @Nullable BiomeSource biomeSource, Heightmap heightmap, BooleanSupplier current) {
		PreviewTerrainGenerator.MarkedTile marked = PreviewTerrainGenerator.marked(tile, result, originX, originZ, step, size, current);
		try {
			return new MarkedBiomes(marked, needsBiomes ? PreviewBiomes.of(biomeSource, heightmap, marked.tile(), originX, originZ, step, current) : null);
		} catch (RuntimeException | Error failure) {
			marked.tile().close();
			throw failure;
		}
	}

	// The legend's biome line of one frame cell: the final game biome where the frame resolved it, the intermediate BiomeType
	// name otherwise. Both previews read it, so a hovered cell names what the world would generate there.
	static String biomeName(@Nullable PreviewBiomes biomes, Cell cell, int index) {
		String resolved = biomes == null ? null : biomes.idAt(index);
		return resolved != null ? resolved : Preview.getBiomeName(cell);
	}

	public class Preview3D extends PreviewButton {
		private static final int FACTOR = PreviewScale.ISOMETRIC_TILE_FACTOR;
		private DynamicTexture texture;
		private ResourceLocation textureId;
		private final Preview3DFrames<IsometricInputs> frames = new Preview3DFrames<>();
		private final String[] legendValues = { "", "", "", "" };
		private final Component[] legendLabels = {
			Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_AREA),
			Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_TERRAIN),
			Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_BIOME),
			Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_SPAWN)
		};
		private final float[] hsbCache = new float[3];
		private PreviewFrame frame;
		private FitIslandView.Projection projection;
		// The cell painted at each raster pixel of the frame on display; null until the frame is painted.
		@Nullable
		private PreviewPicking picking;
		@Nullable
		private RealisticMarks marks;
		@Nullable
		private String frameIdentity;
		private boolean dirty;
		private int hoveredX;
		private int hoveredZ;
		private String hoveredCoords = "";
		private boolean dragging;
		private double dragStartX;
		private double dragStartY;

		public Preview3D(int x, int y, int width, int height) {
			super(x, y, width, height);
			NativeImage pixels = this.ensureTexture(width, height);
			int[] cachedPixels = PresetEditorPage.this.screen.getPreview3DPixels(width, height);
			if (cachedPixels != null) {
				for (int pixelY = 0; pixelY < height; pixelY++) {
					for (int pixelX = 0; pixelX < width; pixelX++) {
						pixels.setPixelRGBA(pixelX, pixelY, cachedPixels[pixelY * width + pixelX]);
					}
				}
			} else {
				pixels.fillRect(0, 0, width, height, 0xFF000000);
			}
			this.texture.upload();
		}

		public void regenerate() {
			this.regenerate(false);
		}

		private void regenerate(boolean resize) {
			WorldCreationContext settings = PresetEditorPage.this.screen.getSettings();
			RegistryAccess.Frozen registries = settings.worldgenLoadContext();
			String overlayIdentity = PresetEditorPage.this.previewOverlayIdentity();
			int centerX = PresetEditorPage.this.preview != null ? PresetEditorPage.this.preview.centerX : 0;
			int centerZ = PresetEditorPage.this.preview != null ? PresetEditorPage.this.preview.centerZ : 0;
			double zoom = PresetEditorPage.this.zoom3D.getLerpedValue();
			FitIslandView fit = PresetEditorPage.this.viewport.isometricFit;
			boolean fitted = PresetEditorPage.this.realisticPreset() && fit.fitted();
			int visibleSpan = fitted ? fit.span(zoom) : PreviewScale.worldSpan(zoom);
			var inputs = new IsometricInputs(settings.options().seed(), registries, overlayIdentity, centerX, centerZ, zoom, visibleSpan, fitted);
			float sampleScale = fitted ? visibleSpan / (float) PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION : PreviewScale.isometricSampleScale(zoom, this.width, this.height);
			var request = this.frames.request(inputs, sampleScale, this.width, this.height, resize);
			PreviewSession session = this.frames.session();
			long generation = request.generation();
			if (resize && !request.keepFrame()) {
				this.closeFrame();
				this.marks = null;
				this.projection = null;
				this.dirty = false;
				// Keep the last uploaded texture as a non-interactive backdrop while the new frame loads.
			} else if (request.reproject()) {
				if (!this.frame.fitted()) this.updateProjection(this.frame);
				this.dirty = true;
			}
			if (!request.generate()) {
				PresetEditorPage.this.isometricRequests.finished();
				return;
			}
			HolderLookup.Provider provider = PresetEditorPage.this.preset.getPreset().buildPatch(registries);
			HolderGetter<Preset> presets = provider.lookupOrThrow(RTFRegistries.PRESET);
			HolderGetter<Noise> noises = provider.lookupOrThrow(RTFRegistries.NOISE);
			Preset preset = presets.getOrThrow(Preset.KEY).value();
			WorldSettings.Properties properties = preset.world().properties;
			PerformanceConfig config = PerformanceConfig.read(PerformanceConfig.DEFAULT_FILE_PATH)
				.resultOrPartial(RTFCommon.LOGGER::error)
				.orElseGet(PerformanceConfig::makeDefault);
			FluvialResult frameResult = PresetEditorPage.this.fluvialCoordinator().drawnResult();
			GeneratorContext generatorContext;
			try {
				generatorContext = makePreviewContext(preset, noises, settings.options().seed(), FACTOR, config.batchCount(), session.executor(generation, ThreadPools.BACKGROUND), PresetEditorPage.this.previewOverlay());
			} catch (RuntimeException | Error failure) {
				PresetEditorPage.this.isometricRequests.finished();
				PresetEditorPage.this.reportFrameFailure(session, generation, overlayIdentity, failure);
				return;
			}
			float heightScaleFactor = PreviewScale.heightScaleFactor(zoom);
			PreviewLevels levels = new PreviewLevels(properties);
			float origin = PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION * sampleScale / 2.0F;
			boolean needsBiomes = PresetEditorPage.this.renderMode3D != null && PresetEditorPage.this.renderMode3D.getValue() == RenderMode.GAME_BIOME;
			BiomeSource biomeSource = needsBiomes ? PreviewBiomeSource.of(provider) : null;
			BooleanSupplier current = () -> session.isCurrent(generation);
			// Generate only one quick terrain frame; there is no filtered follow-up request.
			CompletableFuture<Void> viewport;
			try {
				viewport = PreviewTerrainGenerator.generateRaw(generatorContext, FACTOR, 0, centerX, centerZ, sampleScale,
					ThreadPools.BACKGROUND, current)
					.thenApplyAsync(tile -> markAndResolve(tile, frameResult, centerX - origin, centerZ - origin, sampleScale,
						tile.getBlockSize().size(), needsBiomes, biomeSource, generatorContext.generator.getHeightmap(), current),
						ThreadPools.BACKGROUND)
					.thenAccept(bundle -> this.frames.deliver(request, Minecraft.getInstance()::execute,
						() -> this.applyFrame(new PreviewFrame(bundle.marked().tile(), centerX, centerZ, sampleScale, visibleSpan, heightScaleFactor,
							levels, fitted, frameResult != null, bundle.biomes()), bundle.marked().marks(), overlayIdentity, generation), () -> bundle.marked().tile().close()));
			} catch (RuntimeException | Error failure) {
				GeneratorContext.closeQuietly(generatorContext);
				PresetEditorPage.this.isometricRequests.finished();
				PresetEditorPage.this.reportFrameFailure(session, generation, overlayIdentity, failure);
				return;
			}
			CompletableFuture<Void> tracked = new CompletableFuture<>();
			viewport.whenComplete((ignored, failure) -> {
				GeneratorContext.closeQuietly(generatorContext);
				if (failure != null) {
					tracked.completeExceptionally(failure);
					Minecraft.getInstance().execute(() -> PresetEditorPage.this.frameSettled(PresetEditorPage.this.isometricRequests, session, generation));
					PresetEditorPage.this.reportFrameFailure(session, generation, overlayIdentity, failure);
				} else {
					tracked.complete(null);
				}
			});
			session.track(generation, tracked, () -> {});
		}

		private void applyFrame(PreviewFrame frame, @Nullable RealisticMarks marks, @Nullable String overlayIdentity, long generation) {
			PreviewFrame previous = this.frame;
			this.frame = frame;
			if (previous != null && previous.tile() != frame.tile()) previous.tile().close();
			this.picking = null;
			this.updateProjection(frame);
			this.marks = marks;
			this.frameIdentity = overlayIdentity;
			this.dirty = true;
			PresetEditorPage.this.isometricRequests.finished();
		}

		private void closeFrame() {
			if (this.frame != null) {
				this.frame.tile().close();
				this.frame = null;
			}
			this.frameIdentity = null;
			this.picking = null;
		}

		// Where the frame on display sits while the shared centre has moved on from the frame's own.
		PreviewPan.Offset frameOffset() {
			Preview map = PresetEditorPage.this.preview;
			if (this.frame == null || this.projection == null || map == null) return PreviewPan.Offset.NONE;
			return PreviewPan.isometricOffset(this.projection, this.frame.sampleScale(), this.frame.centerX(), this.frame.centerZ(),
				map.centerX, map.centerZ, this.width, this.height);
		}

		private void updateProjection(PreviewFrame frame) {
			int tileSize = frame.tile().getBlockSize().size();
			if (frame.fitted()) {
				int maxLift = 0;
				for (int z = 0; z < tileSize; z++) {
					for (int x = 0; x < tileSize; x++) {
						int lift = frame.levels().lift(frame.tile().lookup(x, z), frame.realistic(), 2 * frame.heightScaleFactor());
						maxLift = Math.max(maxLift, Math.abs(lift));
					}
				}
				this.projection = FitIslandView.Projection.fitted(tileSize, maxLift);
			} else {
				this.projection = PreviewScale.projection(this.width, this.height, tileSize);
			}
		}

		public void redraw() {
			if (this.frame == null) return;
			RenderMode mode = PresetEditorPage.this.renderMode3D == null ? RenderMode.HYPSOMETRIC : PresetEditorPage.this.renderMode3D.getValue();
			if (mode == RenderMode.GAME_BIOME && this.frame.biomes() == null) {
				// The frame on display was generated for another layer; a frame with biomes has to be generated for this one.
				this.regenerate();
				return;
			}
			this.dirty = true;
		}

		void paintPending() {
			if (this.dirty) this.paint();
		}

		public void close() {
			this.frames.close();
			this.closeFrame();
			this.marks = null;
			this.releaseTexture();
		}

		private void releaseTexture() {
			if (this.textureId != null) {
				Minecraft.getInstance().getTextureManager().release(this.textureId);
				this.textureId = null;
				this.texture = null;
			}
		}

		private NativeImage ensureTexture(int width, int height) {
			if (this.texture != null && this.texture.getPixels().getWidth() == width && this.texture.getPixels().getHeight() == height) {
				return this.texture.getPixels();
			}
			this.releaseTexture();
			this.texture = new DynamicTexture(new NativeImage(width, height, true));
			this.textureId = Minecraft.getInstance().getTextureManager().register(RTFCommon.MOD_ID + "-preview3d-" + Integer.toUnsignedString(System.identityHashCode(this)), this.texture);
			return this.texture.getPixels();
		}

		@Override
		PreviewPan.Centre pick(int mouseX, int mouseY) {
			return this.updateLegend(mouseX, mouseY) ? new PreviewPan.Centre(this.hoveredX, this.hoveredZ) : null;
		}

		@Override
		void beginPan(double mouseX, double mouseY) {
			this.dragging = true;
			this.dragStartX = mouseX;
			this.dragStartY = mouseY;
			PresetEditorPage.this.preview.beginPan(mouseX, mouseY);
		}

		@Override
		public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
			if (button != 0 || !this.dragging || this.frame == null) return false;
			Preview map = PresetEditorPage.this.preview;
			// The picture follows the mouse: a drag moves the centre along the isometric axes it shows.
			PreviewPan.Centre centre = PreviewPan.isometricDrag(this.projection, this.frame.sampleScale(), mouseX - this.dragStartX, mouseY - this.dragStartY,
				this.width, this.height, map.dragCenterX, map.dragCenterZ);
			map.centerX = centre.x();
			map.centerZ = centre.z();
			PresetEditorPage.this.viewMoved();
			return true;
		}

		@Override
		public boolean mouseReleased(double mouseX, double mouseY, int button) {
			if (button != 0 || !this.dragging) return false;
			this.dragging = false;
			if (PresetEditorPage.this.preview.finishPan()) return true;
			if (!this.updateLegend((int) mouseX, (int) mouseY)) return true;
			PresetEditorPage.this.preview.selectSpawn(this.hoveredX, this.hoveredZ);
			this.redraw();
			return true;
		}

		@Override
		PreviewZoomSlider slider() {
			return PresetEditorPage.this.zoom3D;
		}

		@Override
		public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
			this.paintPending();
			if (this.textureId != null) {
				NativeImage pixels = this.texture.getPixels();
				PreviewPan.Offset shift = this.frameOffset();
				if (shift.pixelX() != 0 || shift.pixelY() != 0) {
					guiGraphics.fill(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height, 0xFF000000);
				}
				guiGraphics.enableScissor(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height);
				guiGraphics.blit(this.textureId, this.getX() + shift.pixelX(), this.getY() + shift.pixelY(), this.width, this.height, 0.0F, 0.0F,
					pixels.getWidth(), pixels.getHeight(), pixels.getWidth(), pixels.getHeight());
				guiGraphics.disableScissor();
			} else {
				guiGraphics.fill(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height, 0xFF000000);
			}
			PresetEditorPage.this.updateFitAvailability();
			if (PresetEditorPage.this.renderFluvialStatus(guiGraphics, this.getX(), this.getY(), this.width, this.height)) return;
			if (this.frame == null) {
				PresetEditorPage.this.renderHeldFluvialFailure(guiGraphics, this.getX(), this.getY(), this.width);
				return;
			}
			this.renderSpawnMarker(guiGraphics);
			PresetEditorPage.this.renderHeldFluvialFailure(guiGraphics, this.getX(), this.getY(), this.width);
			if (this.marks != null && this.marks.anyUncomputed()) renderUncomputedKey(guiGraphics, this.getX(), this.getY(), this.width, this.height);
			this.updateLegend(mouseX, mouseY);
			drawPreviewLegend(guiGraphics, this.legendLabels, this.legendValues, this.getX(), this.getY() + this.height, this.width, true);
			if (!this.hoveredCoords.isEmpty()) {
				guiGraphics.drawCenteredString(Minecraft.getInstance().font, this.hoveredCoords, mouseX, mouseY - 10, 0xFFFFFF);
			}
		}

		private void paint() {
			if (this.frame == null) return;
			NativeImage pixels = this.ensureTexture(this.width, this.height);
			if (this.frame.fitted()) {
				// Filter the whole fitted raster before upload so a thin outline is not skipped by nearest sampling.
				try (NativeImage raster = new NativeImage(this.projection.width(), this.projection.height(), false)) {
					this.paintTerrain(raster);
					raster.resizeSubRectTo(0, 0, raster.getWidth(), raster.getHeight(), pixels);
				}
			} else {
				this.paintTerrain(pixels);
			}
			int[] cachedPixels = new int[pixels.getWidth() * pixels.getHeight()];
			for (int pixelY = 0; pixelY < pixels.getHeight(); pixelY++) {
				for (int pixelX = 0; pixelX < pixels.getWidth(); pixelX++) {
					cachedPixels[pixelY * pixels.getWidth() + pixelX] = pixels.getPixelRGBA(pixelX, pixelY);
				}
			}
			PresetEditorPage.this.screen.setPreview3DPixels(pixels.getWidth(), pixels.getHeight(), cachedPixels);
			this.texture.upload();
			this.dirty = false;
			if (this.frameIdentity != null) {
				PresetEditorPage.this.screen.fluvialCoordinator().frameShown(true, this.frameIdentity);
			}
		}

		private void paintTerrain(NativeImage pixels) {
			pixels.fillRect(0, 0, pixels.getWidth(), pixels.getHeight(), 0xFF000000);

			Tile tile = this.frame.tile();
			int tileSize = tile.getBlockSize().size();
			int halfWidth = this.projection.halfWidth();
			int blockWidth = halfWidth * 2;
			float heightScale = blockWidth * this.frame.heightScaleFactor();
			int halfTile = tileSize / 2;
			RenderMode mode = PresetEditorPage.this.renderMode3D.getValue();
			PreviewPicking picking = new PreviewPicking(pixels.getWidth(), pixels.getHeight());

			for (int z = 0; z < tileSize; z++) {
				for (int x = 0; x < tileSize; x++) {
					Cell cell = tile.lookup(x, z);
					int baseColor = pixelColor(mode, cell, this.frame.levels(), this.frame.biomes(), this.marks, x, z, tileSize);
					int shadedColor = baseColor == PreviewLevels.CLIPPED ? baseColor : this.jitterColor(baseColor, x, z);
					int lift = this.frame.levels().lift(cell, this.frame.realistic(), heightScale);
					PreviewPicking.Column column = PreviewPicking.column(this.projection, x - halfTile, z - halfTile, lift);
					int left = column.left(), top = column.top(), bottom = column.ground() + column.blockHeight();

					this.fillRect(pixels, left, top, left + column.blockWidth(), top + column.blockHeight(), shadedColor);
					this.fillRect(pixels, left, top + column.blockHeight(), left + column.halfWidth(), bottom, this.sideColor(shadedColor, 0.75F, z == tileSize - 1));
					this.fillRect(pixels, left + column.halfWidth(), top + column.blockHeight(), left + column.blockWidth(), bottom, this.sideColor(shadedColor, 0.60F, x == tileSize - 1));
					picking.paint(column, z * tileSize + x);
				}
			}
			this.picking = picking;
		}

		private int jitterColor(int color, int x, int z) {
			Color.RGBtoHSB((color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF, this.hsbCache);
			float jitter = (((x * 31 + z * 17) % 100) / 100.0F) * 0.06F - 0.03F;
			this.hsbCache[2] = Math.max(0.0F, Math.min(1.0F, this.hsbCache[2] + jitter));
			return (color & 0xFF000000) | (Color.HSBtoRGB(this.hsbCache[0], this.hsbCache[1], this.hsbCache[2]) & 0x00FFFFFF);
		}

		private int sideColor(int color, float factor, boolean edge) {
			if (edge) color = this.frame.realistic() ? 0xFF25354A : 0xFF4A3525;
			int alpha = (color >> 24) & 0xFF;
			int red = Math.max(0, (int) (((color >> 16) & 0xFF) * factor));
			int green = Math.max(0, (int) (((color >> 8) & 0xFF) * factor));
			int blue = Math.max(0, (int) ((color & 0xFF) * factor));
			return (alpha << 24) | (red << 16) | (green << 8) | blue;
		}

		private void fillRect(NativeImage image, int startX, int startY, int endX, int endY, int color) {
			for (int y = Math.max(0, startY); y < Math.min(image.getHeight(), endY); y++) {
				for (int x = Math.max(0, startX); x < Math.min(image.getWidth(), endX); x++) {
					image.setPixelRGBA(x, y, color);
				}
			}
		}

		private void renderSpawnMarker(GuiGraphics guiGraphics) {
			WorldSettings.Properties properties = PresetEditorPage.this.preset.getPreset().world().properties;
			if (properties.spawnType != SpawnType.USER_SELECTED && properties.spawnType != SpawnType.CONTINENT_CENTER) return;

			Tile tile = this.frame.tile();
			int tileSize = tile.getBlockSize().size();
			float zoom = this.frame.sampleScale();
			Preview map = PresetEditorPage.this.preview;
			int spawnX = properties.spawnType == SpawnType.USER_SELECTED ? properties.spawnX : map.spawnCenterX;
			int spawnZ = properties.spawnType == SpawnType.USER_SELECTED ? properties.spawnZ : map.spawnCenterZ;
			int x = NoiseUtil.round(((float) (spawnX - this.frame.centerX()) / zoom) + tileSize / 2.0F);
			int z = NoiseUtil.round(((float) (spawnZ - this.frame.centerZ()) / zoom) + tileSize / 2.0F);
			if (x < 0 || x >= tileSize || z < 0 || z >= tileSize) return;

			int halfWidth = this.projection.halfWidth();
			int halfHeight = this.projection.halfHeight();
			int blockWidth = halfWidth * 2;
			Cell cell = tile.lookup(x, z);
			int dx = x - tileSize / 2, dz = z - tileSize / 2;
			int rasterX = this.projection.left(dx, dz) + halfWidth;
			int rasterY = this.projection.top(dx, dz)
				- this.frame.levels().lift(cell, this.frame.realistic(), blockWidth * this.frame.heightScaleFactor()) + halfHeight;
			PreviewPan.Offset shift = this.frameOffset();
			int markerX = this.getX() + shift.pixelX() + Math.round(rasterX * (float) this.width / this.projection.width());
			int markerY = this.getY() + shift.pixelY() + Math.round(rasterY * (float) this.height / this.projection.height());
			guiGraphics.fill(markerX - 5, markerY, markerX + 6, markerY + 1, 0xFFFF2222);
			guiGraphics.fill(markerX, markerY - 5, markerX + 1, markerY + 6, 0xFFFF2222);
		}

		private boolean updateLegend(int mouseX, int mouseY) {
			if (this.frame == null || !this.isMouseOver(mouseX, mouseY)) {
				this.hoveredCoords = "";
				return false;
			}
			Tile tile = this.frame.tile();
			int tileSize = tile.getBlockSize().size();
			float sampleScale = this.frame.sampleScale();
			this.legendValues[0] = this.frame.visibleSpan() + "x" + this.frame.visibleSpan();
			this.legendValues[3] = this.getSpawnCoords();
			// The cell the painter drew under the mouse, heights and sides included, through the shift a drag gives the frame.
			PreviewPan.Offset shift = this.frameOffset();
			int[] raster = PreviewPicking.rasterUnderMouse(mouseX, mouseY, this.getX(), this.getY(), shift, this.width, this.height, this.projection);
			int picked = this.picking == null ? -1 : this.picking.cellAt(raster[0], raster[1]);
			if (picked < 0) {
				this.hoveredCoords = "";
				return false;
			}
			int tileX = picked % tileSize;
			int tileZ = picked / tileSize;
			Cell cell = tile.lookup(tileX, tileZ);
			this.legendValues[1] = Preview.getTerrainName(cell);
			PreviewDetails detail = PreviewDetails.forCell(PresetEditorPage.this.renderMode3D.getValue(), cell, this.frame.levels(),
				this.frame.biomes() == null ? null : this.frame.biomes().idAt(picked));
			this.legendLabels[2] = detail.label();
			this.legendValues[2] = detail.value();
			this.hoveredX = this.frame.centerX() + NoiseUtil.round((tileX - tileSize / 2) * sampleScale);
			this.hoveredZ = this.frame.centerZ() + NoiseUtil.round((tileZ - tileSize / 2) * sampleScale);
			this.hoveredCoords = this.hoveredX + ":" + this.hoveredZ;
			return true;
		}

		private String getSpawnCoords() {
			WorldSettings.Properties properties = PresetEditorPage.this.preset.getPreset().world().properties;
			if (properties.spawnType == SpawnType.USER_SELECTED) return "x" + properties.spawnX + " z" + properties.spawnZ;
			Preview map = PresetEditorPage.this.preview;
			if (properties.spawnType == SpawnType.CONTINENT_CENTER || properties.spawnType == SpawnType.ISLANDS) return "~x" + map.spawnCenterX + " ~z" + map.spawnCenterZ;
			return "x0 z0";
		}
	}
}
