package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** The land in 3D, initially seen from the south. */
final class IsometricPreview extends PreviewCanvas {

	/** @param ready the READY result it was asked for with, which a publication that runs out of time does not change */
	record Inputs(long revision, long seed, RegistryAccess registries, String overlay, @Nullable PreviewProjection.Identity ready, RenderMode mode,
		boolean linkedAtlas, int centerX, int centerZ, double zoom, int visibleSpan, boolean fitted) {
		/** Whether a picture of these inputs still shows what the coordinator has drawn now. */
		boolean current(FluvialPreviewCoordinator coordinator) {
			return this.overlay.equals(coordinator.drawnIdentity()) && Objects.equals(this.ready, readyIdentity(coordinator));
		}

		@Nullable
		static PreviewProjection.Identity readyIdentity(FluvialPreviewCoordinator coordinator) {
			var ready = coordinator.pictureFacts();
			return ready == null ? null : ready.identity();
		}
	}

	@Nullable
	private DynamicTexture texture;
	@Nullable
	private ResourceLocation textureId;
	private final Preview3DFrames<Inputs> frames = new Preview3DFrames<>();
	@Nullable
	private Preview3DFrames.Request<Inputs> requested;
	private long frameGeneration;
	private PreviewTurn turn = PreviewTurn.SOUTH;
	@Nullable
	private FitIslandView.Projection fitted;
	@Nullable
	private Preview3DRaster picture;
	@Nullable
	private Preview3DRaster.Source failed;

	IsometricPreview(PreviewPanel panel) {
		super(panel, "isometric", 300);
	}

	void turn(int quarterSteps) {
		PreviewTurn next = this.turn.turn(quarterSteps);
		if (next == this.turn) return;
		this.turn = next;
		this.frames.invalidate();
	}

	@Override
	void regenerate(boolean resize, ReadyPreviewHold hold) {
		var request = this.panel.request(true);
		PreviewView view = this.panel.view(true);
		double zoom = this.panel.zoom(true);
		boolean fitted = this.panel.hydrology().realistic() && view.fit.fitted();
		int visibleSpan = fitted ? view.fit.span(zoom) : PreviewScale.worldSpan(zoom);
		float sampleScale = fitted ? visibleSpan / (float) PreviewTerrain.SIZE : PreviewScale.isometricSampleScale(zoom, this.width);
		var inputs = new Inputs(request.revision(), request.seed(), request.registries(), request.overlay(), Inputs.readyIdentity(this.panel.coordinator()), request.view(), this.panel.mode(true) == RenderMode.ATLAS,
			view.centerX(), view.centerZ(), zoom, visibleSpan, fitted);
		// A draft may already have displaced the last accepted tile. In a pair, both unfinished exact passes must join the new hold.
		boolean reuse = resize && this.frame != null && this.frame.tile() != null && (inputs.ready() == null || this.refiner.complete()
			|| !this.panel.sideBySide() && this.session().isCurrent(this.frameGeneration));
		var asked = this.frames.request(inputs, sampleScale, this.width, this.height, reuse);
		this.requested = asked;
		this.failed = null;
		if (resize && !asked.keepFrame()) this.forgetFrame();
		if (!asked.generate()) {
			this.frameGeneration = asked.generation();
			this.draft.request(asked.generation(), false);
			this.panel.frameSettled(true);
			return;
		}
		var frame = new PreviewFrame(null, view.centerX(), view.centerZ(), sampleScale, visibleSpan, PreviewScale.heightScaleFactor(zoom),
			PreviewHeights.of(request.preset().world().properties), fitted, request.result() != null);
		this.make(request, asked.generation(), frame, true, hold, show -> this.frames.deliver(asked, Minecraft.getInstance()::execute, show));
	}

	private void forgetFrame() {
		this.frame = null;
		this.marks = null;
		this.facts = null;
		this.fitted = null;
		this.picture = null;
		this.highlight = null;
	}

	@Override
	protected PreviewSession session() {
		return this.frames.session();
	}

	@Override
	protected boolean isometric() {
		return true;
	}

	@Override
	protected void framed(String overlay) {
		this.drafted();
	}

	@Override
	protected void drafted() {
		this.frameGeneration = this.requested.generation();
		this.fitted = null;
		this.frames.invalidate();
	}

	@Override
	protected boolean showsDraft(@Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts) {
		return facts != null;
	}

	@Override
	void redraw() {
		// A change of mode needs a new raster. A change of the linked biome only needs the visible mask.
		this.failed = null;
		this.frames.invalidate();
	}

