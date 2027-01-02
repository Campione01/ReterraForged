package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

/**
 * The picture of the land and the hand on it: dragging moves it, the wheel zooms about the mouse, a click sets the spawn. The last picture
 * stays until the next one is there. The flat and the 3D one share the view and the land of {@link PreviewPanel}; only the one on display
 * asks for frames.
 */
abstract class PreviewCanvas extends Button {
	// ABGR, as NativeImage stores pixels: a pale yellow that reads on every render mode.
	protected static final int ISLAND_OUTLINE = 0xFF40FFFF;
	private static final int EDGE = 0xFF000000;
	/** Over the background of the screen, where there is no picture. */
	static final int GROUND = 0xFF0A0C10;
	/** How long the view stands still before the key is read again. */
	private static final long STILL_MILLIS = 200L;

	/** What lies under the mouse. {@code mod}: whose biome it is, in the view of the mods, else empty. */
	record Place(int worldX, int worldZ, String terrain, String value, String mod, int height) {
		Place(int worldX, int worldZ, String terrain, String value, String mod) {
			this(worldX, worldZ, terrain, value, mod, Integer.MIN_VALUE);
		}
	}

	/** What arrives for a frame; a draft comes without land. */
	private record Arrived(@Nullable PreviewTerrain.Land land, @Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts) {
	}

	protected final PreviewPanel panel;
	/** The picture on display; null before the first one. */
	@Nullable
	protected PreviewFrame frame;
	@Nullable
	protected AtlasHighlight highlight;
	@Nullable
	private AtlasHover hover;
	@Nullable
	protected RealisticMarks marks;
	@Nullable
	protected ReadyPreviewFacts.Grid facts;
	/** The READY colours: coarse at once, then exact tile by tile. */
	protected final ReadyPreviewRefiner refiner;
	/** The READY layer of a frame whose tile is still to come. */
	protected final ReadyPreviewDraft draft;
	// Of the last frame, whether it has come or not.
	private RenderMode askedView;
	private boolean dragging;
	private final PreviewPan.Grip grip = new PreviewPan.Grip();
	// When the view was last dragged and last zoomed. The key goes while it is dragged, and is read again only once it stands still.
	private long dragged, zoomed;
	private final StepAside keyAside = new StepAside(), hintAside = new StepAside();
	// The view and the facts the key was last read from, and their waters.
	private RenderMode keyedView;
	@Nullable
	private ReadyPreviewFacts.Grid keyed;
	private int waters;

	protected PreviewCanvas(PreviewPanel panel, String name, long refineMillis) {
		super(0, 0, 1, 1, CommonComponents.EMPTY, button -> { }, DEFAULT_NARRATION);
		this.panel = panel;
		this.refiner = new ReadyPreviewRefiner(name, refineMillis);
		this.draft = new ReadyPreviewDraft(name);
	}

	/** Asks for a frame of the current view. {@code resize}: nothing but the size of the canvas may have changed. */
	abstract void regenerate(boolean resize, ReadyPreviewHold hold);

	/** Paints the frame on display again, in the colours chosen now. */
	abstract void redraw();

	/** A finer copy of the READY facts on display, at most once per interval. */
	abstract void refine(@Nullable FluvialPreviewCoordinator.ReadyFacts ready);

	/** Paints what waits to be painted, before the state is read for a render pass. */
	void paintPending() {
	}

	@Nullable
	abstract ResourceKey<Biome> atlasBiome(double mouseX, double mouseY);

	boolean painting() {
		return false;
	}

	protected abstract PreviewSession session();

	protected abstract boolean isometric();

	/** The frame is on display from now on, and the fields of this class hold it. */
	protected abstract void framed(String overlay);

	/** The same for a draft. */
	protected abstract void drafted();

	/** Whether a draft shows something without its marks. */
	protected abstract boolean showsDraft(@Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts);

	protected abstract void drawPicture(GuiGraphics graphics);

	protected abstract void drawSpawn(GuiGraphics graphics);

	/** Where the picture stands while the view has moved on from its middle. */
	abstract PreviewPan.Offset frameOffset();

	/** The middle of the view after the mouse has moved this far from where it began at the given one. */
	protected abstract PreviewPan.Centre dragged(double dx, double dy, int fromX, int fromZ);

