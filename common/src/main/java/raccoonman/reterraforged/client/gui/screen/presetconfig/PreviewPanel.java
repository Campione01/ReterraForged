package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

/** The right side of the editor: one preview, flat or 3D, with its controls above and below it. It outlives the layouts and the presets of its screen. */
final class PreviewPanel {
	private final PresetConfigScreen screen;
	private final EditorHydrology hydrology;
	private final SettingsPanel settings;
	private final PreviewView view = new PreviewView();
	// Requests while the player drags the preview, zooms it or edits what it shows.
	private final ViewportRequests requests = new ViewportRequests();
	private final PreviewTerrain terrain;
	private final PreviewStatus status;
	private final MapPreview map;
	private final IsometricPreview solid;
	private PreviewCanvas shown;
	private CycleButton<RenderMode> renderMode;
	/** What the button goes through now. */
	private MapViews.Offer offered;
	private WorldSeedField seed;
	private Button roll;
	private Button fitIsland;
	private PreviewZoomSlider zoom;
	private EditorLayout layout;
	private FluvialPreviewCoordinator.ReadyFacts lastReady;

	PreviewPanel(PresetConfigScreen screen, EditorHydrology hydrology, SettingsPanel settings) {
		this.screen = screen;
		this.hydrology = hydrology;
		this.settings = settings;
		this.terrain = new PreviewTerrain(screen, settings::biomeMods);
		this.status = new PreviewStatus(screen);
		this.map = new MapPreview(this);
		this.solid = new IsometricPreview(this);
		this.shown = this.map;
		this.coordinator().setPreviewsOnDisplay(true, false);
	}