	@Override
	void refine(@Nullable FluvialPreviewCoordinator.ReadyFacts ready) {
		var grid = this.refiner.poll(ready, true);
		if (grid == null || this.frame == null) return;
		this.facts = grid;
		if (this.frame.fitted() && this.refiner.complete()) this.fitted = null;
		this.frames.invalidate();
	}

	/** A previous texture can stay on screen, but only the current one can be picked or acknowledged. */
	@Nullable
	private Preview3DRaster.Source target() {
		if (!this.visible || this.width <= 0 || this.height <= 0 || this.frame == null || this.requested == null
			|| this.requested.generation() != this.frameGeneration || !this.session().isCurrent(this.frameGeneration) || !this.panel.terrain().prepared()) return null;
		if (!this.requested.inputs().current(this.panel.coordinator())) return null;
		return new Preview3DRaster.Source(this.frameGeneration, this.frame, this.shownFacts(), this.shownMarks(), this.panel.mode(true),
			this.panel.mode(true) == RenderMode.ATLAS, this.turn, this.width, this.height);
	}

	@Override
	boolean painting() {
		var target = this.target();
		return target != null && !target.matches(this.failed) && (this.picture == null || !target.matches(this.picture.source()));
	}

	@Override
	void paintPending() {
		if (this.frames.painting()) return;
		var target = this.target();
		if (target == null || target.matches(this.failed)) return;
		if (this.picture != null && target.matches(this.picture.source())) return;
		var fitted = this.fitted;
		this.frames.paint(target.generation(), ThreadPools.BACKGROUND, Minecraft.getInstance()::execute,
			current -> Preview3DRaster.paint(target, fitted, current), this::install, failure -> this.failed(target, failure));
	}

	private void install(Preview3DRaster made) {
		if (!made.source().matches(this.target())) return;
		this.upload(made.pixels());
		this.picture = made;
		this.highlight = made.atlas() == null ? null : new AtlasHighlight(made);
		if (this.frame.fitted()) this.fitted = made.projection();
		if (this.frame.tile() != null && this.panel.shownCanvas(this) == this && made.source().matches(this.target())) {
			this.panel.coordinator().frameShown(true, this.requested.inputs().overlay());
		}
	}

	private void failed(Preview3DRaster.Source target, Throwable failure) {
		if (!target.matches(this.target())) return;
		this.failed = target;
		this.panel.reportFrameFailure(this.session(), target.generation(), this.requested.inputs().overlay(), failure);
	}

	private void upload(int[] colors) {
		NativeImage image = this.ensureTexture(this.width, this.height);
		for (int y = 0; y < this.height; y++) {
			for (int x = 0; x < this.width; x++) image.setPixelRGBA(x, y, colors[y * this.width + x]);
		}
		this.texture.upload();
	}

	@Override
	PreviewPan.Offset frameOffset() {
		if (this.picture == null) return PreviewPan.Offset.NONE;
		var frame = this.picture.source().frame();
		PreviewView view = this.panel.view(true);
		var lens = this.frameLens();
		var shift = view.anchor() == null ? lens.offset(frame.centerX(), frame.centerZ(), view.centerX(), view.centerZ())
			: PreviewPan.anchoredOffset(this.viewLens(), view.exactX(), view.exactZ(), lens, frame.centerX(), frame.centerZ(), view.anchor());
		return new PreviewPan.Offset(shift.pixelX(), shift.pixelY());
	}

	@Override
	protected PreviewPan.Lens frameLens() {
		if (this.picture == null) return this.viewLens();
		var source = this.picture.source();
		return PreviewPan.Lens.isometric(this.picture.projection(), source.frame().sampleScale(), source.frame().heightScaleFactor(), this.width, this.height, source.turn());
	}

	@Override
	protected PreviewPan.Lens viewLens() {
		double zoom = this.panel.zoom(true);
		return PreviewPan.Lens.isometric(Preview3DRaster.unfitted(this.width, this.height, PreviewTerrain.SIZE), PreviewScale.isometricSampleScale(zoom, this.width),
			PreviewScale.heightScaleFactor(zoom), this.width, this.height, this.turn);
	}

	@Override
	protected PreviewPan.Centre dragged(double dx, double dy, int fromX, int fromZ) {
		return this.frameLens().drag(dx, dy, fromX, fromZ);
	}

	@Override
	protected void drawPicture(GuiGraphics graphics) {
		this.paintPending();
		if (this.textureId == null) {
			this.drawEmpty(graphics);
			return;
		}
		NativeImage pixels = this.texture.getPixels();
		PreviewPan.Offset shift = this.frameOffset();
		if (shift.pixelX() != 0 || shift.pixelY() != 0) this.drawEmpty(graphics);
		this.drawAtPicture(graphics, (x, y) -> graphics.blit(this.textureId, x, y, this.width, this.height, 0.0F, 0.0F,
			pixels.getWidth(), pixels.getHeight(), pixels.getWidth(), pixels.getHeight()));
	}