	/** How the picture on display lays the land out. */
	protected abstract PreviewPan.Lens frameLens();

	/** How a picture of the view as it is now lays it out. */
	protected abstract PreviewPan.Lens viewLens();

	/** The height of the land the picture on display shows under the mouse, NaN beside the land. */
	protected abstract double heightUnder(double mouseX, double mouseY);

	/** {@link #frameOffset} once the wheel has zoomed. */
	protected final PreviewPan.Offset anchoredOffset(PreviewPan.Anchor anchor) {
		PreviewView view = this.panel.view(this.isometric());
		return PreviewPan.anchoredOffset(this.viewLens(), view.exactX(), view.exactZ(), this.frameLens(), this.frame.centerX(), this.frame.centerZ(), anchor);
	}

	/** The point of the land the picture on display shows under the mouse; null beside the land and before there is a picture. */
	@Nullable
	private PreviewPan.Anchor under(double mouseX, double mouseY) {
		if (this.frame == null) return null;
		double height = this.heightUnder(mouseX, mouseY);
		if (Double.isNaN(height)) return null;
		return PreviewPan.under(this.frameLens(), this.frame.centerX(), this.frame.centerZ(), this.frameOffset(), this.fromMiddleX(mouseX), this.fromMiddleY(mouseY), height);
	}

	private double fromMiddleX(double mouseX) {
		return WindowPixels.now().unitX(mouseX) - this.getX() - this.width / 2.0D;
	}

	private double fromMiddleY(double mouseY) {
		return WindowPixels.now().unitY(mouseY) - this.getY() - this.height / 2.0D;
	}

	/** Null beside the land and before there is any. */
	@Nullable
	abstract Place place(double mouseX, double mouseY);

	/** Drops the frame that is on its way; the picture stays. Returns the generation that begins, which is still without a frame. */
	final long dropFrame() {
		long generation = this.session().begin();
		this.draft.request(generation, false);
		return generation;
	}

	/** The canvas goes off display. */
	void suspend() {
		this.dropFrame();
		this.refiner.close();
		this.closeHover();
		this.dragging = false;
	}

	void place(int x, int y, int size) {
		this.setPosition(x, y);
		this.setSize(size, size);
		this.dragging = false;
	}

	@Nullable
	final RenderMode askedView() {
		return this.askedView;
	}

	final boolean dragging() {
		return this.dragging;
	}

	/** What the frame on display knows of the READY result on hand. */
	@Nullable
	protected final ReadyPreviewFacts.Grid shownFacts() {
		return this.frame == null ? null : shownFacts(this.facts, this.frame.size(), this.panel.coordinator());
	}

	@Nullable
	static ReadyPreviewFacts.Grid shownFacts(@Nullable ReadyPreviewFacts.Grid facts, int size, FluvialPreviewCoordinator coordinator) {
		if (facts == null || facts.size() != size) return null;
		var ready = coordinator.readyFacts();
		return ready != null && facts.identity().equals(ready.identity()) ? facts : null;
	}

	/**
	 * Has the frame made and shown. {@code frame} comes without land. {@code geometry}: the READY facts also shape the picture, in every view.
	 *
	 * @param deliver runs what it is given on the client thread, unless a newer frame has been asked for
	 */
	protected final void make(PreviewTerrain.Request request, long generation, PreviewFrame frame, boolean geometry, ReadyPreviewHold hold, Consumer<Runnable> deliver) {
		PreviewSession session = this.session();
		var coordinator = this.panel.coordinator();
		this.askedView = request.view();
		var land = request.land(session, generation, hold, frame.centerX(), frame.centerZ(), frame.sampleScale());
		var result = coordinator.pictureFacts();
		var ready = geometry || request.view().fluvialFacts() ? result : null;
		var samples = frame.samples();
		var facts = this.refiner.start(ready, request.view(), geometry, samples,
			() -> session.isCurrent(generation) && ready != null && coordinator.isReady(ready),
			ready == null ? null : hold.beforeExact(land.thenApply(PreviewTerrain.Land::tile)));
		hold.afterExact(facts);
		// The marks need no tile, so they draw the READY layer before it comes.
		var marks = RealisticMarks.async(request.result(), samples, () -> session.isCurrent(generation), ThreadPools.BACKGROUND);
		boolean drafting = request.result() != null && result != null;
		this.draft.request(generation, drafting);
		CompletableFuture<Arrived> known = facts.first().thenCombine(marks, (grid, frameMarks) -> new Arrived(null, frameMarks, grid));
		if (drafting) hold.await(known);
		Minecraft minecraft = Minecraft.getInstance();
		known.thenAccept(arrived -> minecraft.execute(() -> this.showDraft(generation, frame, arrived)));
		land.thenCombine(known, (made, arrived) -> new Arrived(made, arrived.marks(), arrived.facts()))
			.thenAccept(arrived -> deliver.accept(() -> this.show(generation, frame, arrived, request.overlay())))
			.exceptionally(failure -> {
				minecraft.execute(() -> {
					this.draft.failed(generation);
					if (session.isCurrent(generation)) this.panel.frameSettled(this.isometric());
				});
				this.panel.reportFrameFailure(session, generation, request.overlay(), failure);
				return null;
			});
	}

