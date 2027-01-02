package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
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
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

/** One or both previews of the edited land. They share a centre and the draft, each keeping its own lens and frame. */
final class PreviewPanel {
	private final PresetConfigScreen screen;
	private final EditorHydrology hydrology;
	private final SettingsPanel settings;
	private final PreviewView view = new PreviewView();
	private final PreviewView second = new PreviewView(this.view);
	private final PresetAudit audit;
	private boolean paired, focusSolid, previousSolid;
	private int waiting;
	@Nullable
	private ResourceKey<Biome> highlighted;
	// Requests while the player drags the preview, zooms it or edits what it shows.
	private final ViewportRequests requests = new ViewportRequests();
	private final PreviewTerrain terrain;
	private final PreviewStatus status;
	private final MapPreview map;
	private final IsometricPreview solid;
	private PreviewCanvas shown;
	/** The colours the flat map of the pair has, or those of the single preview while the pair is open. */
	@Nullable
	private RenderMode setAside = RenderMode.ATLAS;
	private CycleButton<RenderMode> renderMode;
	/** The views of the 3D map of the pair. */
	private CycleButton<RenderMode> secondMode;
	/** One object for good, as it keeps the focus while it lays the screen out again. */
	private final CycleButton<PreviewKind> kind;
	private boolean splits;
	private final TurnButton turnButton = new TurnButton(this::turn);
	/** How far the 3D preview is turned from north, in quarters clockwise. */
	private int facing;
	private final PreviewBusyLine mapBusy = new PreviewBusyLine(), solidBusy = new PreviewBusyLine();
	/** What the button goes through now. */
	private MapViews.Offer offered;
	private WorldSeedField seed;
	private Button roll;
	private Button fitIsland;
	/** Of the label of Fit Island, or 0 where there is nothing to fit. */
	private int fitWidth;
	private PreviewZoomSlider zoom;
	private PreviewZoomSlider secondZoom;
	private EditorLayout layout;
	private FluvialPreviewCoordinator.ReadyFacts lastReady;

	PreviewPanel(PresetConfigScreen screen, EditorHydrology hydrology, SettingsPanel settings) {
		this.screen = screen;
		this.hydrology = hydrology;
		this.settings = settings;
		this.terrain = new PreviewTerrain(screen, settings::biomeMods);
		this.audit = new PresetAudit(screen);
		this.status = new PreviewStatus(screen);
		this.map = new MapPreview(this);
		this.solid = new IsometricPreview(this);
		this.shown = this.map;
		this.kind = CycleButton.<PreviewKind>builder(PreviewKind::label).withValues(new CycleButton.ValueListSupplier<PreviewKind>() {
			@Override
			public List<PreviewKind> getSelectedList() {
				return PreviewKind.offered(PreviewPanel.this.splits);
			}

			@Override
			public List<PreviewKind> getDefaultList() {
				return PreviewKind.offered(PreviewPanel.this.splits);
			}
		}).withTooltip(this::kindHelp).displayOnlyValue().withInitialValue(PreviewKind.FLAT)
			.create(0, 0, 1, EditorLayout.CONTROL_HEIGHT, CommonComponents.EMPTY, (button, chosen) -> this.show(chosen));
		this.coordinator().setPreviewsOnDisplay(true, false);
	}

	@Nullable
	private Tooltip kindHelp(PreviewKind kind) {
		if (!this.splits) return null;
		return Tooltips.create(kind == PreviewKind.SPLIT ? RTFTranslationKeys.GUI_VIEW_HELP_SPLIT : RTFTranslationKeys.GUI_VIEW_HELP_SINGLE);
	}