	private boolean current() {
		return this.picture != null && this.picture.source().matches(this.target());
	}

	@Override
	protected void drawSpawn(GuiGraphics graphics) {
		Integer color = this.spawnColor();
		if (color == null || !this.current()) return;
		PreviewPan.Centre spawn = this.panel.terrain().spawn();
		int size = this.frame.size();
		int x = this.frame.samples().columnOf(spawn.x()), z = this.frame.samples().rowOf(spawn.z());
		if (x < 0 || x >= size || z < 0 || z >= size) return;
		float height = this.picture.source().surface(x, z);
		if (Float.isNaN(height)) return;
		int[] at = this.picture.picking().pixelOf(this.column(x, z, height), z * size + x, this.width, this.height);
		PreviewPan.Offset shift = this.frameOffset();
		int markerX = this.getX() + shift.pixelX() + at[0], markerY = this.getY() + shift.pixelY() + at[1];
		if (markerX < this.getX() || markerY < this.getY() || markerX >= this.getX() + this.width || markerY >= this.getY() + this.height) return;
		SpawnCross.draw(FluvialCanvas.of(graphics, Minecraft.getInstance().font), markerX, markerY, color);
	}

	private PreviewPicking.Column column(int x, int z, float height) {
		var projection = this.picture.projection();
		int lift = NoiseUtil.round(height * (projection.halfWidth() * 2 * this.frame.heightScaleFactor()));
		return this.turn.column(projection, x, z, this.frame.size(), lift);
	}

	@Nullable
	private Hit pick(double mouseX, double mouseY) {
		if (!this.isMouseOver(mouseX, mouseY) || !this.current() || this.frame.tile() == null) return null;
		int[] point = PreviewPicking.rasterUnderMouse(WindowPixels.now(), mouseX, mouseY, this.getX(), this.getY(), this.frameOffset(), this.width, this.height,
			this.picture.projection());
		int cell = this.picture.picking().cellAt(point[0], point[1]);
		if (cell < 0) return null;
		return new Hit(cell % this.frame.size(), cell / this.frame.size(), point[1]);
	}

	private record Hit(int x, int z, int row) {
	}

	@Override
	protected double heightUnder(double mouseX, double mouseY) {
		Hit hit = this.pick(mouseX, mouseY);
		if (hit == null) return Double.NaN;
		float height = this.picture.source().surface(hit.x(), hit.z());
		return PreviewPicking.heightOnColumn(this.column(hit.x(), hit.z(), height), height, hit.row());
	}

	@Override
	@Nullable
	ResourceKey<Biome> atlasBiome(double mouseX, double mouseY) {
		if (!this.isMouseOver(mouseX, mouseY) || !this.current() || this.picture.atlas() == null) return null;
		var shift = this.frameOffset();
		var window = WindowPixels.now();
		int x = window.unitFromLeft(mouseX, this.getX()) - shift.pixelX();
		int y = window.unitFromTop(mouseY, this.getY()) - shift.pixelY();
		if (x < 0 || y < 0 || x >= this.width || y >= this.height) return null;
		return this.picture.atlas()[y * this.width + x];
	}

	@Override
	@Nullable
	Place place(double mouseX, double mouseY) {
		Hit hit = this.pick(mouseX, mouseY);
		if (hit == null) return null;
		var view = this.frame.samples();
		return this.panel.describe(true, this.frame, this.picture.source().facts(), hit.x(), hit.z(), view.blockX(hit.x()), view.blockZ(hit.z()));
	}

	private NativeImage ensureTexture(int width, int height) {
		if (this.texture != null && this.texture.getPixels().getWidth() == width && this.texture.getPixels().getHeight() == height) return this.texture.getPixels();
		this.releaseTexture();
		this.texture = new DynamicTexture(new NativeImage(width, height, true));
		this.textureId = Minecraft.getInstance().getTextureManager()
			.register(RTFCommon.MOD_ID + "-preview3d-" + Integer.toUnsignedString(System.identityHashCode(this)), this.texture);
		return this.texture.getPixels();
	}

	private void releaseTexture() {
		if (this.textureId == null) return;
		Minecraft.getInstance().getTextureManager().release(this.textureId);
		this.textureId = null;
		this.texture = null;
	}

	@Override
	void close() {
		this.frames.close();
		super.close();
		this.requested = null;
		this.failed = null;
		this.forgetFrame();
		this.releaseTexture();
	}
}