	private void show(long generation, PreviewFrame frame, Arrived arrived, String overlay) {
		this.frame = frame.with(arrived.land());
		this.marks = arrived.marks();
		// After its draft the frame keeps the newest READY copy.
		if (!this.draft.framed(generation)) {
			this.facts = arrived.facts();
			this.refiner.install();
		}
		this.panel.terrain().shown(this.isometric(), arrived.land());
		this.framed(overlay);
		this.panel.pictureOf(this);
		this.panel.frameSettled(this.isometric());
	}

	private void showDraft(long generation, PreviewFrame frame, Arrived arrived) {
		// The whole picture of the other canvas is better than the first parts of this one.
		if (this.panel.shownCanvas(this) != this) return;
		if (!this.session().isCurrent(generation) || !this.draft.accepts(generation) || !this.showsDraft(arrived.marks(), arrived.facts())) return;
		this.draft.show(generation);
		this.frame = frame;
		this.marks = arrived.marks();
		this.facts = arrived.facts();
		this.refiner.install();
		this.drafted();
	}

	/** The marks as far as they belong to the picture on display. */
	@Nullable
	protected final RealisticMarks shownMarks() {
		return this.marks != null && this.frame != null && this.marks.size() == this.frame.size() ? this.marks : null;
	}

	void close() {
		this.closeHover();
		this.refiner.close();
	}

	private void closeHover() {
		if (this.hover != null) this.hover.close();
		this.hover = null;
		this.highlight = null;
	}

	private void drawHover(GuiGraphics graphics) {
		if (this.panel.mode(this.isometric()) != RenderMode.ATLAS) {
			if (this.hover != null || this.highlight != null) this.closeHover();
			return;
		}
		var selected = this.panel.highlighted();
		if (selected == null || this.highlight == null || this.dragging || !this.panel.pickable(this)) {
			if (this.hover != null) this.hover.clear();
			return;
		}
		if (this.hover == null) this.hover = new AtlasHover();
		this.drawAtPicture(graphics, (x, y) -> this.hover.draw(graphics, this.highlight, selected, x, y, this.width, this.height));
	}

	@FunctionalInterface
	protected interface AtPicture {
		void draw(int left, int top);
	}

	/** Draws the picture, or what lies on it, where the picture stands now, and nothing beside the canvas. */
	protected final void drawAtPicture(GuiGraphics graphics, AtPicture drawn) {
		PreviewPan.Offset shift = this.frameOffset();
		graphics.enableScissor(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height);
		drawn.draw(this.getX() + shift.pixelX(), this.getY() + shift.pixelY());
		graphics.disableScissor();
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (!this.visible || !this.isMouseOver(mouseX, mouseY)) return false;
		this.panel.focus(this.isometric());
		if (button != 0) return !this.dragging && this.panel.lookAround(button, () -> {
			if (!this.panel.pickable(this)) return null;
			Place place = this.panel.shownCanvas(this).place(mouseX, mouseY);
			return place == null ? null : new PreviewPan.Centre(place.worldX(), place.worldZ());
		});
		this.dragging = true;
		this.grip.take(this.fromMiddleX(mouseX), this.fromMiddleY(mouseY),this.panel.view(this.isometric()));
		return true;
	}

