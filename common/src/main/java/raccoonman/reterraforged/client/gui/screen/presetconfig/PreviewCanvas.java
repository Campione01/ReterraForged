package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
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
	private static final int GROUND = 0x9C000000;

	/** What lies under the mouse. {@code mod}: whose biome it is, in the view of the mods, else empty. */
	record Place(int worldX, int worldZ, String terrain, String value, String mod) {
	}

	/** What arrives for a frame; a draft comes without land. */
	private record Arrived(@Nullable PreviewTerrain.Land land, @Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts) {
	}

	protected final PreviewPanel panel;
	/** The picture on display; null before the first one. */
	@Nullable
	protected PreviewFrame frame;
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
		PreviewView view = this.panel.view();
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
		return mouseX - this.getX() - this.width / 2.0D;
	}

	private double fromMiddleY(double mouseY) {
		return mouseY - this.getY() - this.height / 2.0D;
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
		var result = coordinator.readyFacts();
		var ready = geometry || request.view().fluvialFacts() ? result : null;
		float left = frame.centerX() - frame.origin(), top = frame.centerZ() - frame.origin();
		var facts = this.refiner.start(ready, request.view(), geometry, left, top, frame.sampleScale(), PreviewTerrain.SIZE,
			() -> session.isCurrent(generation) && ready != null && coordinator.isReady(ready),
			ready == null ? null : land.thenApply(PreviewTerrain.Land::tile));
		// The marks need no tile, so they draw the READY layer before it comes.
		var marks = RealisticMarks.async(request.result(), left, top, frame.sampleScale(), PreviewTerrain.SIZE, () -> session.isCurrent(generation), ThreadPools.BACKGROUND);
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
					if (session.isCurrent(generation)) this.panel.frameSettled();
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
		this.panel.frameSettled();
	}

	private void showDraft(long generation, PreviewFrame frame, Arrived arrived) {
		// The whole picture of the other canvas is better than the first parts of this one.
		if (this.panel.shownCanvas() != this) return;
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
		this.refiner.close();
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (!this.visible || !this.isMouseOver(mouseX, mouseY)) return false;
		if (button != 0) return !this.dragging && this.panel.lookAround(button, () -> {
			Place place = this.panel.shownCanvas().place(mouseX, mouseY);
			return place == null ? null : new PreviewPan.Centre(place.worldX(), place.worldZ());
		});
		this.dragging = true;
		this.grip.take(mouseX, mouseY, this.panel.view());
		return true;
	}

	@Override
	public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
		PreviewCanvas shown = this.panel.shownCanvas();
		if (button != 0 || !this.dragging || shown.frame == null) return false;
		this.grip.drag(mouseX, mouseY, this.panel.view(), shown::dragged, shown::viewLens);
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
		Place place = this.panel.shownCanvas().place(mouseX, mouseY);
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
		PreviewCanvas shown = this.panel.shownCanvas();
		// Read before the zoom changes.
		PreviewPan.Anchor under = shown.under(mouseX, mouseY);
		double zoom = this.panel.zoom();
		if (!this.panel.scroll(scrollY, under, this.fromMiddleX(mouseX), this.fromMiddleY(mouseY), shown::viewLens)) return false;
		if (this.dragging && this.panel.zoom() != zoom) this.grip.again(mouseX, mouseY, this.panel.view());
		return true;
	}

	@Override
	protected final void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		int x = this.getX();
		int y = this.getY();
		PreviewCanvas shown = this.panel.shownCanvas();
		shown.drawPicture(graphics);
		if (!this.panel.status().render(graphics, this)) shown.drawOver(graphics, x, y);
		graphics.renderOutline(x, y, this.width, this.height, EDGE);
	}

	private void drawOver(GuiGraphics graphics, int x, int y) {
		if (this.frame != null) this.drawSpawn(graphics);
		this.panel.status().renderNotice(graphics, x, y, this.width);
		if (this.frame == null) return;
		int keyBottom = y + this.height;
		if (this.marks != null && this.marks.anyUncomputed()) keyBottom = PreviewKeys.drawUncomputed(graphics, x, y, this.width, this.height);
		if (PreviewKeys.explainsFlow(this.panel.mode(), this.shownFacts())) keyBottom = PreviewKeys.drawFlow(graphics, x, keyBottom, this.width);
		if (this.refiner.refining() || this.draft.waiting()) ReadyPreviewHint.draw(graphics, x, y, this.width, this.height, keyBottom);
		else if (this.refiner.coarse()) ReadyPreviewHint.drawCoarse(graphics, x, y, this.width, this.height, keyBottom);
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