	/**
	 * Lays the panel out and hands its widgets to the screen, in the order the keyboard goes through them.
	 *
	 * @param resize whether nothing but the size may have changed since the last time
	 */
	void init(EditorLayout layout, Font font, boolean resize, Consumer<AbstractWidget> add) {
		this.layout = layout;
		this.renderMode = MapViews.button(this::offer, MapViews.laidOut(this.renderMode, this.view.mode, this.offersMods()), (button, chosen) -> {
			this.view.mode = chosen;
			this.modeChanged();
		});
		this.offered = this.offer();
		CycleButton<Boolean> kind = CycleButton.booleanBuilder(Component.translatable(RTFTranslationKeys.GUI_BUTTON_VIEW_3D), Component.translatable(RTFTranslationKeys.GUI_BUTTON_VIEW_2D))
			.displayOnlyValue().withInitialValue(this.view.isometric).create(0, 0, 1, EditorLayout.CONTROL_HEIGHT, CommonComponents.EMPTY, (button, isometric) -> this.show(isometric));
		Component fitLabel = Component.translatable(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND);
		this.fitIsland = Button.builder(fitLabel, button -> this.fitIsland()).tooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND))).build();
		this.seed = new WorldSeedField(font, this.screen.seed(), seed -> {
			this.screen.setSeed(seed);
			this.changed();
		});
		this.roll = new RollButton(() -> this.seed.roll());
		this.zoom = new PreviewZoomSlider(this.view, this.requests, Util::getMillis);

		boolean realistic = this.hydrology.realistic();
		EditorLayout.Span[] top = layout.viewRow(realistic ? font.width(fitLabel) : 0);
		add.accept(place(this.renderMode, top[0], layout.viewY()));
		add.accept(place(kind, top[1], layout.viewY()));
		if (realistic) add.accept(place(this.fitIsland, top[2], layout.viewY()));
		for (PreviewCanvas canvas : new PreviewCanvas[] { this.map, this.solid }) {
			canvas.place(layout.mapX(), layout.mapY(), layout.mapSize());
			add.accept(canvas);
		}
		EditorLayout.Span[] bottom = layout.seedRow();
		add.accept(place(this.seed, bottom[0], layout.seedY()));
		add.accept(place(this.roll, bottom[1], layout.seedY()));
		add.accept(place(this.zoom, bottom[2], layout.seedY()));
		this.showCanvas();
		this.fitRenderModeLabel();
		this.modsShown();
		this.updateFit();
		this.regenerateNow(resize);
	}

	private static AbstractWidget place(AbstractWidget widget, EditorLayout.Span span, int y) {
		widget.setPosition(span.x(), y);
		widget.setSize(span.width(), EditorLayout.CONTROL_HEIGHT);
		return widget;
	}

	Preset preset() {
		return this.screen.editedPreset();
	}

	EditorHydrology hydrology() {
		return this.hydrology;
	}

	FluvialPreviewCoordinator coordinator() {
		return this.screen.fluvialCoordinator();
	}

	PreviewView view() {
		return this.view;
	}

	PreviewTerrain terrain() {
		return this.terrain;
	}

	PreviewStatus status() {
		return this.status;
	}

	/** The zoom the slider shows, from {@link PreviewScale#MIN_ZOOM} to {@link PreviewScale#MAX_ZOOM}. */
	double zoom() {
		return this.zoom.getLerpedValue();
	}

	/** The colours on display. */
	RenderMode mode() {
		return this.renderMode.getValue();
	}

	private PreviewCanvas canvas() {
		return this.view.isometric ? this.solid : this.map;
	}

	/** The canvas whose picture is on display: after a switch between flat and 3D still the one before, until {@link #canvas()} has a picture. */
	PreviewCanvas shownCanvas() {
		return this.shown;
	}

	/** This canvas has a new picture. */
	void pictureOf(PreviewCanvas canvas) {
		if (canvas == this.canvas()) this.shown = canvas;
	}

	/** A request for land in the colours on display. The view follows the spawn first. */
	PreviewTerrain.Request request() {
		var request = this.terrain.request(this.mode());
		PreviewPan.Centre spawn = this.terrain.spawn();
		this.view.followSpawn(spawn.x(), spawn.z());
		return request;
	}

	// The map of the biome mods belongs to the settings of the mods, and is drawn from above only.
	private boolean offersMods() {
		return !this.view.isometric && this.settings.biomeMods() != null;
	}

	/** The verified result, which alone has facts. Not before the frame on its way has shown it: another one asked for now would drop that frame. */
	@Nullable
	private FluvialPreviewCoordinator.ReadyFacts ready() {
		var coordinator = this.coordinator();
		return coordinator.awaitingFrames() ? null : coordinator.readyFacts();
	}

	private MapViews.Offer offer() {
		var ready = this.ready();
		return new MapViews.Offer(this.offersMods(), ready != null, ready != null && !ready.result().identity().fastMode());
	}

	/** The views of the rivers come and go with the computed ones, which nothing reports: a setting, a finished computation, another preset. */
	private void updateOffer() {
		MapViews.Offer offer = this.offer();
		if (offer.equals(this.offered)) return;
		RenderMode before = this.mode();
		// Back to the one the player had, as there may be rivers again.
		if (this.view.mode != null && this.view.mode.fluvialFacts()) this.renderMode.setValue(this.view.mode);
		MapViews.offerChanged(this.renderMode, offer);
		this.offerShown(before);
	}

	/** Another tab is open, with or without a map of the biome mods. */
	void tabChanged() {
		RenderMode before = this.mode();
		this.openMode();
		this.offerShown(before);
	}

	/** The colours a tab or a kind of preview opens with, after what the player has chosen. */
	private void openMode() {
		this.offered = this.offer();
		this.renderMode.setValue(MapViews.opening(this.view.mode, this.offersMods()));
		MapViews.offerChanged(this.renderMode, this.offered);
	}

	/** The map of the biome mods is offered now, or no longer. {@code arrived}: the mods had not been read before. */
	void biomeModsChanged(boolean arrived) {
		if (this.renderMode == null) return;
		RenderMode before = this.mode();
		if (arrived && this.offersMods()) MapViews.modsArrived(this.renderMode, this.offer());
		else MapViews.offerChanged(this.renderMode, this.offer());
		this.offerShown(before);
	}

	// The button has been given its value again, which has put its full label back.
	private void offerShown(RenderMode before) {
		this.offered = this.offer();
		if (this.mode() != before) {
			this.modeChanged();
			return;
		}
		this.fitRenderModeLabel();
		this.modsShown();
	}

	private void modeChanged() {
		this.fitRenderModeLabel();
		this.modsShown();
		if (this.mode().needsFrame(this.canvas().askedView())) this.regenerateNow(false);
		else this.canvas().redraw();
	}

	private void modsShown() {
		this.settings.biomeModsShown(this.mode() == RenderMode.BIOME_MOD);
	}

	// A narrow button shows the view's name alone, or cut, with the full label on hover.
	private void fitRenderModeLabel() {
		FittedCycleLabel.apply(this.renderMode, Component.translatable(RTFTranslationKeys.GUI_BUTTON_RENDER_MODE), value -> Component.translatable(RTFTranslationKeys.enumValue(value)),
			Component.translatable(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_RENDER_MODE)), Minecraft.getInstance().font::width);
	}

	private void show(boolean isometric) {
		if (this.view.isometric == isometric) return;
		this.canvas().suspend();
		this.view.isometric = isometric;
		this.showCanvas();
		this.openMode();
		this.fitRenderModeLabel();
		this.modsShown();
		// Whatever has changed while this canvas was away: land it has already is not sampled again.
		this.regenerateNow(false);
		// Its last picture may be in other colours.
		this.canvas().redraw();
	}

	private void showCanvas() {
		this.map.visible = !this.view.isometric;
		this.solid.visible = this.view.isometric;
		this.coordinator().setPreviewsOnDisplay(!this.view.isometric, this.view.isometric);
	}

	/** Settings or the seed have been edited: the draft and its estimate follow at once, the preview once the edits pause, as a dragged slider sends many. */
	void changed() {
		this.terrain.changed();
		this.hydrology.updateDraft();
		this.requests.changed(Util.getMillis());
	}

	/** Another preset is edited: its spawn comes into the middle, and the last picture stays until its land is there. */
	void presetChanged() {
		this.terrain.changed();
		this.view.returnToSpawn();
		this.lastReady = null;
	}

	/** The computed result to draw is another one, or there is none any more. */
	void drawnChanged() {
		this.updateFit();
		this.regenerateNow(false);
	}

	private void regenerateNow(boolean resize) {
		this.hydrology.updateDraft();
		this.regenerate(resize);
	}

	private void regenerate(boolean resize) {
		this.requests.submitted();
		// Settings that have changed make the picture on display an old one.
		boolean onlyResized = resize && this.terrain.prepared();
		PreviewCanvas canvas = this.canvas();
		long generation = this.terrain.prepared() ? 0L : canvas.dropFrame();
		String identity = this.coordinator().drawnIdentity();
		this.terrain.prepare(() -> ReadyPreviewHold.around(hold -> this.canvas().regenerate(onlyResized, hold)), failure -> {
			this.frameSettled();
			this.reportFrameFailure(canvas.session(), generation, identity, failure);
		});
	}

	/** Before the screen draws its widgets: asks for the frame that is due, paints one that waits, then takes one reading of the state. */
	void beginRenderPass() {
		this.updateOffer();
		var ready = this.ready();
		if (!Objects.equals(ready, this.lastReady)) {
			this.lastReady = ready;
			// The 3D picture draws the READY ground and water in every view; the map needs READY only for a fact view's colours.
			if (ready != null && (this.view.isometric || this.mode().fluvialFacts())) this.regenerate(false);
		}
		if (this.requests.poll(Util.getMillis())) this.regenerate(false);
		PreviewCanvas canvas = this.canvas();
		canvas.refine(ready);
		this.status.beginPass(canvas::paintPending);
		this.updateFit();
		this.seed.update(Minecraft.getInstance().font::width);
	}

	/** The text below the preview. */
	void renderInfo(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
		PreviewCanvas canvas = this.shown;
		int span = canvas.frame == null ? 0 : canvas.frame.visibleSpan();
		Component outdated = this.status.outdated(font::width, this.layout.sideWidth());
		PreviewInfo.draw(graphics, font, this.screen, this.layout, this.mode(), span, this.preset().world().properties, outdated, canvas.place(mouseX, mouseY));
	}

	/** What a canvas shows in this sample of its frame. {@code facts}: what the frame knows of the computed rivers. */
	PreviewCanvas.Place describe(PreviewFrame frame, @Nullable ReadyPreviewFacts.Grid facts, int x, int z, int worldX, int worldZ) {
		RenderMode mode = this.mode();
		Cell cell = frame.tile().lookup(x, z);
		BiomeMap biomes = frame.biomes(mode);
		String terrain = PreviewValueLine.terrainName(cell);
		if (mode.fluvialFacts()) {
			// These are read in the middle of a sample, the land at its corner.
			var view = frame.readyView();
			return new PreviewCanvas.Place(view.blockX(x), view.blockZ(z), terrain, facts != null && facts.colours(mode) ? PreviewValueLine.value(facts, x, z) : "", "");
		}
		if (mode != RenderMode.BIOME_MOD) {
			return new PreviewCanvas.Place(worldX, worldZ, terrain, PreviewValueLine.value(mode, cell, frame.heights(), biomes, x, z), "");
		}
		BiomeModMap.Source mods = this.settings.biomeMods();
		return new PreviewCanvas.Place(worldX, worldZ, terrain, biomes == null ? "" : biomes.biomeName(x, z).getString(),
			biomes == null || mods == null ? "" : mods.modName(biomes, x, z));
	}

	void setLocked(boolean locked) {
		this.seed.setLocked(locked);
		this.roll.active = !locked;
	}

	private void updateFit() {
		this.fitIsland.active = fitBox(this.coordinator().drawnResult()) != null && !this.coordinator().state().busy();
	}

	/** What Fit Island frames: island 0's sampling bounds, with its shore and guard band, else its owned box. */
	@Nullable
	static int[] fitBox(@Nullable FluvialResult result) {
		if (result == null) return null;
		int[] sampling = result.primarySamplingBox();
		return sampling != null ? sampling : result.primaryIslandBox();
	}

	// Centre the preview on island 0's sampling bounds, with a margin, beyond the normal zoom range when necessary.
	private void fitIsland() {
		int[] box = fitBox(this.coordinator().drawnResult());
		if (box == null) return;
		this.view.look((int) (((long) box[0] + box[2]) / 2), (int) (((long) box[1] + box[3]) / 2));
		FitIslandView.Choice choice = FitIslandView.choose(box);
		this.zoom.setValue((choice.zoom() - PreviewScale.MIN_ZOOM) / (PreviewScale.MAX_ZOOM - PreviewScale.MIN_ZOOM));
		this.view.fit.fit(choice);
		this.regenerateNow(false);
	}

	/** A click of another button than the left one. */
	boolean lookAround(int button, Supplier<PreviewPan.Centre> underMouse) {
		if (!this.view.click(button, underMouse, this.terrain::spawn)) return false;
		this.viewReleased();
		return true;
	}

	/** The middle of the view moves under a drag: the frame is asked for once the drag pauses. */
	void viewMoved() {
		this.requests.changed(Util.getMillis());
	}

	/** The drag ended: the final view is submitted on the next render pass. */
	void viewReleased() {
		this.requests.released(Util.getMillis());
	}

	/** A turn of the wheel over the preview, see {@link PreviewZoomSlider#scroll(double, PreviewPan.Anchor, double, double, Supplier)}. */
	boolean scroll(double scrollY, @Nullable PreviewPan.Anchor under, double x, double y, Supplier<PreviewPan.Lens> after) {
		return this.zoom.scroll(scrollY, under, x, y, after);
	}

	/** The player has chosen a block for the spawn. The spawn moves, the picture stays. */
	void selectSpawn(int x, int z) {
		if (this.screen.locked()) return;
		this.view.stay();
		EditorHydrology.selectSpawn(this.preset(), x, z, this.hydrology::updateDraft, this.coordinator()::drawnIdentity, () -> this.regenerateNow(false));
		this.settings.spawnSelected();
		this.updateFit();
	}

	/** The frame asked for last has arrived, has failed or needed no work. */
	void frameSettled() {
		this.requests.finished();
	}

	void reportFrameFailure(PreviewSession session, long generation, String identity, Throwable failure) {
		session.reportFailure(generation, failure, task -> Minecraft.getInstance().execute(task), cause -> {
			var coordinator = this.coordinator();
			if (!identity.equals(coordinator.drawnIdentity())) return;
			if (coordinator.state() == FluvialPreviewState.PUBLISHING || coordinator.awaitingFrames()) {
				coordinator.frameFailed(cause);
				return;
			}
			var settings = this.preset().fluvialErosion();
			coordinator.logFrameFailure(settings.fastMode, settings.quality == null ? "CUSTOM" : settings.quality.name(), cause);
		});
	}

	/** The editor closes. */
	void close() {
		this.requests.reset();
		this.terrain.close();
		this.map.close();
		this.solid.close();
		// Another editor of this Create World screen begins with both.
		this.coordinator().setPreviewsOnDisplay(true, true);
	}
}