	@Override
	public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
		PreviewCanvas shown = this.panel.shownCanvas(this);
		if (button != 0 || !this.dragging || shown.frame == null) return false;
		this.grip.drag(this.fromMiddleX(mouseX), this.fromMiddleY(mouseY),this.panel.view(this.isometric()), shown::dragged, shown::viewLens);
		this.panel.viewMoved();
		return true;
	}

	@Override
	public boolean mouseReleased(double mouseX, double mouseY, int button) {
		if (button != 0 || !this.dragging) return false;
		this.dragging = false;
		if (this.grip.pulled()) {
			this.panel.viewReleased();
			return true;
		}
		if (!this.panel.pickable(this)) return true;
		Place place = this.panel.shownCanvas(this).place(mouseX, mouseY);
		if (place == null) return true;
		if (Screen.hasShiftDown()) {
			Minecraft.getInstance().keyboardHandler.setClipboard(place.worldX() + ":" + place.worldZ());
		} else {
			this.panel.selectSpawn(place.worldX(), place.worldZ());
		}
		return true;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (!this.visible || !this.isMouseOver(mouseX, mouseY)) return false;
		PreviewCanvas shown = this.panel.shownCanvas(this);
		// Read before the zoom changes.
		PreviewPan.Anchor under = this.panel.pickable(this) ? shown.under(mouseX, mouseY) : null;
		double zoom = this.panel.zoom(this.isometric());
		if (!this.panel.scroll(this.isometric(), scrollY, under, this.fromMiddleX(mouseX), this.fromMiddleY(mouseY), shown::viewLens)) return false;
		shown.zoomed = Util.getMillis();
		if (this.dragging && this.panel.zoom(this.isometric()) != zoom) this.grip.again(this.fromMiddleX(mouseX), this.fromMiddleY(mouseY), this.panel.view(this.isometric()));
		return true;
	}

	@Override
	protected final void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		int x = this.getX();
		int y = this.getY();
		PreviewCanvas shown = this.panel.shownCanvas(this);
		shown.drawPicture(graphics);
		if (shown == this) this.drawHover(graphics);
		if (this.dragging && this.grip.pulled()) shown.dragged = Util.getMillis();
		if (!this.panel.status().render(graphics, this)) shown.drawOver(graphics, x, y, mouseX, mouseY);
		graphics.renderOutline(x, y, this.width, this.height, EDGE);
	}

	private void drawOver(GuiGraphics graphics, int x, int y, int mouseX, int mouseY) {
		if (this.frame != null) this.drawSpawn(graphics);
		int top = this.panel.status().renderNotice(graphics, x, y, this.width);
		if (this.frame == null) return;
		long now = Util.getMillis();
		boolean onMap = mouseX >= x && mouseX < x + this.width && mouseY >= y && mouseY < y + this.height;
		boolean dropped = now - this.dragged >= STILL_MILLIS;
		var facts = this.shownFacts();
		RenderMode view = this.panel.mode(this.isometric());
		if (view != this.keyedView || facts != this.keyed && dropped && now - this.zoomed >= STILL_MILLIS) {
			this.keyedView = view;
			this.keyed = facts;
			this.waters = PreviewKeys.waters(view, facts);
		}
		boolean uncomputed = this.marks != null && this.marks.anyUncomputed();
		int bottom = PreviewKeys.draw(graphics, x, y, this.width, this.height, this.waters, uncomputed,
			box -> this.keyAside.aside(box, mouseX, mouseY, onMap, now) || !dropped);
		if (this.refiner.coarse() && !this.draft.waiting()) {
			ReadyPreviewHint.drawCoarse(graphics, x, top, this.width, bottom, box -> this.hintAside.aside(box, mouseX, mouseY, onMap, now) || !dropped);
		}
	}

	/** Ground no picture covers yet, or that a drag has uncovered. */
	protected final void drawEmpty(GuiGraphics graphics) {
		graphics.fill(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height, GROUND);
	}

	/**
	 * The colour of the cross: that of the chosen block, or that of the place where the search for the spawn begins, which the 3D picture shows
	 * for the middle of the continent alone. Null for no cross.
	 */
	@Nullable
	protected final Integer spawnColor() {
		WorldSettings.Properties properties = this.panel.preset().world().properties;
		if (properties.spawnType == SpawnType.USER_SELECTED) return SpawnCross.SELECTED;
		return !this.isometric() || properties.spawnType == SpawnType.CONTINENT_CENTER ? SpawnCross.SEARCH_START : null;
	}
}
