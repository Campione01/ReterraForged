package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;
import java.io.IOException;
import java.time.Duration;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import com.google.common.collect.ImmutableList;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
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
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.WrappedToast;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialStatusBadge;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.screen.page.BisectedPage;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateTracking;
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
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

public abstract class PresetEditorPage extends BisectedPage<PresetConfigScreen, AbstractWidget, AbstractWidget> {
	private Slider zoom;
	private Slider zoom3D;
	private final FitIslandView mapFit = new FitIslandView();
	private final FitIslandView isometricFit = new FitIslandView();
	private int fitCenterX, fitCenterZ;
	private CycleButton<RenderMode> renderMode;
	private CycleButton<RenderMode> renderMode3D;
	private FluvialPreviewCoordinator.ReadyFacts lastLayerReady;
	private ValueButton<Integer> seed;
	private Preview preview;
	private Preview3D preview3D;
	private Button fitIsland;
	private final PreviewRevealLatch reveal = new PreviewRevealLatch();
	// Whether a pass this frame or the last showed the mask, and when the mask began lifting off a READY result.
	private boolean maskShown;
	private long revealStart = Long.MIN_VALUE;
	private final Map<AbstractWidget, PreviewDetailsTooltip> shownDetails = new IdentityHashMap<>();
	private static final Duration DETAILS_DELAY = Duration.ofMillis(1500L);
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
			case STRUCTURE -> new StructureSettingsPage(this.screen, this.preset);
			case MISCELLANEOUS -> new MiscellaneousPage(this.screen, this.preset);
		};
	}

	/** Adds a row unless {@link HiddenSettings} lists it under this name. */
	protected final void addRow(AbstractWidget row, String... name) {
		if (!HiddenSettings.hides(name)) this.left.addWidget(row);
	}

	// A settings edit: the draft and its estimate follow at once, the previews once the edits pause, as a dragged slider sends many.
	protected void regenerate() {
		this.updateFluvialDraft();
		long now = Util.getMillis();
		this.mapRequests.changed(now);
		this.isometricRequests.changed(now);
	}

	// A change that comes once, a result or Fit Island: both panes at once, which covers any edit still waiting.
	private void regenerateNow() {
		this.updateFluvialDraft();
		this.mapRequests.submitted();
		this.isometricRequests.submitted();
		this.regeneratePanes(false);
	}

	// Both panes, whose tiles wait together for both READY drafts.
	private void regeneratePanes(boolean resize) {
		ReadyPreviewHold.around(hold -> {
			if (this.preview != null) this.preview.regenerate(hold);
			if (this.preview3D != null) this.preview3D.regenerate(resize, hold);
		});
	}

	@Override
	public void init() {
		super.init();
		boolean resize = this.screen.resizing();
		if (!resize) this.closePreviews();
		this.updateFluvialDraft();
		this.reveal.latch(this.fluvialCoordinator());
		this.screen.fluvialCoordinator().setDrawnChangedListener(() -> {
			this.updateFitAvailability();
			this.regenerateNow();
		});

		int startX = this.left.getColumnLeft();
		int totalWidth = (this.right.getColumnLeft() + this.right.getColumnWidth()) - startX;
		PreviewColumnsLayout layout = PreviewColumnsLayout.fit(this.screen.width, this.screen.height, startX, totalWidth,
			this.left.getColumnTop(), this.realisticPreset());

		this.right.setX(-9999);
		this.right.setColumnWidth(0);

		double oldZoom = this.zoom == null ? -1 : this.zoom.getValue();
		double oldZoom3D = this.zoom3D == null ? -1 : this.zoom3D.getValue();
		this.createPreviewControls();
		if (resize && oldZoom >= 0) this.zoom.setValue(oldZoom);
		if (resize && oldZoom3D >= 0) this.zoom3D.setValue(oldZoom3D);
		this.initLeftPreviewColumn(layout.left(), layout.size(), resize);
		this.initRightPreviewColumn(layout.right(), layout.size(), resize);

		this.left.setX(layout.settingsX());
		this.left.setColumnWidth(layout.settingsWidth());
	}

	private void createPreviewControls() {
		this.zoom = new PreviewZoomSlider(this.zoom, this.mapFit, this.mapRequests, Util::getMillis);
		this.zoom.setValue((this.zoom.getLerpedValue() - 1.0D) / 99.0D);
		this.renderMode = PresetWidgets.createEnumCycle(ImmutableList.copyOf(RenderMode.values()), this.renderMode != null ? this.renderMode.getValue() : RenderMode.BIOME_TYPE, RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, (button, value) -> {
			fitRenderModeLabel(button);
			if (value.fluvialFacts()) this.preview.regenerate();
			else this.preview.redraw();
		});
		this.zoom3D = new PreviewZoomSlider(this.zoom3D, this.isometricFit, this.isometricRequests, Util::getMillis);
		this.zoom3D.setValue((this.zoom3D.getLerpedValue() - 1.0D) / 99.0D);
		this.renderMode3D = PresetWidgets.createEnumCycle(ImmutableList.copyOf(RenderMode.values()), this.renderMode3D != null ? this.renderMode3D.getValue() : RenderMode.HYPSOMETRIC, RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, (button, value) -> {
			fitRenderModeLabel(button);
			if (value.fluvialFacts()) this.preview3D.regenerate();
			else this.preview3D.redraw();
		});
		this.seed = PresetWidgets.createRandomButton(RTFTranslationKeys.GUI_BUTTON_SEED, (int) this.screen.getSettings().options().seed(), (i) -> {
			this.screen.setSeed(i);
			this.regenerate();
		});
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
		fitRenderModeLabel(this.renderMode);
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
		this.position(this.seed, column.x(), column.controlY(0), width);
		int fitWidth = PreviewColumnsLayout.pairedWidth(width);
		this.position(this.zoom3D, column.x(), column.controlY(1), column.paired() ? width - fitWidth - PreviewColumnsLayout.PAIR_GAP : width);
		this.position(this.renderMode3D, column.x(), column.controlY(2), width);
		fitRenderModeLabel(this.renderMode3D);
		if (this.realisticPreset()) {
			if (column.paired()) {
				this.position(this.fitIsland, column.x() + width - fitWidth, column.controlY(1), fitWidth);
			} else {
				this.position(this.fitIsland, column.x(), column.controlY(3), width);
			}
			this.updateFitAvailability();
			this.screen.addWidgetToScreen(this.fitIsland);
		}
		this.screen.addWidgetToScreen(this.preview3D);
		this.screen.addWidgetToScreen(this.seed);
		this.screen.addWidgetToScreen(this.zoom3D);
		this.screen.addWidgetToScreen(this.renderMode3D);
		this.regeneratePanes(reuse);
	}

	// A narrow preview column shows the view's name alone, or cut, with the full label on hover.
	private static void fitRenderModeLabel(CycleButton<RenderMode> button) {
		FittedCycleLabel.apply(button, Component.translatable(RTFTranslationKeys.GUI_BUTTON_RENDER_MODE),
			value -> Component.translatable(RTFTranslationKeys.enumValue(value)),
			Component.translatable(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_RENDER_MODE)), Minecraft.getInstance().font::width);
	}

	private void position(AbstractWidget widget, int x, int y, int width) {
		widget.setX(x);
		widget.setY(y);
		widget.setWidth(width);
		widget.setHeight(PreviewColumnsLayout.CONTROL_HEIGHT);
	}

	// Preview tiles run on the pool for contexts that only predict terrain, through the executor of their request. The overlay is
	// always passed explicitly: the overload without it would take the overlay of a running server level with an equal preset.
	static GeneratorContext makePreviewContext(Preset preset, HolderGetter<Noise> noises, int seed, int tileSize, int batchCount, Executor executor, @Nullable FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeUncached(preset, noises, seed, tileSize, 0, batchCount, overlay);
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
		var draft = this.screen.fluvialDraft(current, seed);
		var placement = FluvialEstimateSession.Placement.of(current.filters().erosion);
		this.screen.fluvialCoordinator().updateDraft(this.realisticPreset(), draft, placement);
		this.updateFullModeEstimate(draft, placement);
	}

	// The time forecast only exists for the full mode; both modes check memory, so Quick Hydrology runs the estimate too.
	private void updateFullModeEstimate(@Nullable FluvialDraft draft, FluvialEstimateSession.Placement placement) {
		var session = this.screen.estimateSession();
		var confirm = draft == null ? null : this.fluvialCoordinator().spawnConfirmation(draft);
		if (draft == null) {
			session.update(null, null);
			return;
		}
		Preset current = this.preset.getPreset();
		// Quick mode has no ETA: its estimate is the memory check and, after an automatic spawn change, the primary island.
		Object shown = draft.fastMode() ? draft : FluvialEstimateSession.Inputs.of(draft, current.fluvialErosion(),
			current.world().properties.spawnType, placement, session.key(), this::sameIsland);
		FluvialEstimateTracking.update(session, this.fluvialCoordinator(), shown, confirm, (cancelled, primary) -> {
			var frozen = this.frozenRequest();
			var options = new FluvialPreparationOptions(draft.timeBudgetSeconds());
			// The primary island only counts for the key it was found under, so a preset that changed since then reports none.
			var proof = primary != null && !draft.selectedSpawn() && shown.equals(estimateKeyOf(frozen.preset(), draft.seed(), options)) ? primary : null;
			return this.screen.realisticPreparation().estimateFullMode(frozen.preset(), frozen.noises(), draft.seed(),
				options, cancelled, proof);
		});
	}

	@Nullable
	private static Object estimateKeyOf(Preset frozen, long seed, FluvialPreparationOptions options) {
		var draft = RealisticPreparation.draft(frozen, seed, options);
		if (draft == null) return null;
		if (draft.fastMode()) return draft;
		return FluvialEstimateSession.Inputs.of(draft, frozen.fluvialErosion(), frozen.world().properties.spawnType,
			FluvialEstimateSession.Placement.of(frozen.filters().erosion), null,
			(fromSeed, input, fromX, fromZ, toX, toZ) -> false);
	}

	// Whether island 0 of the result on display, computed for this seed and terrain, holds both blocks.
	private boolean sameIsland(long seed, String inputFingerprint, int fromX, int fromZ, int toX, int toZ) {
		FluvialResult drawn = this.fluvialCoordinator().drawnResult();
		if (drawn == null || drawn.identity().seed() != seed || !drawn.identity().inputFingerprint().equals(inputFingerprint)) return false;
		return drawn.ownsAnchor(fromX, fromZ) && drawn.ownsAnchor(toX, toZ);
	}

	protected final FluvialPreviewCoordinator fluvialCoordinator() {
		return this.screen.fluvialCoordinator();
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
			var coordinator = this.fluvialCoordinator();
			if (!identity.equals(coordinator.drawnIdentity())) return;
			if (coordinator.state() == FluvialPreviewState.PUBLISHING || coordinator.awaitingFrames()) {
				coordinator.frameFailed(cause);
			} else {
				var settings = this.preset.getPreset().fluvialErosion();
				coordinator.logFrameFailure(settings.fastMode, settings.quality == null ? "CUSTOM" : settings.quality.name(), cause);
			}
		});
	}

	protected final void setSeedInputLocked(boolean locked) {
		if (this.seed != null) this.seed.active = !locked;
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
		this.updateFluvialDraft();
		// A settings change between rendering the footer and clicking it can invalidate the check.
		var estimate = this.screen.estimateSession();
		if (!estimate.allowsStart()) return;
		estimate.suspend();
		var frozen = this.frozenRequest();
		estimate.start(this.fluvialCoordinator(), this.screen.realisticPreparation().computation(frozen.preset(), frozen.noises()));
	}

	private record FrozenRequest(Preset preset, HolderGetter<Noise> noises) {
	}

	private FrozenRequest frozenRequest() {
		WorldCreationContext settings = this.screen.getSettings();
		var registries = settings.worldgenLoadContext();
		HolderLookup.Provider provider = this.preset.getPreset().buildPatch(registries);
		Preset frozen = provider.lookupOrThrow(RTFRegistries.PRESET).getOrThrow(Preset.KEY).value();
		return new FrozenRequest(frozen, provider.lookupOrThrow(RTFRegistries.NOISE));
	}

	/** Whether this page covers its previews with the computation's status while there is no current result (the REALISTIC page). */
	protected boolean showsFluvialMask() {
		return false;
	}

	/** Before the screen draws its widgets: the 3D pane paints a waiting frame, then both panes take one reading of the state. */
	void beginRenderPass() {
		long now = Util.getMillis();
		var coordinator = this.fluvialCoordinator();
		// Keep the in-flight panes alive until both have reported the verified result.
		var ready = coordinator.awaitingFrames() ? null : coordinator.readyFacts();
		if (!java.util.Objects.equals(ready, this.lastLayerReady)) {
			this.lastLayerReady = ready;
			if (ready != null) {
				if (this.preview != null && this.renderMode.getValue().fluvialFacts()) this.preview.regenerate();
				// The 3D pane draws the READY ground and water in every view; the map needs READY only for a fact view's colours.
				if (this.preview3D != null) this.preview3D.regenerate();
			}
		}
		boolean map = this.preview != null && this.mapRequests.poll(now);
		boolean isometric = this.preview3D != null && this.isometricRequests.poll(now);
		if (map || isometric) {
			ReadyPreviewHold.around(hold -> {
				if (map) this.preview.regenerate(hold);
				if (isometric) this.preview3D.regenerate(false, hold);
			});
		}
		if (this.preview != null) this.preview.refine(ready);
		if (this.preview3D != null) this.preview3D.refine(ready);
		this.reveal.beginPass(() -> {
			if (this.preview3D != null) this.preview3D.paintPending();
		}, coordinator);
		if (!this.reveal.state().busy()) this.screen.estimateSession().startFinished(this.reveal.display().failure());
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
		this.fitCenterX = this.preview.centerX = (int) (((long) box[0] + box[2]) / 2);
		this.fitCenterZ = this.preview.centerZ = (int) (((long) box[1] + box[3]) / 2);
		FitIslandView.Choice choice = FitIslandView.choose(box);
		double sliderValue = (choice.zoom() - 1.0D) / 99.0D;
		this.zoom.setValue(sliderValue);
		this.zoom3D.setValue(sliderValue);
		this.mapFit.fit(choice);
		this.isometricFit.fit(choice);
		this.regenerateNow();
	}

	// A zoom slider asks its own pane for a frame, which comes once the slider stops rather than for every step it passes.
	static final class PreviewZoomSlider extends Slider {
		private final FitIslandView fit;
		private final ViewportRequests requests;
		private final LongSupplier clock;

		PreviewZoomSlider(@Nullable Slider previous, FitIslandView fit, ViewportRequests requests, LongSupplier clock) {
			super(-1, -1, -1, -1, previous == null ? 68 : (int) previous.getLerpedValue(), 1, 100,
				Component.translatable(RTFTranslationKeys.GUI_SLIDER_ZOOM), Slider.Format.INT, null);
			this.fit = fit;
			this.requests = requests;
			this.clock = clock;
			this.setTooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_SLIDER_ZOOM)));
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
			if (this.fit.manualZoom() || this.getValue() != previous) this.requests.changed(this.clock.getAsLong());
		}
	}

	// The computation's panel in place of a preview while REALISTIC has no result to show it, a badge in the corner of the previews on
	// the other pages, and the mask lifting off in steps when a READY result comes in. Returns whether the panel covers the preview.
	private boolean renderFluvialStatus(GuiGraphics guiGraphics, AbstractWidget preview, FluvialCalcPanel.Side side, boolean hasUnderlay,
		FluvialProgressBar.Smooth smooth) {
		boolean covered = this.drawFluvialStatus(guiGraphics, preview, side, hasUnderlay, smooth);
		this.details(preview).render(preview);
		return covered;
	}

	private boolean drawFluvialStatus(GuiGraphics guiGraphics, AbstractWidget preview, FluvialCalcPanel.Side side, boolean hasUnderlay,
		FluvialProgressBar.Smooth smooth) {
		FluvialPreviewCoordinator coordinator = this.fluvialCoordinator();
		this.announceFailure(coordinator);
		PreviewRevealLatch.Cover cover = this.reveal.cover(this.showsFluvialMask());
		int x = preview.getX();
		int y = preview.getY();
		int width = preview.getWidth();
		int height = preview.getHeight();
		long now = Util.getMillis();
		var display = this.reveal.display();
		Throwable failure = display.failure() != null ? display.failure() : display.previewNotice();
		String detail = FluvialMessages.hasDetail(failure) ? FluvialMessages.detail(failure).getString() : null;
		if (cover != PreviewRevealLatch.Cover.MASK) this.showDetails(preview, detail);
		if (cover == PreviewRevealLatch.Cover.NONE) {
			if (this.maskShown && this.reveal.state() == FluvialPreviewState.READY) this.revealStart = now;
			this.maskShown = false;
			int alpha = this.revealStart == Long.MIN_VALUE ? 0 : FluvialCalcPanel.revealAlpha(now - this.revealStart);
			if (alpha > 0) guiGraphics.fill(x, y, x + width, y + height, alpha << 24 | FluvialUiPalette.PANEL_SCRIM & 0xFFFFFF);
			return false;
		}
		this.maskShown = cover == PreviewRevealLatch.Cover.MASK;
		this.revealStart = Long.MIN_VALUE;
		FluvialCanvas canvas = FluvialCanvas.of(guiGraphics, Minecraft.getInstance().font);
		FluvialCalcPanel.View view = this.fluvialView();
		if (cover == PreviewRevealLatch.Cover.STATUS_LINE) {
			FluvialStatusBadge.draw(canvas, x + 3, y + 3, width - 6, view.tone(), FluvialCalcPanel.badge(view), now);
			return false;
		}
		boolean omitted = FluvialCalcPanel.draw(canvas, view, side, x, y, width, height, hasUnderlay, smooth, now);
		this.showDetails(preview, detail != null ? detail : FluvialCalcPanel.hover(view, side, omitted));
		return true;
	}

	// What the panel shows this pass, from the state and the progress latched for it.
	private FluvialCalcPanel.View fluvialView() {
		var display = this.reveal.display();
		FluvialPreviewState state = display.state();
		String error = display.error();
		boolean explained = state == FluvialPreviewState.FAILED || (state == FluvialPreviewState.STALE && !error.isEmpty());
		String message = explained ? FluvialMessages.describe(display.failure(), error).getString() : null;
		boolean refused = state == FluvialPreviewState.FAILED && FluvialMessages.refused(display.failure());
		return new FluvialCalcPanel.View(state, refused, this.reveal.progress(), message, state.busy() ? this.fluvialRun() : null, editorLocale(),
			this.fluvialCoordinator().hasResult(), display.previewFailed());
	}

	private FluvialCalcPanel.Run fluvialRun() {
		var settings = this.preset.getPreset().fluvialErosion();
		return new FluvialCalcPanel.Run(Component.translatable(RTFTranslationKeys.enumValue(settings.quality)).getString(), settings.landscapeAge,
			// The seed as the seed button shows it, so the player can match the two.
			settings.fastMode, (int) this.screen.getSettings().options().seed(), settings.evolutionSeed);
	}

	private static Locale editorLocale() {
		return RealisticRefusalScreen.locale(Minecraft.getInstance().getLanguageManager().getSelected());
	}

	// The panel's full text on hover when it had to leave some out or says something only there, and no hover text otherwise.
	private void showDetails(AbstractWidget preview, @Nullable String details) {
		this.details(preview).set(details);
	}

	private PreviewDetailsTooltip details(AbstractWidget preview) {
		return this.shownDetails.computeIfAbsent(preview, key -> new PreviewDetailsTooltip(DETAILS_DELAY));
	}

	// Announce each failed Start once. Estimates remain in the settings row without raising a toast.
	private void announceFailure(FluvialPreviewCoordinator coordinator) {
		var display = this.reveal.display();
		Throwable failure = display.failure();
		String error = display.error();
		if (error.isEmpty() || display.state().busy()) {
			return;
		}
		Object token = failure != null ? failure : error;
		if (!this.screen.announce(token)) {
			return;
		}
		if (display.draftBound()) {
			Minecraft minecraft = Minecraft.getInstance();
			var toast = WrappedToast.of(minecraft.font, SystemToastId.PACK_LOAD_FAILURE, Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REFUSED),
				FluvialMessages.describe(failure, error), minecraft.getWindow().getGuiScaledWidth(), StatusTone.REFUSED);
			minecraft.getToasts().addToast(new RefusalToast(coordinator, failure, toast, this.screen.notices()));
			return;
		}
		boolean refused = FluvialMessages.refused(failure);
		Toasts.notify(FluvialCalcPanel.failureTitleKey(display.previewFailed(), refused),
			FluvialMessages.describe(failure, error), SystemToastId.PACK_LOAD_FAILURE, refused ? StatusTone.REFUSED : StatusTone.FAILED);
	}

	// A queued or visible notice must stop drawing as soon as its draft changes, another Start replaces it or the editor visit it was queued in ends.
	record RefusalToast(FluvialPreviewCoordinator coordinator, Throwable failure, Toast notice, EditorNoticeScope scope) implements Toast {
		@Override public int width() { return this.notice.width(); }
		@Override public int height() { return this.notice.height(); }
		@Override public Object getToken() { return this.notice.getToken(); }

		@Override
		public Visibility render(GuiGraphics graphics, ToastComponent toasts, long time) {
			return this.scope.open() && this.coordinator.display().failure() == this.failure ? this.notice.render(graphics, toasts, time) : Visibility.HIDE;
		}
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

	// The legend under a preview, in a recessed well: other scripts at full size, Latin labels at a size on whole screen pixels.
	private static void drawPreviewLegend(GuiGraphics graphics, Component[] labels, String[] values, int x, int previewBottom,
		int columnWidth, boolean rightAligned) {
		List<String> text = java.util.Arrays.stream(labels).map(Component::getString).toList();
		float scale = legendScale(text);
		int lineHeight = PreviewLegendLayout.LINE_HEIGHT;
		int availableWidth = PreviewLegendLayout.textWidth(columnWidth, scale);
		Font font = Minecraft.getInstance().font;
		FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
		int labelWidth = rightAligned ? 0 : PreviewLegendLayout.labelWidth(text, availableWidth, font::width);
		FluvialPanel.drawWell(canvas, x, previewBottom, columnWidth, scaledHeight(labels.length, scale) + 2 * PreviewLegendLayout.WELL_PAD);
		int left = x + PreviewLegendLayout.INSET;
		int top = previewBottom + PreviewLegendLayout.WELL_PAD;
		for (int i = 0; i < labels.length; i++) {
			int y = i * lineHeight;
			if (rightAligned) {
				var line = PreviewLegendLayout.fitRight(text.get(i), values[i], availableWidth, font::width);
				canvas.scaledText(line.value(), left, top, scale, line.valueX(), y, FluvialUiPalette.TEXT_PRIMARY);
				canvas.scaledText(line.suffix(), left, top, scale, line.suffixX(), y, FluvialUiPalette.TEXT_MUTED);
			} else {
				String label = PreviewLegendLayout.shorten(text.get(i), labelWidth, font::width);
				String value = PreviewLegendLayout.shorten(values[i], availableWidth - labelWidth, font::width);
				canvas.scaledText(label, left, top, scale, 0, y, FluvialUiPalette.TEXT_MUTED);
				canvas.scaledText(value, left, top, scale, labelWidth, y, FluvialUiPalette.TEXT_PRIMARY);
			}
		}
	}

	// How tall these many legend lines are in GUI pixels at this scale, from the first line's top to the last glyph's foot.
	private static int scaledHeight(int lines, float scale) {
		return (int) Math.ceil(((lines - 1) * PreviewLegendLayout.LINE_HEIGHT + PreviewLegendLayout.GLYPH_HEIGHT) * scale);
	}

	// The strip at the top of both previews: a held failure, or else the islands a READY result left to RTF's own terrain, or else
	// the islands its Start left out; either way followed by a neighbour search that stopped at its limit.
	private void renderHeldFluvialFailure(GuiGraphics graphics, int x, int y, int width) {
		var coordinator = this.fluvialCoordinator();
		if (!this.reveal.realistic() || this.reveal.state() != FluvialPreviewState.READY) {
			return;
		}
		Font font = Minecraft.getInstance().font;
		var display = this.reveal.display();
		if (display.error().isEmpty()) {
			if (display.previewNotice() != null) {
				Preview.renderStrip(graphics, font, FluvialMessages.previewNotice(display.previewNotice()), StatusTone.QUEUED, x, y, width);
				return;
			}
			Component summary = summaryNotice(coordinator.drawnResult());
			if (summary == null) return;
			// A skipped island is the stronger news: the strip is in the stale colour whenever one is among the notices.
			Preview.renderStrip(graphics, font, summary, skippedNotice(coordinator.drawnResult()) == null ? StatusTone.QUEUED : StatusTone.STALE, x, y, width);
			return;
		}
		var message = FluvialMessages.describe(display.failure(), display.error());
		Preview.renderStrip(graphics, font, message, FluvialMessages.refused(display.failure()) ? StatusTone.REFUSED : StatusTone.FAILED, x, y, width);
	}

	// The legend entry for uncomputed ground, in the preview's lower left corner: a hatched swatch and its name. Returns the box's top.
	private static int renderUncomputedKey(GuiGraphics graphics, int x, int y, int width, int height) {
		Font font = Minecraft.getInstance().font;
		FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
		String label = Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_UNCOMPUTED).getString();
		float scale = legendScale(List.of(label));
		// The text wraps when it no longer fits beside the swatch, as it can at a low GUI scale, where it is drawn larger.
		int textSpace = (int) ((width - 4 - KEY_TEXT_X - 3) / scale);
		List<String> lines = PreviewLegendLayout.keyLines(label, font::width, textSpace, editorLocale());
		int textWidth = lines.stream().mapToInt(font::width).max().orElse(0);
		int textHeight = scaledHeight(lines.size(), scale);
		int boxWidth = Math.min(width - 4, KEY_TEXT_X + (int) Math.ceil(textWidth * scale) + 3);
		int boxHeight = Math.max(KEY_SWATCH, textHeight) + 6;
		int left = x + 2;
		int top = y + height - boxHeight - 2;
		keyBox(canvas, left, top, boxWidth, boxHeight);
		int swatchTop = top + (boxHeight - KEY_SWATCH) / 2;
		for (int sz = 0; sz < KEY_SWATCH; sz++) {
			for (int sx = 0; sx < KEY_SWATCH; sx++) {
				int color = UncomputedShade.apply(0xFF5E8C3E, sx, sz);
				canvas.fill(left + 3 + sx, swatchTop + sz, left + 4 + sx, swatchTop + sz + 1, color);
			}
		}
		int textTop = top + (boxHeight - textHeight) / 2;
		for (int i = 0; i < lines.size(); i++) {
			canvas.scaledText(lines.get(i), left + KEY_TEXT_X, textTop, scale, 0, i * PreviewLegendLayout.LINE_HEIGHT, FluvialUiPalette.TEXT_PRIMARY);
		}
		return top;
	}

	private static final int KEY_SWATCH = 7;
	// Edge, gap, swatch, gap.
	private static final int KEY_TEXT_X = 3 + KEY_SWATCH + 3;

	// A key's box over the map: an ink edge round the panel's scrim.
	private static void keyBox(FluvialCanvas canvas, int left, int top, int width, int height) {
		canvas.fill(left, top, left + width, top + height, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(left + 1, top + 1, left + width - 1, top + height - 1, FluvialUiPalette.PANEL_SCRIM);
	}

	private static boolean flowShown(@Nullable ReadyPreviewFacts.Grid facts, RenderMode mode, int size, FluvialPreviewCoordinator coordinator) {
		var grid = shownFacts(facts, size, coordinator);
		return mode == RenderMode.FLUVIAL_FLOW && grid != null && grid.colours(mode);
	}

	// The flow view's key, in the lower left corner above any uncomputed key: one solid swatch and a name per colour. Returns the box's top.
	private static int renderFlowKey(GuiGraphics graphics, int x, int bottom, int width) {
		Font font = Minecraft.getInstance().font;
		FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
		List<String> labels = FLOW_KEYS.stream().map(key -> Component.translatable(key.label()).getString()).toList();
		float scale = legendScale(labels);
		int textSpace = (int) ((width - 4 - KEY_TEXT_X - 3) / scale);
		Locale locale = editorLocale();
		List<List<String>> lines = labels.stream().map(label -> PreviewLegendLayout.keyLines(label, font::width, textSpace, locale)).toList();
		int textWidth = lines.stream().flatMap(List::stream).mapToInt(font::width).max().orElse(0);
		int[] heights = new int[lines.size()];
		int boxHeight = 4;
		for (int i = 0; i < heights.length; i++) {
			heights[i] = Math.max(KEY_SWATCH, scaledHeight(lines.get(i).size(), scale)) + 2;
			boxHeight += heights[i];
		}
		int boxWidth = Math.min(width - 4, KEY_TEXT_X + (int) Math.ceil(textWidth * scale) + 3);
		int left = x + 2;
		int top = bottom - boxHeight - 2;
		keyBox(canvas, left, top, boxWidth, boxHeight);
		int rowTop = top + 2;
		for (int i = 0; i < lines.size(); i++) {
			int swatchTop = rowTop + (heights[i] - KEY_SWATCH) / 2;
			canvas.fill(left + 3, swatchTop, left + 3 + KEY_SWATCH, swatchTop + KEY_SWATCH, argb(FLOW_KEYS.get(i).color()));
			int textTop = rowTop + (heights[i] - scaledHeight(lines.get(i).size(), scale)) / 2;
			for (int line = 0; line < lines.get(i).size(); line++) {
				canvas.scaledText(lines.get(i).get(line), left + KEY_TEXT_X, textTop, scale, 0, line * PreviewLegendLayout.LINE_HEIGHT,
					FluvialUiPalette.TEXT_PRIMARY);
			}
			rowTop += heights[i];
		}
		return top;
	}

	// The key shows a channel a little short of the brightest, as most channels on the map are.
	private static final float FLOW_KEY_AREA = 1048576.0F;

	/** One entry of the flow view's key: a colour the view paints water in (ABGR, as NativeImage stores it) and its name. */
	record FlowKey(int color, String label) {
	}

	static final List<FlowKey> FLOW_KEYS = List.of(
		new FlowKey(RenderMode.flowChannel(Double.NaN, FLOW_KEY_AREA), RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_CHANNEL),
		new FlowKey(RenderMode.FLOW_LAKE, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_LAKE),
		new FlowKey(RenderMode.FLOW_WETLAND, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_WETLAND),
		new FlowKey(RenderMode.FLOW_OUTLET, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_OUTLET));

	// NativeImage stores ABGR; GUI fills take ARGB.
	private static int argb(int abgr) {
		return (abgr & 0xFF00FF00) | ((abgr & 0xFF) << 16) | ((abgr >>> 16) & 0xFF);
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

	/** One island has its own sentence; several are counted. */
	static Component uncertifiedNotice(int islands) {
		return islands == 1 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLAND)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLANDS, islands);
	}

	/** One island has its own sentence; several are counted. */
	static Component uncertifiedKeptNotice(int islands) {
		return islands == 1 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLAND)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLANDS, islands);
	}

	/** The islands a READY result skipped and left to RTF's own terrain or rivers, one sentence for each reason; null when it skipped none. */
	@Nullable
	static Component skippedNotice(@Nullable FluvialResult result) {
		var uncertified = uncertifiedCounts(result);
		return skippedNotice(tooLargeIslands(result), uncertified.quickHydrology(), uncertified.keepingRtfRivers());
	}

	@Nullable
	private static Component skippedNotice(int tooLarge, int quick, int kept) {
		return joinedNotices(joinedNotices(tooLarge == 0 ? null : tooLargeNotice(tooLarge), quick == 0 ? null : uncertifiedNotice(quick)),
			kept == 0 ? null : uncertifiedKeptNotice(kept));
	}

	/**
	 * Everything a READY result has to say about the islands it left out: the ones it skipped, then the ones its time limit or its
	 * spawn-first policy deferred, then a neighbour search that stopped at its limit. Each shows whenever it applies; null when none does.
	 */
	@Nullable
	static Component summaryNotice(@Nullable FluvialResult result) {
		var uncertified = uncertifiedCounts(result);
		return summaryNotice(tooLargeIslands(result), uncertified.quickHydrology(), uncertified.keepingRtfRivers(), dispatch(result));
	}

	@Nullable
	static Component summaryNotice(int tooLarge, int quick, int kept, @Nullable FluvialPreparationDispatch dispatch) {
		Component skipped = skippedNotice(tooLarge, quick, kept);
		return joinedNotices(joinedNotices(skipped, deferredNotice(dispatch)), searchStoppedNotice(dispatch));
	}

	/**
	 * The islands a Start left out, from its creation receipt: an exploration world's spawn island is ready and its neighbours are
	 * computed in the world; a fixed set's time limit stops after some, and the rest keep RTF rivers. Null when it left none.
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

	/** A Start whose neighbour search stopped at a limit says so: only the islands it found are included. Null otherwise. */
	@Nullable
	static Component searchStoppedNotice(@Nullable FluvialPreparationDispatch dispatch) {
		return dispatch == null || dispatch.neighborDiscoveryComplete() ? null : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_SEARCH_STOPPED);
	}

	/** Two notices as one strip text, joined as the language joins sentences; either may be missing. */
	@Nullable
	static Component joinedNotices(@Nullable Component first, @Nullable Component second) {
		if (first == null) return second;
		if (second == null) return first;
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_NOTICES, first, second);
	}

	/** The creation receipt of an editor Start, or null for a result without one. */
	@Nullable
	static FluvialPreparationDispatch dispatch(@Nullable FluvialResult result) {
		return result instanceof RealisticPreparation.ServiceResult service ? service.prepared().dispatch() : null;
	}

	/** Islands whose full-mode river network could not be certified: how many end up with Quick Hydrology, and how many keep RTF rivers. */
	record UncertifiedCounts(int quickHydrology, int keepingRtfRivers) {
	}

	/** From the result and the settings it was prepared with, never from the editor's current ones. */
	static UncertifiedCounts uncertifiedCounts(@Nullable FluvialResult result) {
		if (!(result instanceof RealisticPreparation.ServiceResult service)) {
			return new UncertifiedCounts(0, 0);
		}
		var identity = service.identity();
		return uncertifiedCounts(service.prepared(), identity.policy(), identity.fastMode());
	}

	/**
	 * An exploration world computes a skipped neighbour with Quick Hydrology when it reaches it. A fixed set never explores: Start has
	 * already computed a neighbour that full mode refused with Quick Hydrology, which a result not asked for Quick Hydrology shows as
	 * a member of that profile, and a skip that is left had neither, so it keeps RTF rivers.
	 */
	static UncertifiedCounts uncertifiedCounts(FluvialPreparationResult prepared, FluvialWorldPolicy policy, boolean requestedFast) {
		int skipped = (int) prepared.skippedCandidates().stream()
			.filter(skip -> skip.reason() == FluvialPreparationResult.SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED).count();
		if (policy != FluvialWorldPolicy.PRECOMPUTED_SET_ONLY) {
			return new UncertifiedCounts(skipped, 0);
		}
		int fallbacks = requestedFast ? 0 : (int) prepared.canonicalLandmasses().values().stream().filter(landmass -> landmass.profile().isFast()).count();
		return new UncertifiedCounts(fallbacks, skipped);
	}

	/** The spawn line of the 2D legend: the chosen block, or the spawn type by the name its button shows. */
	static String spawnLegend(WorldSettings.Properties properties) {
		return properties.spawnType == SpawnType.USER_SELECTED ? properties.spawnX + ":" + properties.spawnZ
			: Component.translatable(RTFTranslationKeys.enumValue(properties.spawnType)).getString();
	}

	static int tooLargeIslands(@Nullable FluvialResult result) {
		return result instanceof RealisticPreparation.ServiceResult service ? service.prepared().tooLargeIslands().size() : 0;
	}

	public class Preview extends Button {
		// The strip across the preview's top: up to three lines at the language's breaks in the state's colours, and a last line that
		// still does not fit scrolling as the single line did before.
		private static void renderStrip(GuiGraphics graphics, Font font, Component text, StatusTone tone, int x, int y, int width) {
			FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
			int left = x + PreviewStrip.TEXT_LEFT;
			int right = x + width - PreviewStrip.TEXT_RIGHT;
			List<String> lines = PreviewStrip.lines(text.getString(), font::width, right - left, editorLocale());
			FluvialPanel.drawStrip(canvas, x, y, width, PreviewStrip.height(lines.size()), tone, Util.getMillis());
			for (int i = 0; i < lines.size(); i++) {
				int lineY = y + PreviewStrip.TEXT_TOP + i * PreviewStrip.LINE_HEIGHT;
				String line = lines.get(i);
				if (font.width(line) <= right - left) {
					canvas.text(line, left, lineY, tone.badgeText);
				} else {
					renderScrollingString(graphics, font, Component.literal(line), left, lineY - 1, right, lineY + 9, tone.badgeText);
				}
			}
		}

	    private static final int FACTOR = PreviewScale.MAP_TILE_FACTOR;
	    public static final int SIZE = PreviewScale.MAP_SAMPLE_RESOLUTION;
	    private DynamicTexture texture = new DynamicTexture(new NativeImage(SIZE, SIZE, true));
	    private ResourceLocation textureId = Minecraft.getInstance().getTextureManager().register(RTFCommon.MOD_ID + "-preview-" + Integer.toUnsignedString(System.identityHashCode(this)), this.texture);
	    private final PreviewSession session = new PreviewSession();
	    private final FluvialProgressBar.Smooth gauge = new FluvialProgressBar.Smooth();
	    private Tile tile;
	    @Nullable
	    private RealisticMarks marks;
	    private ReadyPreviewFacts.Grid facts;
	    private boolean showsSpawnCenter;
	    private int spawnCenterX, spawnCenterZ;
	    // The view's centre, which a drag moves at once, and the centre of the frame on display, which follows when it arrives.
	    private int centerX, centerZ;
	    private int frameCenterX, frameCenterZ;
	    private int sampleScale;
	    private boolean initialized;
	    private boolean hasSelectedSpawn;
	    // The READY colours of a fact view: coarse at once, then exact tile by tile.
	    private final ReadyPreviewRefiner refiner = new ReadyPreviewRefiner("map", 150);
	    // The READY layer of a frame whose tile is still to come.
	    private final ReadyPreviewDraft draft = new ReadyPreviewDraft("map");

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
	        super(x, y, width, height, CommonComponents.EMPTY, (b) -> {}, DEFAULT_NARRATION);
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
	    	ReadyPreviewHold.around(this::regenerate);
	    }

	    void regenerate(ReadyPreviewHold hold) {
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
	        GeneratorContext generatorContext = makePreviewContext(preset, noises, (int) settings.options().seed(), FACTOR, config.batchCount(), hold.executor(this.session.executor(generation, ThreadPools.BACKGROUND)), PresetEditorPage.this.previewOverlay());

	        int sampleScale;
	        int frameCenterX;
	        int frameCenterZ;
	        RenderMode renderMode;
	        Levels levels;
	        CompletableFuture<Tile> frame;
	        try {
		        if (!this.initialized) {
		        	this.centerX = 0;
		        	this.centerZ = 0;
		        	if (properties.spawnType == SpawnType.CONTINENT_CENTER) {
		        		long nearestContinentCenter = generatorContext.lookup.getHeightmap().continent().getNearestCenter(0, 0);
		        		this.centerX = PosUtil.unpackLeft(nearestContinentCenter);
		        		this.centerZ = PosUtil.unpackRight(nearestContinentCenter);
		        	} else if (properties.spawnType == SpawnType.USER_SELECTED) {
		        		this.centerX = properties.spawnX;
		        		this.centerZ = properties.spawnZ;
		        	}
					if (PresetEditorPage.this.realisticPreset() && (PresetEditorPage.this.mapFit.fitted() || PresetEditorPage.this.isometricFit.fitted())) {
						this.centerX = PresetEditorPage.this.fitCenterX;
						this.centerZ = PresetEditorPage.this.fitCenterZ;
					}
		        	this.initialized = true;
		        }
		        this.updateSpawnLegend(properties);
		        if (preset.rivers().hydrologyMode == HydrologyMode.REALISTIC) {
		        	BlockPos center = properties.spawnType.getSearchCenter(generatorContext);
		        	this.spawnCenterX = center.getX();
		        	this.spawnCenterZ = center.getZ();
		        	this.showsSpawnCenter = properties.spawnType != SpawnType.USER_SELECTED;
		        } else {
		        	this.showsSpawnCenter = false;
		        }

		        sampleScale = this.getZoom();
		        frameCenterX = this.centerX;
		        frameCenterZ = this.centerZ;
		        renderMode = PresetEditorPage.this.renderMode.getValue();
		        levels = new Levels(properties.terrainScaler(), properties.seaLevel);
		        frame = generatorContext.generator.generateZoomed(frameCenterX, frameCenterZ, sampleScale, false);
	        } catch (RuntimeException e) {
	        	GeneratorContext.closeQuietly(generatorContext);
	        	throw e;
	        }
	        float origin = SIZE * sampleScale / 2.0F;
	        var coordinator = PresetEditorPage.this.fluvialCoordinator();
	        var ready = renderMode.fluvialFacts() ? coordinator.readyFacts() : null;
	        var facts = this.refiner.start(ready, renderMode, false, frameCenterX - origin, frameCenterZ - origin, sampleScale, SIZE,
	        	() -> this.session.isCurrent(generation) && ready != null && coordinator.isReady(ready));
	        // The marks need no tile, so they draw the READY layer before it comes.
	        var marks = RealisticMarks.async(frameResult, frameCenterX - origin, frameCenterZ - origin, sampleScale, SIZE,
	        	() -> this.session.isCurrent(generation), ThreadPools.BACKGROUND);
	        boolean drafting = frameResult != null && coordinator.readyFacts() != null;
	        this.draft.request(generation, drafting);
	        var draftFrame = facts.first().thenCombine(marks, (grid, frameMarks) -> new MarkedTile(null, frameMarks, grid));
	        if (drafting) hold.await(draftFrame);
	        draftFrame.thenAccept(drafted -> Minecraft.getInstance().execute(() -> this.applyDraft(generation, drafted, frameCenterX, frameCenterZ, sampleScale)));
	        this.session.track(generation, frame, () -> GeneratorContext.closeQuietly(generatorContext))
				.thenCombine(marks, (tile, frameMarks) -> new MarkedTile(tile, frameMarks, null))
				.thenCombine(facts.first(), (marked, grid) -> new MarkedTile(marked.tile(), marked.marks(), grid))
	        	.thenAccept(marked -> Minecraft.getInstance().execute(() -> this.applyFrame(generation, marked, frameCenterX, frameCenterZ, sampleScale, levels, overlayIdentity)))
				.exceptionally(error -> {
					Minecraft.getInstance().execute(() -> {
						this.draft.failed(generation);
						PresetEditorPage.this.frameSettled(PresetEditorPage.this.mapRequests, this.session, generation);
					});
					PresetEditorPage.this.reportFrameFailure(this.session, generation, overlayIdentity, error);
					return null;
				});
	    }

	    private void applyFrame(long generation, MarkedTile marked, int centerX, int centerZ, int sampleScale, Levels levels, String overlayIdentity) {
	    	if (!this.session.isCurrent(generation)) {
	    		return;
	    	}
	    	this.tile = marked.tile();
	    	this.marks = marked.marks();
	    	if (!this.draft.framed(generation)) {
	    		this.facts = marked.facts();
	    		this.refiner.install();
	    	}
	    	this.frameCenterX = centerX;
	    	this.frameCenterZ = centerZ;
	    	this.sampleScale = sampleScale;
	    	this.paint(this.tile, PresetEditorPage.this.renderMode.getValue(), levels);
	    	PresetEditorPage.this.mapRequests.finished();
	    	PresetEditorPage.this.screen.fluvialCoordinator().frameShown(false, overlayIdentity);
	    }

	    // The READY layer of the frame on its way, until its tile fills in the rest; the frame then keeps the newest READY copy.
	    private void applyDraft(long generation, MarkedTile drafted, int centerX, int centerZ, int sampleScale) {
	    	if (!this.session.isCurrent(generation) || !this.draft.accepts(generation)) return;
	    	if (drafted.marks() == null && drafted.facts() == null) return;
	    	this.draft.show(generation);
	    	this.tile = null;
	    	this.marks = drafted.marks();
	    	this.facts = drafted.facts();
	    	this.refiner.install();
	    	this.frameCenterX = centerX;
	    	this.frameCenterZ = centerZ;
	    	this.sampleScale = sampleScale;
	    	this.paintDraft();
	    }

	    private void paintDraft() {
	    	NativeImage pixels = this.texture.getPixels();
	    	RenderMode mode = PresetEditorPage.this.renderMode.getValue();
	    	ReadyPreviewFacts.Grid grid = shownFacts(this.facts, SIZE, PresetEditorPage.this.fluvialCoordinator());
	    	ReadyPreviewFacts.Grid facts = grid != null && grid.colours(mode) ? grid : null;
	    	RealisticMarks marks = this.marks != null && this.marks.size() == SIZE ? this.marks : null;
	    	for (int z = 0; z < SIZE; z++) {
	    		for (int x = 0; x < SIZE; x++) pixels.setPixelRGBA(x, z, ReadyPreviewDraft.mapPixel(x, z, SIZE, facts, marks, ISLAND_OUTLINE));
	    	}
	    	this.texture.upload();
	    }

	    private void selectSpawn(int x, int z) {
	    	if (PresetEditorPage.this.fluvialCoordinator().state().busy()) {
	    		return;
	    	}
			PresetEditorPage page = PresetEditorPage.this;
			Preset current = page.preset.getPreset();
			boolean realistic = PresetEditorPage.selectSpawn(current, x, z, page::updateFluvialDraft, page::previewOverlayIdentity, () -> {
				this.regenerate();
				if (page.preview3D != null) page.preview3D.regenerate();
			});
			if (realistic) page.updateFitAvailability();
			this.updateSpawnLegend(current.world().properties);
	    }

	    private void beginPan(double mouseX, double mouseY) {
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
				PresetEditorPage.this.fitCenterX = this.centerX;
				PresetEditorPage.this.fitCenterZ = this.centerZ;
				PresetEditorPage.this.viewReleased();
			}
	    	return moved;
	    }

	    public void redraw() {
	    	if (this.tile == null) {
	    		if (this.draft.showing()) this.paintDraft();
	    		return;
	    	}
	    	WorldSettings.Properties properties = PresetEditorPage.this.preset.getPreset().world().properties;
	    	this.paint(this.tile, PresetEditorPage.this.renderMode.getValue(), new Levels(properties.terrainScaler(), properties.seaLevel));
	    }

	    // A finer copy of the READY colours on display, at most once per interval while the fact view is refined.
	    void refine(@Nullable FluvialPreviewCoordinator.ReadyFacts ready) {
	    	var grid = this.refiner.poll(ready, PresetEditorPage.this.renderMode.getValue().fluvialFacts());
	    	if (grid == null || this.tile == null && !this.draft.showing()) return;
	    	this.facts = grid;
	    	this.redraw();
	    }

	    private void paint(Tile tile, RenderMode renderMode, Levels levels) {
	        int stroke = 2;
	        int width = tile.getBlockSize().size();
	        int[] cache = new int[width * width];
	        NativeImage pixels = this.texture.getPixels();
	        RealisticMarks marks = this.marks != null && this.marks.size() == width ? this.marks : null;
	        ReadyPreviewFacts.Grid grid = shownFacts(this.facts, width, PresetEditorPage.this.fluvialCoordinator());
	        ReadyPreviewFacts.Grid facts = grid != null && grid.colours(renderMode) ? grid : null;
	        tile.iterate((cell, x, z) -> {
	            boolean interior = x >= stroke && z >= stroke && x < width - stroke && z < width - stroke;
	            int color = x < stroke || z < stroke || x >= width - stroke || z >= width - stroke
	                ? Color.BLACK.getRGB()
	                : renderMode.getColor(cell, levels);
	            if (facts != null && interior) color = facts.color(x, z, color);
	            if (marks != null && interior) {
	            	if (!marks.owned(x, z)) color = UncomputedShade.apply(color, x, z);
	            	if (facts == null) color = RealisticMarks.blendWater(color, marks.waterShade(x, z));
	            	if (marks.outline(x, z)) color = ISLAND_OUTLINE;
	            }
	            pixels.setPixelRGBA(x, z, color);
	            cache[z * width + x] = color;
	        });
	        PresetEditorPage.this.screen.setPreviewPixels(cache);
	        this.texture.upload();
	    }

	    public void close() throws Exception {
	    	this.session.close();
	    	this.refiner.close();
	    	Minecraft.getInstance().getTextureManager().release(this.textureId);
	    }

	    @Override
	    public boolean mouseClicked(double mouseX, double mouseY, int button) {
	    		if (button != 0 || !this.isMouseOver(mouseX, mouseY)) return false;
	    		this.beginPan(mouseX, mouseY);
	    		return true;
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
	    			PresetEditorPage.this.screen.minecraft.keyboardHandler.setClipboard(this.hoveredCoords);
	    		} else {
	    			this.selectSpawn(this.hoveredWorldX, this.hoveredWorldZ);
	    			PresetEditorPage.this.preview3D.redraw();
	    		}
	    		return true;
	    }

	    @Override
	    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
	    		if (!this.isMouseOver(mouseX, mouseY)) return false;
				if (scrollY == 0 && PresetEditorPage.this.mapFit.fitted()) return false;
				PresetEditorPage.this.mapFit.manualZoom();
	    		PresetEditorPage.this.zoom.setValue(Math.max(0.0D, Math.min(1.0D, PresetEditorPage.this.zoom.getValue() + (scrollY > 0 ? 0.05D : -0.05D))));
				PresetEditorPage.this.mapRequests.changed(Util.getMillis());
	    		return true;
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
	    	if (this.tile == null || shift.pixelX() != 0 || shift.pixelY() != 0) {
	    		// Ground no frame covers yet, or that a drag has uncovered, shows the empty base until the new frame arrives.
	    		FluvialPanel.drawEmpty(FluvialCanvas.of(guiGraphics, Minecraft.getInstance().font), x, y, this.width, this.height);
	    	}
	    	guiGraphics.enableScissor(x, y, x + this.width, y + this.height);
	    	guiGraphics.blit(this.textureId, x + shift.pixelX(), y + shift.pixelY(), 0, 0, this.width, this.height, this.width, this.height);
	    	guiGraphics.disableScissor();
	    	if (PresetEditorPage.this.renderFluvialStatus(guiGraphics, this, FluvialCalcPanel.Side.GAUGE, this.tile != null, this.gauge)) return;
	    	if (this.showsSpawnCenter && this.tile != null) {
	    		int mapWidth = this.tile.getBlockSize().size() * this.sampleScale;
	    		int markerX = x + this.width / 2 + NoiseUtil.round(((float) (this.spawnCenterX - this.centerX) / mapWidth) * this.width);
	    		int markerY = y + this.height / 2 + NoiseUtil.round(((float) (this.spawnCenterZ - this.centerZ) / mapWidth) * this.height);
	    		if (markerX >= x && markerX <= x + this.width && markerY >= y && markerY <= y + this.height) {
					SpawnCross.draw(FluvialCanvas.of(guiGraphics, Minecraft.getInstance().font), markerX, markerY, SpawnCross.SEARCH_START);
	    		}
	    	}
	    	if (this.hasSelectedSpawn && this.tile != null) {
	    		WorldSettings.Properties properties = PresetEditorPage.this.preset.getPreset().world().properties;
	    		int mapWidth = this.tile.getBlockSize().size() * this.sampleScale;
	    		int markerX = x + this.width / 2 + NoiseUtil.round(((float) (properties.spawnX - this.centerX) / mapWidth) * this.width);
	    		int markerY = y + this.height / 2 + NoiseUtil.round(((float) (properties.spawnZ - this.centerZ) / mapWidth) * this.height);
	    		if (markerX >= x && markerX <= x + this.width && markerY >= y && markerY <= y + this.height) {
					SpawnCross.draw(FluvialCanvas.of(guiGraphics, Minecraft.getInstance().font), markerX, markerY, SpawnCross.SELECTED);
	    		}
	    	}

			PresetEditorPage.this.renderHeldFluvialFailure(guiGraphics, x, y, this.width);
			int keyBottom = y + this.height;
			if (this.marks != null && this.marks.anyUncomputed()) keyBottom = renderUncomputedKey(guiGraphics, x, y, this.width, this.height);
			if (flowShown(this.facts, PresetEditorPage.this.renderMode.getValue(), this.facts == null ? 0 : this.facts.size(), PresetEditorPage.this.fluvialCoordinator())) {
				keyBottom = renderFlowKey(guiGraphics, x, keyBottom, this.width);
			}
			if (this.refiner.refining() || this.draft.waiting()) ReadyPreviewHint.draw(guiGraphics, x, y, this.width, this.height, keyBottom);
			else if (this.refiner.coarse()) ReadyPreviewHint.drawCoarse(guiGraphics, x, y, this.width, this.height, keyBottom);
	    	this.updateLegend(mx, my);

			drawPreviewLegend(guiGraphics, this.legendLabels, this.legendValues, x, y + this.height, this.width, false);
			if (!this.hoveredCoords.isEmpty()) {
				guiGraphics.drawCenteredString(Minecraft.getInstance().font, this.hoveredCoords, mx, my - 10, 0xFFFFFF);
			}
	    }

	    private boolean updateLegend(int mx, int my) {
	    	if (this.tile == null) {
	    		// A draft shows the new view before its tile: the view's area, and no ground to pick yet.
	    		if (this.draft.showing()) this.legendValues[0] = SIZE * this.sampleScale + "x" + SIZE * this.sampleScale;
	    		this.hoveredCoords = "";
	    		return false;
	    	}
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
	                this.legendValues[2] = getBiomeName(cell);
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
			this.legendValues[3] = spawnLegend(properties);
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
	            ? PresetEditorPage.this.mapFit.span(zoom) / SIZE : PreviewScale.sampleScale(zoom);
	    }

	    private static String getTerrainName(Cell cell) {
	        if (cell.terrain.isRiver()) {
	            return "river";
	        }
	        return cell.terrain.getName().toLowerCase();
	    }

	    private static String getBiomeName(Cell cell) {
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

	// The frame's READY grid while it still belongs to the READY result on hand; its colours are for its own view only.
	private static @Nullable ReadyPreviewFacts.Grid shownFacts(@Nullable ReadyPreviewFacts.Grid facts, int size,
		FluvialPreviewCoordinator coordinator) {
		if (facts == null || facts.size() != size) return null;
		var ready = coordinator.readyFacts();
		return ready != null && facts.identity().equals(ready.identity()) ? facts : null;
	}

	/** The height a column stands at in the 3D view, as it is painted: a READY column at its solid top, else the tile's surface; NaN without either. */
	static float columnHeight(@Nullable ReadyPreviewFacts.Grid grid, @Nullable Cell cell, Levels levels, boolean realistic, int x, int z) {
		if (grid != null && grid.solid(x, z) != Integer.MIN_VALUE) return levels.scale(grid.solid(x, z));
		return cell == null ? Float.NaN : PreviewSurfaceHeight.top(cell, realistic);
	}

	// A draft has no tile yet.
	private record MarkedTile(@Nullable Tile tile, @Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts) {
	}

	// A draft's frame has no tile yet; its READY layer has the tile's size.
	private record PreviewFrame(@Nullable Tile tile, int centerX, int centerZ, float sampleScale, int visibleSpan, float heightScaleFactor,
		Levels levels, boolean fitted, boolean realistic) {
		int size() {
			return this.tile == null ? PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION : this.tile.getBlockSize().size();
		}
	}

	private record IsometricInputs(long seed, RegistryAccess.Frozen registries, String overlay, int centerX, int centerZ,
		double zoom, int visibleSpan, boolean fitted) {
	}

	public class Preview3D extends Button {
		private static final int FACTOR = PreviewScale.ISOMETRIC_TILE_FACTOR;
		private DynamicTexture texture;
		private ResourceLocation textureId;
		private final Preview3DFrames<IsometricInputs> frames = new Preview3DFrames<>();
		private final FluvialProgressBar.Smooth gauge = new FluvialProgressBar.Smooth();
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
		private ReadyPreviewFacts.Grid facts;
		private String frameIdentity = FluvialPreviewCoordinator.NO_OVERLAY;
		private boolean dirty;
		// The READY ground, water and colours: coarse at once, then exact tile by tile.
		private final ReadyPreviewRefiner refiner = new ReadyPreviewRefiner("isometric", 300);
		// The READY columns of a frame whose tile is still to come.
		private final ReadyPreviewDraft draft = new ReadyPreviewDraft("isometric");
		private int hoveredX;
		private int hoveredZ;
		private String hoveredCoords = "";
		private boolean dragging;
		private double dragStartX;
		private double dragStartY;

		public Preview3D(int x, int y, int width, int height) {
			super(x, y, width, height, CommonComponents.EMPTY, (button) -> {}, DEFAULT_NARRATION);
			int[] cachedPixels = PresetEditorPage.this.screen.getPreview3DPixels(width, height);
			// Without a kept frame there is no texture until the first one is painted, so the empty panel shows instead of black.
			if (cachedPixels != null) {
				NativeImage pixels = this.ensureTexture(width, height);
				for (int pixelY = 0; pixelY < height; pixelY++) {
					for (int pixelX = 0; pixelX < width; pixelX++) {
						pixels.setPixelRGBA(pixelX, pixelY, cachedPixels[pixelY * width + pixelX]);
					}
				}
				this.texture.upload();
			}
		}

		public void regenerate() {
			ReadyPreviewHold.around(hold -> this.regenerate(false, hold));
		}

		void regenerate(boolean resize, ReadyPreviewHold hold) {
			WorldCreationContext settings = PresetEditorPage.this.screen.getSettings();
			RegistryAccess.Frozen registries = settings.worldgenLoadContext();
			String overlayIdentity = PresetEditorPage.this.previewOverlayIdentity();
			int centerX = PresetEditorPage.this.preview != null ? PresetEditorPage.this.preview.centerX : 0;
			int centerZ = PresetEditorPage.this.preview != null ? PresetEditorPage.this.preview.centerZ : 0;
			double zoom = PresetEditorPage.this.zoom3D.getLerpedValue();
			FitIslandView fit = PresetEditorPage.this.isometricFit;
			boolean fitted = PresetEditorPage.this.realisticPreset() && fit.fitted();
			int visibleSpan = fitted ? fit.span(zoom) : PreviewScale.worldSpan(zoom);
			var inputs = new IsometricInputs(settings.options().seed(), registries, overlayIdentity, centerX, centerZ, zoom, visibleSpan, fitted);
			float sampleScale = fitted ? visibleSpan / (float) PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION : PreviewScale.isometricSampleScale(zoom, this.width);
			var request = this.frames.request(inputs, sampleScale, this.width, this.height, resize);
			PreviewSession session = this.frames.session();
			long generation = request.generation();
			if (resize && !request.keepFrame()) {
				this.frame = null;
				this.marks = null;
				this.facts = null;
				this.projection = null;
				this.dirty = false;
				this.releaseTexture();
			} else if (request.reproject()) {
				if (!this.frame.fitted()) this.updateProjection(this.frame);
				this.dirty = true;
			}
			if (!request.generate()) {
				this.draft.request(generation, false);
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
			GeneratorContext generatorContext = makePreviewContext(preset, noises, (int) settings.options().seed(), FACTOR, config.batchCount(), hold.executor(session.executor(generation, ThreadPools.BACKGROUND)), PresetEditorPage.this.previewOverlay());
			float heightScaleFactor = PreviewScale.heightScaleFactor(zoom);
			Levels levels = new Levels(properties.terrainScaler(), properties.seaLevel);

			CompletableFuture<Tile> frame;
			try {
				frame = generatorContext.generator.generateZoomed(centerX, centerZ, sampleScale, false);
			} catch (RuntimeException e) {
				GeneratorContext.closeQuietly(generatorContext);
				throw e;
			}
			float origin = PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION * sampleScale / 2.0F;
			RenderMode mode = PresetEditorPage.this.renderMode3D.getValue();
			var coordinator = PresetEditorPage.this.fluvialCoordinator();
			var ready = coordinator.readyFacts();
			var facts = this.refiner.start(ready, mode, true, centerX - origin, centerZ - origin, sampleScale,
				PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION, () -> session.isCurrent(generation) && ready != null && coordinator.isReady(ready));
			// The marks need no tile, so they go with the READY columns drawn before it comes.
			var marks = RealisticMarks.async(frameResult, centerX - origin, centerZ - origin, sampleScale, PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION,
				() -> session.isCurrent(generation), ThreadPools.BACKGROUND);
			boolean drafting = frameResult != null && ready != null;
			this.draft.request(generation, drafting);
			var draftFrame = facts.first().thenCombine(marks, (grid, frameMarks) -> new MarkedTile(null, frameMarks, grid));
			if (drafting) hold.await(draftFrame);
			draftFrame.thenAccept(drafted -> Minecraft.getInstance().execute(() -> this.applyDraft(generation, new PreviewFrame(null, centerX, centerZ,
				sampleScale, visibleSpan, heightScaleFactor, levels, fitted, frameResult != null), drafted)));
			session.track(generation, frame, () -> GeneratorContext.closeQuietly(generatorContext))
				.thenCombine(marks, (tile, frameMarks) -> new MarkedTile(tile, frameMarks, null))
				.thenCombine(facts.first(), (marked, grid) -> new MarkedTile(marked.tile(), marked.marks(), grid))
				.thenAccept(marked -> this.frames.deliver(request, Minecraft.getInstance()::execute,
					() -> this.applyFrame(generation, new PreviewFrame(marked.tile(), centerX, centerZ, sampleScale, visibleSpan, heightScaleFactor,
						levels, fitted, frameResult != null), marked.marks(), marked.facts(), overlayIdentity)))
				.exceptionally(error -> {
					Minecraft.getInstance().execute(() -> {
						this.draft.failed(generation);
						PresetEditorPage.this.frameSettled(PresetEditorPage.this.isometricRequests, session, generation);
					});
					PresetEditorPage.this.reportFrameFailure(session, generation, overlayIdentity, error);
					return null;
				});
		}

		private void applyFrame(long generation, PreviewFrame frame, @Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts,
			String overlayIdentity) {
			this.frame = frame;
			if (!this.draft.framed(generation)) {
				this.facts = facts;
				this.refiner.install();
			}
			this.picking = null;
			this.updateProjection(frame);
			this.marks = marks;
			this.frameIdentity = overlayIdentity;
			this.dirty = true;
			PresetEditorPage.this.isometricRequests.finished();
		}

		// The READY columns of the frame on its way, until its tile fills in the rest; the frame then keeps the newest READY copy.
		private void applyDraft(long generation, PreviewFrame frame, MarkedTile drafted) {
			if (!this.frames.session().isCurrent(generation) || !this.draft.accepts(generation) || drafted.facts() == null) return;
			this.draft.show(generation);
			this.frame = frame;
			this.facts = drafted.facts();
			this.refiner.install();
			this.picking = null;
			this.updateProjection(frame);
			this.marks = drafted.marks();
			this.dirty = true;
		}

		// Where the frame on display sits while the shared centre has moved on from the frame's own.
		PreviewPan.Offset frameOffset() {
			Preview map = PresetEditorPage.this.preview;
			if (this.frame == null || this.projection == null || map == null) return PreviewPan.Offset.NONE;
			return PreviewPan.isometricOffset(this.projection, this.frame.sampleScale(), this.frame.centerX(), this.frame.centerZ(),
				map.centerX, map.centerZ, this.width, this.height);
		}

		private void updateProjection(PreviewFrame frame) {
			int tileSize = frame.size();
			if (frame.fitted()) {
				var facts = shownFacts(this.facts, tileSize, PresetEditorPage.this.fluvialCoordinator());
				int maxLift = 0;
				for (int z = 0; z < tileSize; z++) {
					for (int x = 0; x < tileSize; x++) {
						// A draft lifts its READY columns alone.
						float height = frame.tile() == null ? 0.0F : PreviewSurfaceHeight.top(frame.tile().lookup(x, z), frame.realistic());
							if (facts != null && facts.solid(x, z) != Integer.MIN_VALUE) {
								height = frame.levels().scale(Math.max(facts.solid(x, z), facts.fluid(x, z)));
							}
						maxLift = Math.max(maxLift, Math.abs(NoiseUtil.round(height * 2 * frame.heightScaleFactor())));
					}
				}
				this.projection = FitIslandView.Projection.fitted(tileSize, maxLift);
			} else {
				this.projection = new FitIslandView.Projection(this.width, this.height, PreviewScale.isometricHalfWidth(this.width, tileSize),
					PreviewScale.isometricHalfHeight(this.width, tileSize));
			}
		}

		public void redraw() {
			if (this.frame != null) this.dirty = true;
		}

		void paintPending() {
			if (this.dirty) this.paint();
		}

		// A finer copy of the READY facts on display. A fitted frame keeps its projection until the copy is exact, so nothing moves.
		void refine(@Nullable FluvialPreviewCoordinator.ReadyFacts ready) {
			var grid = this.refiner.poll(ready, true);
			if (grid == null || this.frame == null) return;
			this.facts = grid;
			if (this.frame.fitted() && this.refiner.complete()) this.updateProjection(this.frame);
			this.dirty = true;
		}

		public void close() {
			this.frames.close();
			this.refiner.close();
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
		public boolean mouseClicked(double mouseX, double mouseY, int button) {
			if (button != 0 || !this.isMouseOver(mouseX, mouseY)) return false;
			this.dragging = true;
			this.dragStartX = mouseX;
			this.dragStartY = mouseY;
			PresetEditorPage.this.preview.beginPan(mouseX, mouseY);
			return true;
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
		public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
			if (!this.isMouseOver(mouseX, mouseY)) return false;
			if (scrollY == 0 && PresetEditorPage.this.isometricFit.fitted()) return false;
			PresetEditorPage.this.isometricFit.manualZoom();
			PresetEditorPage.this.zoom3D.setValue(Math.max(0.0D, Math.min(1.0D, PresetEditorPage.this.zoom3D.getValue() + (scrollY > 0 ? 0.05D : -0.05D))));
			PresetEditorPage.this.isometricRequests.changed(Util.getMillis());
			return true;
		}

		@Override
		public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
			this.paintPending();
			if (this.textureId != null) {
				NativeImage pixels = this.texture.getPixels();
				PreviewPan.Offset shift = this.frameOffset();
				if (shift.pixelX() != 0 || shift.pixelY() != 0) {
					FluvialPanel.drawEmpty(FluvialCanvas.of(guiGraphics, Minecraft.getInstance().font), this.getX(), this.getY(), this.width, this.height);
				}
				guiGraphics.enableScissor(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height);
				guiGraphics.blit(this.textureId, this.getX() + shift.pixelX(), this.getY() + shift.pixelY(), this.width, this.height, 0.0F, 0.0F,
					pixels.getWidth(), pixels.getHeight(), pixels.getWidth(), pixels.getHeight());
				guiGraphics.disableScissor();
			} else {
				FluvialPanel.drawEmpty(FluvialCanvas.of(guiGraphics, Minecraft.getInstance().font), this.getX(), this.getY(), this.width, this.height);
			}
			PresetEditorPage.this.updateFitAvailability();
			boolean underlay = this.textureId != null && this.frame != null;
			if (PresetEditorPage.this.renderFluvialStatus(guiGraphics, this, FluvialCalcPanel.Side.STAGES, underlay, this.gauge)) return;
			if (this.frame == null) {
				PresetEditorPage.this.renderHeldFluvialFailure(guiGraphics, this.getX(), this.getY(), this.width);
				return;
			}
			this.renderSpawnMarker(guiGraphics);
			PresetEditorPage.this.renderHeldFluvialFailure(guiGraphics, this.getX(), this.getY(), this.width);
			int keyBottom = this.getY() + this.height;
			if (this.marks != null && this.marks.anyUncomputed()) keyBottom = renderUncomputedKey(guiGraphics, this.getX(), this.getY(), this.width, this.height);
			if (flowShown(this.facts, PresetEditorPage.this.renderMode3D.getValue(), this.frame.size(), PresetEditorPage.this.fluvialCoordinator())) {
				keyBottom = renderFlowKey(guiGraphics, this.getX(), keyBottom, this.width);
			}
			if (this.refiner.refining() || this.draft.waiting()) {
				ReadyPreviewHint.draw(guiGraphics, this.getX(), this.getY(), this.width, this.height, keyBottom);
			} else if (this.refiner.coarse()) {
				ReadyPreviewHint.drawCoarse(guiGraphics, this.getX(), this.getY(), this.width, this.height, keyBottom);
			}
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
			this.texture.upload();
			this.dirty = false;
			// A draft is neither kept for the screen's next layout nor a frame of the result.
			if (this.frame.tile() == null) return;
			int[] cachedPixels = new int[pixels.getWidth() * pixels.getHeight()];
			for (int pixelY = 0; pixelY < pixels.getHeight(); pixelY++) {
				for (int pixelX = 0; pixelX < pixels.getWidth(); pixelX++) {
					cachedPixels[pixelY * pixels.getWidth() + pixelX] = pixels.getPixelRGBA(pixelX, pixelY);
				}
			}
			PresetEditorPage.this.screen.setPreview3DPixels(pixels.getWidth(), pixels.getHeight(), cachedPixels);
			PresetEditorPage.this.screen.fluvialCoordinator().frameShown(true, this.frameIdentity);
		}

		private void paintTerrain(NativeImage pixels) {
			pixels.fillRect(0, 0, pixels.getWidth(), pixels.getHeight(), 0xFF000000);

			Tile tile = this.frame.tile();
			int tileSize = this.frame.size();
			int halfWidth = this.projection.halfWidth();
			int blockWidth = halfWidth * 2;
			float heightScale = blockWidth * this.frame.heightScaleFactor();
			int halfTile = tileSize / 2;
			RenderMode mode = PresetEditorPage.this.renderMode3D.getValue();
			var grid = shownFacts(this.facts, tileSize, PresetEditorPage.this.fluvialCoordinator());
			boolean coloured = grid != null && grid.colours(mode);
			PreviewPicking picking = new PreviewPicking(pixels.getWidth(), pixels.getHeight());

			for (int z = 0; z < tileSize; z++) {
				for (int x = 0; x < tileSize; x++) {
					Cell cell = tile == null ? null : tile.lookup(x, z);
					// A READY column stands at its solid top, and its water is drawn above it, in every view.
					boolean placed = grid != null && grid.solid(x, z) != Integer.MIN_VALUE;
					// A draft draws its READY columns alone, in the view's READY colours or a neutral ground.
					if (cell == null && !placed) continue;
					int baseColor = cell == null ? ReadyPreviewDraft.LAND : mode.getColor(cell, this.frame.levels());
					if (coloured) baseColor = grid.color(x, z, baseColor);
					if (this.marks != null && this.marks.size() == tileSize) {
						if (!this.marks.owned(x, z)) baseColor = UncomputedShade.apply(baseColor, x, z);
						if (!coloured && !placed) baseColor = RealisticMarks.blendWater(baseColor, this.marks.waterShade(x, z));
						if (this.marks.outline(x, z)) baseColor = ISLAND_OUTLINE;
					}
					int shadedColor = this.jitterColor(baseColor, x, z);
					float solid = cell == null ? 0.0F : PreviewSurfaceHeight.top(cell, this.frame.realistic());
					int fluid = Integer.MIN_VALUE;
					if (placed) {
						solid = this.frame.levels().scale(grid.solid(x, z));
						fluid = grid.fluid(x, z);
					}
					int lift = NoiseUtil.round(solid * heightScale);
					PreviewPicking.Column column = PreviewPicking.column(this.projection, x - halfTile, z - halfTile, lift);
					int left = column.left(), top = column.top(), bottom = column.ground() + column.blockHeight();

					this.fillRect(pixels, left, top, left + column.blockWidth(), top + column.blockHeight(), shadedColor);
					this.fillRect(pixels, left, top + column.blockHeight(), left + column.halfWidth(), bottom, this.sideColor(shadedColor, 0.75F, z == tileSize - 1));
					this.fillRect(pixels, left + column.halfWidth(), top + column.blockHeight(), left + column.blockWidth(), bottom, this.sideColor(shadedColor, 0.60F, x == tileSize - 1));
					if (fluid != Integer.MIN_VALUE) {
						int fluidLift = NoiseUtil.round(this.frame.levels().scale(fluid) * heightScale);
						var surface = PreviewPicking.column(this.projection, x - halfTile, z - halfTile, Math.max(lift, fluidLift));
						this.fillRect(pixels, left, surface.top(), left + column.blockWidth(), top + column.blockHeight(),
							RealisticMarks.blendWater(shadedColor, 0.55F));
						picking.paint(surface, z * tileSize + x);
					}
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
			int spawnX, spawnZ, color;
			if (properties.spawnType == SpawnType.USER_SELECTED) {
				spawnX = properties.spawnX;
				spawnZ = properties.spawnZ;
				color = SpawnCross.SELECTED;
			} else if (properties.spawnType == SpawnType.CONTINENT_CENTER) {
				// Where the spawn search begins, as the map computes and marks it.
				Preview map = PresetEditorPage.this.preview;
				if (map == null || !map.showsSpawnCenter) return;
				spawnX = map.spawnCenterX;
				spawnZ = map.spawnCenterZ;
				color = SpawnCross.SEARCH_START;
			} else {
				return;
			}

			Tile tile = this.frame.tile();
			int tileSize = this.frame.size();
			float zoom = this.frame.sampleScale();
			int x = NoiseUtil.round(((float) (spawnX - this.frame.centerX()) / zoom) + tileSize / 2.0F);
			int z = NoiseUtil.round(((float) (spawnZ - this.frame.centerZ()) / zoom) + tileSize / 2.0F);
			if (x < 0 || x >= tileSize || z < 0 || z >= tileSize) return;
			var grid = shownFacts(this.facts, tileSize, PresetEditorPage.this.fluvialCoordinator());
			float height = columnHeight(grid, tile == null ? null : tile.lookup(x, z), this.frame.levels(), this.frame.realistic(), x, z);
			if (Float.isNaN(height)) return;

			int halfWidth = this.projection.halfWidth();
			int halfHeight = this.projection.halfHeight();
			int blockWidth = halfWidth * 2;
			int dx = x - tileSize / 2, dz = z - tileSize / 2;
			int rasterX = this.projection.left(dx, dz) + halfWidth;
			int rasterY = this.projection.top(dx, dz) - NoiseUtil.round(height * blockWidth * this.frame.heightScaleFactor()) + halfHeight;
			PreviewPan.Offset shift = this.frameOffset();
			int markerX = this.getX() + shift.pixelX() + Math.round(rasterX * (float) this.width / this.projection.width());
			int markerY = this.getY() + shift.pixelY() + Math.round(rasterY * (float) this.height / this.projection.height());
			SpawnCross.draw(FluvialCanvas.of(guiGraphics, Minecraft.getInstance().font), markerX, markerY, color);
		}

		private boolean updateLegend(int mouseX, int mouseY) {
			if (this.frame == null || this.frame.tile() == null || !this.isMouseOver(mouseX, mouseY)) {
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
			this.legendValues[2] = Preview.getBiomeName(cell);
			this.hoveredX = this.frame.centerX() + NoiseUtil.round((tileX - tileSize / 2) * sampleScale);
			this.hoveredZ = this.frame.centerZ() + NoiseUtil.round((tileZ - tileSize / 2) * sampleScale);
			this.hoveredCoords = this.hoveredX + ":" + this.hoveredZ;
			return true;
		}

		private String getSpawnCoords() {
			WorldSettings.Properties properties = PresetEditorPage.this.preset.getPreset().world().properties;
			if (properties.spawnType == SpawnType.USER_SELECTED) return "x" + properties.spawnX + " z" + properties.spawnZ;
			if (properties.spawnType == SpawnType.CONTINENT_CENTER || properties.spawnType == SpawnType.ISLANDS) return "~x" + this.frame.centerX() + " ~z" + this.frame.centerZ();
			return "x0 z0";
		}
	}
}