	/** The places of the editor on a screen of this size, for one preview or for two. A screen too small for two goes back to the one there was before. */
	EditorLayout layout(int width, int height) {
		this.splits = EditorLayout.splits(width, height);
		if (this.paired && !this.splits) this.pair(false);
		return this.paired ? EditorLayout.split(width, height) : EditorLayout.of(width, height);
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
			this.focus(false);
			this.modeChanged();
		});
		this.secondMode = PresetWidgets.createEnumCycle(() -> this.modes(true), this.mode(true), RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, (button, chosen) -> {
			this.mode(true, chosen);
			this.fitRenderModeLabel();
		});
		this.offered = this.offer();
		this.kind.setValue(this.kind());
		this.turnButton.face(this.facing);
		Component fitLabel = Component.translatable(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND);
		this.fitWidth = this.hydrology.realistic() ? font.width(fitLabel) : 0;
		this.fitIsland = Button.builder(fitLabel, button -> this.fitIsland()).tooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND))).build();
		this.seed = new WorldSeedField(font, this.screen.seed(), seed -> {
			this.screen.setSeed(seed);
			this.changed();
		});
		this.roll = new RollButton(() -> this.seed.roll());
		this.zoom = new PreviewZoomSlider(this.view, this.requests, Util::getMillis);
		this.secondZoom = new PreviewZoomSlider(this.second, this.requests, Util::getMillis);

		add.accept(this.renderMode);
		if (this.paired) add.accept(this.secondMode);
		add.accept(this.turnButton);
		add.accept(this.kind);
		if (this.fitWidth != 0 && !this.paired) add.accept(this.fitIsland);
		this.placeViewRow();
		this.map.place(layout.mapX(), layout.mapY(), layout.mapSize());
		this.solid.place(this.paired ? layout.pair().solidMapX() : layout.mapX(), layout.mapY(), layout.mapSize());
		add.accept(this.map);
		add.accept(this.solid);
		EditorLayout.Span[] bottom = layout.seedRow();
		if (this.paired) {
			EditorLayout.Span[] zooms = layout.zoomRow();
			add.accept(place(this.zoom, zooms[0], layout.pair().zoomY()));
			add.accept(place(this.secondZoom, zooms[1], layout.pair().zoomY()));
		}
		add.accept(place(this.seed, bottom[0], layout.seedY()));
		add.accept(place(this.roll, bottom[1], layout.seedY()));
		if (!this.paired) add.accept(place(this.zoom, bottom[2], layout.seedY()));
		else if (this.fitWidth != 0) add.accept(place(this.fitIsland, layout.pairFit(this.fitWidth), layout.seedY()));
		this.status.pair(this.paired ? new ScreenRectangle(this.map.getX(), this.map.getY(), this.solid.getRight() - this.map.getX(), this.map.getHeight()) : null);
		this.showCanvas();
		this.fitRenderModeLabel();
		this.modsShown();
		this.updateFit();
		this.regenerateNow(resize);
	}

	/** A flat map has nothing to turn, so its other controls have that room. */
	private void placeViewRow() {
		int y = this.layout.viewY(), next = 0;
		this.turnButton.visible = this.paired || this.view.isometric;
		if (this.paired) {
			EditorLayout.Span[] row = this.layout.solidRow();
			place(this.renderMode, this.layout.flatView(), y);
			place(this.secondMode, row[0], y);
			place(this.turnButton, row[1], y);
			place(this.kind, row[2], y);
			return;
		}
		EditorLayout.Span[] row = this.layout.viewRow(this.fitWidth, this.view.isometric);
		place(this.renderMode, row[next++], y);
		if (this.view.isometric) place(this.turnButton, row[next++], y);
		place(this.kind, row[next++], y);
		if (this.fitWidth != 0) place(this.fitIsland, row[next], y);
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

	PreviewView view(boolean solid) {
		return this.paired && solid ? this.second : this.view;
	}

	PresetAudit audit() {
		return this.audit;
	}

	boolean sideBySide() {
		return this.paired;
	}

	/** The settings beside a pair are narrower, so the screen is laid out again, which also asks for the pictures. */
	void sideBySide(boolean enabled) {
		if (this.paired == enabled) return;
		this.pair(enabled);
		this.screen.refresh();
		// The game would begin at the tabs again for a player at the keyboard.
		if (Minecraft.getInstance().getLastInputType().isKeyboard()) this.screen.setFocused(this.kind);
	}

	private void pair(boolean enabled) {
		this.paired = enabled;
		RenderMode chosen = this.view.mode;
		this.view.mode = this.setAside;
		this.setAside = chosen;
		if (enabled) {
			this.previousSolid = this.view.isometric;
			this.view.isometric = false;
		} else {
			this.view.isometric = this.previousSolid;
			this.canvas(!this.previousSolid).suspend();
		}
		this.shown = this.canvas();
		this.showCanvas();
		this.openMode();
	}

	private PreviewKind kind() {
		return this.paired ? PreviewKind.SPLIT : this.view.isometric ? PreviewKind.SOLID : PreviewKind.FLAT;
	}

	/** Turns the 3D preview by this many quarters clockwise, as the one who looks at the land turns. */
	void turn(int quarters) {
		this.facing = this.facing + quarters & 3;
		this.turnButton.face(this.facing);
		// The canvas turns the land instead.
		this.solid.turn(-quarters);
	}

	void jump(int x, int z) {
		this.view.look(x, z);
		this.second.forgetAnchor();
		this.viewReleased();
	}

	void focus(boolean solid) {
		this.focusSolid = solid;
		if (this.paired) this.view(!solid).forgetAnchor();
	}

	boolean busy(boolean solid) {
		var canvas = this.canvas(solid);
		return canvas.visible && ((this.waiting & (solid ? 2 : 1)) != 0 || this.requests.waiting() || canvas.painting()
			|| canvas.refiner.refining() || this.coordinator().state().busy());
	}

	boolean pickable(PreviewCanvas canvas) {
		return canvas.visible && canvas == this.shownCanvas(canvas) && canvas.frame != null && canvas.frame.land() != null
			&& (this.waiting & (canvas.isometric() ? 2 : 1)) == 0 && !this.requests.waiting() && !canvas.painting()
			&& this.terrain.isCurrent(canvas.frame.land()) && !this.coordinator().state().busy() && canvas.frame.land().key().overlay().equals(this.coordinator().drawnIdentity());
	}

	PreviewTerrain terrain() {
		return this.terrain;
	}

	PreviewStatus status() {
		return this.status;
	}

	/** The zoom the slider shows, from {@link PreviewScale#MIN_ZOOM} to {@link PreviewScale#MAX_ZOOM}. */
	double zoom(boolean solid) {
		return this.slider(solid).getLerpedValue();
	}

	void zoom(boolean solid, double value) {
		this.focus(solid);
		this.slider(solid).zoom(value);
	}

	private PreviewZoomSlider slider(boolean solid) {
		return this.paired && solid ? this.secondZoom : this.zoom;
	}

	/** The colours on display. */
	RenderMode mode() {
		return this.renderMode.getValue();
	}

	RenderMode mode(boolean solid) {
		if (!solid || !this.paired) return this.mode();
		return this.offer().has(this.second.mode) ? this.second.mode : RenderMode.HYPSOMETRIC;
	}

	List<RenderMode> modes(boolean solid) {
		var offer = this.offer();
		return solid ? new MapViews.Offer(false, offer.rivers(), offer.deposits()).views() : offer.views();
	}

	void mode(boolean solid, RenderMode mode) {
		if (mode == this.mode(solid) || !this.modes(solid).contains(mode)) return;
		this.focus(solid);
		this.view(solid).mode = mode;
		if (solid && this.paired) {
			this.regenerateNow(false);
		} else {
			this.renderMode.setValue(mode);
			this.modeChanged();
		}
	}

	boolean linkedAtlas() {
		return this.mode() == RenderMode.ATLAS || this.paired && this.second.mode == RenderMode.ATLAS;
	}

	@Nullable
	ResourceKey<Biome> highlighted() {
		return this.highlighted;
	}

	PreviewCanvas canvas(boolean solid) {
		return solid ? this.solid : this.map;
	}

	private PreviewCanvas canvas() {
		return this.view.isometric ? this.solid : this.map;
	}

	/** The canvas whose picture is on display: after a switch between flat and 3D still the one before, until {@link #canvas()} has a picture. */
	PreviewCanvas shownCanvas(PreviewCanvas canvas) {
		return this.paired ? canvas : this.shown;
	}

	/** This canvas has a new picture. */
	void pictureOf(PreviewCanvas canvas) {
		if (canvas == this.canvas()) this.shown = canvas;
	}

	/** A request for land in the colours on display. The view follows the spawn first. */
	PreviewTerrain.Request request(boolean solid) {
		var request = this.terrain.request(this.mode(solid), solid);
		PreviewPan.Centre spawn = this.terrain.spawn();
		this.view.followSpawn(spawn.x(), spawn.z());
		return request;
	}

	// The map of the biome mods belongs to the settings of the mods, and is drawn from above only.
	private boolean offersMods() {
		return !this.view.isometric && this.settings.biomeMods() != null;
	}

	/** The verified result, which alone has facts. */
	@Nullable
	private FluvialPreviewCoordinator.ReadyFacts ready() {
		return this.coordinator().pictureFacts();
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
		this.secondMode.setValue(this.mode(true));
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
		RenderMode opening = MapViews.opening(this.view.mode, this.settings.biomeMods() != null);
		// Where the flat map shows the biome mods, the 3D one has the biomes in the colours of the atlas.
		this.renderMode.setValue(this.view.isometric && opening == RenderMode.BIOME_MOD ? RenderMode.ATLAS : opening);
		MapViews.offerChanged(this.renderMode, this.offered);
	}

	/** The map of the biome mods is offered now, or no longer. {@code arrived}: the mods had not been read before. */
	void biomeModsChanged(boolean arrived) {
		if (this.renderMode == null) return;
		RenderMode before = this.mode();
		if (arrived && this.offersMods()) MapViews.modsArrived(this.renderMode, this.offer());
		else if (arrived && this.view.isometric) this.openMode();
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
		if (this.paired || this.mode().needsFrame(this.canvas().askedView(), this.waiting != 0)) this.regenerateNow(false);
		else this.canvas().redraw();
	}

	private void modsShown() {
		this.settings.biomeModsShown(this.mode() == RenderMode.BIOME_MOD);
	}

	// A narrow button shows the view's name alone, or cut, with the full label on hover.
	private void fitRenderModeLabel() {
		labelView(this.renderMode, this.paired ? RTFTranslationKeys.GUI_BUTTON_VIEW_2D : RTFTranslationKeys.GUI_BUTTON_RENDER_MODE);
		if (this.paired) labelView(this.secondMode, RTFTranslationKeys.GUI_BUTTON_VIEW_3D);
	}

	private static void labelView(CycleButton<RenderMode> button, String name) {
		FittedCycleLabel.apply(button, Component.translatable(name), value -> Component.translatable(RTFTranslationKeys.enumValue(value)),
			Component.translatable(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_RENDER_MODE)), Minecraft.getInstance().font::width);
	}

	private void show(PreviewKind kind) {
		if (kind == PreviewKind.SPLIT) {
			this.sideBySide(true);
			return;
		}
		boolean isometric = kind == PreviewKind.SOLID;
		if (this.paired) {
			this.previousSolid = isometric;
			this.sideBySide(false);
			return;
		}
		if (this.view.isometric == isometric) return;
		this.canvas().suspend();
		this.view.isometric = isometric;
		this.showCanvas();
		this.placeViewRow();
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
		this.solid.visible = this.paired || this.view.isometric;
		this.coordinator().setPreviewsOnDisplay(this.map.visible, this.solid.visible);
	}

	/** Settings or the seed have been edited: the draft and its estimate follow at once, the preview once the edits pause, as a dragged slider sends many. */
	void changed() {
		this.audit.invalidate();
		this.terrain.changed();
		this.hydrology.updateDraft();
		this.requests.changed(Util.getMillis());
	}

	/** Something only the computation reads has been edited: the land is the same, with or without the rivers of the result on hand. */
	void computationChanged() {
		EditorHydrology.updateDraft(this.hydrology::updateDraft, this.coordinator()::drawnIdentity, () -> this.requests.changed(Util.getMillis()));
	}

	/** Another preset is edited: its spawn comes into the middle, and the last picture stays until its land is there. */
	void presetChanged() {
		this.audit.invalidate();
		this.terrain.changed();
		this.view.returnToSpawn();
		this.second.returnToSpawn();
		this.lastReady = null;
	}

	/** The computed result to draw is another one, or there is none any more. */
	void drawnChanged() {
		this.audit.invalidate();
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
		PreviewCanvas canvas = this.paired ? this.canvas(this.focusSolid) : this.canvas();
		this.waiting = this.paired ? 3 : canvas.isometric() ? 2 : 1;
		long generation = this.terrain.prepared() ? 0L : canvas.dropFrame();
		if (this.paired && !this.terrain.prepared()) this.canvas(!this.focusSolid).dropFrame();
		String identity = this.coordinator().drawnIdentity();
		this.terrain.prepare(() -> ReadyPreviewHold.around(hold -> {
			canvas.regenerate(onlyResized, hold);
			if (this.paired) this.canvas(!canvas.isometric()).regenerate(onlyResized, hold);
		}), failure -> {
			this.waiting = 0;
			this.requests.finished();
			this.reportFrameFailure(canvas.session(), generation, identity, failure);
		});
	}

	/** Before the screen draws its widgets: asks for the frame that is due, paints one that waits, then takes one reading of the state. */
	void beginRenderPass(int mouseX, int mouseY) {
		this.updateOffer();
		var ready = this.ready();
		if (!Objects.equals(ready, this.lastReady)) {
			this.lastReady = ready;
			// The 3D picture draws the READY ground and water in every view; the map needs READY only for a fact view's colours.
			if (this.solid.visible || this.mode().fluvialFacts()) this.regenerate(false);
		}
		if (this.requests.poll(Util.getMillis())) this.regenerate(false);
		if (this.map.visible) this.map.refine(ready);
		if (this.solid.visible) this.solid.refine(ready);
		PreviewCanvas under = this.solid.isMouseOver(mouseX, mouseY) ? this.solid : this.map;
		this.highlighted = this.linkedAtlas() && under.isMouseOver(mouseX, mouseY) && this.pickable(under)
			? under.atlasBiome(WindowPixels.exactX(mouseX), WindowPixels.exactY(mouseY)) : null;
		this.status.beginPass(() -> {
			if (this.map.visible) this.map.paintPending();
			if (this.solid.visible) this.solid.paintPending();
		});
		this.updateFit();
		this.seed.update(Minecraft.getInstance().font::width);
	}

	/** After the screen has drawn its widgets: what lies over the previews, and the text below them. */
	void renderAround(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
		PreviewCanvas canvas = this.paired && this.solid.isMouseOver(mouseX, mouseY) ? this.solid : this.shown;
		this.renderBusy(graphics);
		if (this.paired) this.status.renderOverBoth(graphics, canvas);
		WorldSettings.Properties properties = this.preset().world().properties;
		Component outdated = this.status.outdated(font::width, this.layout.sideWidth());
		PreviewCanvas.Place place = this.pickable(canvas) ? canvas.place(WindowPixels.exactX(mouseX), WindowPixels.exactY(mouseY)) : null;
		RenderMode view = this.mode(canvas.isometric());
		if (!this.paired) {
			PreviewInfo.draw(graphics, font, this.screen, this.layout, view, span(canvas), properties, outdated, place);
			return;
		}
		int beside = this.fitWidth == 0 ? 0 : this.layout.pairFit(this.fitWidth).width() + EditorLayout.CONTROL_GAP;
		PreviewInfo.drawPair(graphics, font, this.screen, this.layout, view, span(this.map), span(this.solid), this.facing, properties,
			this.layout.pair().columnWidth() - beside, outdated, place);
	}

	/** How many blocks the picture on display shows from one side to the other; 0 before the first one. */
	private static int span(PreviewCanvas canvas) {
		return canvas.frame == null ? 0 : canvas.frame.visibleSpan();
	}

	// A computation has a bar of its own.
	private void renderBusy(GuiGraphics graphics) {
		long now = Util.getMillis();
		boolean covered = this.status.covered();
		this.mapBusy.draw(graphics, !covered && this.busy(false), this.map.getX(), this.map.getY(), this.map.getWidth(), now);
		this.solidBusy.draw(graphics, !covered && this.busy(true), this.solid.getX(), this.solid.getY(), this.solid.getWidth(), now);
	}

	/** What a canvas shows in this sample of its frame. {@code facts}: what the frame knows of the computed rivers. */
	PreviewCanvas.Place describe(boolean solid, PreviewFrame frame, @Nullable ReadyPreviewFacts.Grid facts, int x, int z, int worldX, int worldZ) {
		RenderMode mode = this.mode(solid);
		Cell cell = frame.tile().lookup(x, z);
		BiomeMap biomes = frame.biomes(mode);
		String terrain = PreviewValueLine.terrainName(cell);
		int height = frame.heightAt(facts, cell, x, z);
		if (mode.fluvialFacts()) {
			return new PreviewCanvas.Place(worldX, worldZ, terrain, facts != null && facts.colours(mode) ? PreviewValueLine.value(facts, x, z) : "", "", height);
		}
		if (mode != RenderMode.BIOME_MOD) {
			return new PreviewCanvas.Place(worldX, worldZ, terrain, PreviewValueLine.value(mode, cell, frame.heights(), biomes, x, z), "", height);
		}
		BiomeModMap.Source mods = this.settings.biomeMods();
		return new PreviewCanvas.Place(worldX, worldZ, terrain, biomes == null ? "" : biomes.biomeName(x, z).getString(),
			biomes == null || mods == null ? "" : mods.modName(biomes, x, z), height);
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
		if (this.paired) {
			this.second.forgetAnchor();
			this.secondZoom.setValue(this.zoom.getValue());
			this.second.fit.fit(choice);
		}
		this.regenerateNow(false);
	}

	/** A click of another button than the left one. */
	boolean lookAround(int button, Supplier<PreviewPan.Centre> underMouse) {
		if (!this.view.click(button, underMouse, this.terrain::spawn)) return false;
		this.second.forgetAnchor();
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
	boolean scroll(boolean solid, double scrollY, @Nullable PreviewPan.Anchor under, double x, double y, Supplier<PreviewPan.Lens> after) {
		this.focus(solid);
		return this.slider(solid).scroll(scrollY, under, x, y, after);
	}

	/** The player has chosen a block for the spawn. The spawn moves, the picture stays. */
	void selectSpawn(int x, int z) {
		if (this.screen.locked()) return;
		this.audit.invalidate();
		this.view.stay();
		EditorHydrology.selectSpawn(this.preset(), x, z, this.hydrology::updateDraft, this.coordinator()::drawnIdentity, () -> this.regenerateNow(false));
		this.settings.spawnSelected();
		this.updateFit();
	}

	/** The frame asked for last has arrived, has failed or needed no work. */
	void frameSettled(boolean solid) {
		this.waiting &= ~(solid ? 2 : 1);
		if (this.waiting == 0) this.requests.finished();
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
		this.audit.invalidate();
		this.requests.reset();
		this.terrain.close();
		this.map.close();
		this.solid.close();
		// Another editor of this Create World screen begins with both.
		this.coordinator().setPreviewsOnDisplay(true, true);
	}
}
