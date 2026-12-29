package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** The land in 3D, seen from the south. */
final class IsometricPreview extends PreviewCanvas {
	/** What a frame is made from besides the settings; a new size of the canvas alone keeps it. */
	private record Inputs(long seed, RegistryAccess registries, String overlay, boolean biomes, int centerX, int centerZ, double zoom, int visibleSpan, boolean fitted) {
	}

	@Nullable
	private DynamicTexture texture;
	@Nullable
	private ResourceLocation textureId;
	private final Preview3DFrames<Inputs> frames = new Preview3DFrames<>();
	private final float[] hsbCache = new float[3];
	private FitIslandView.Projection projection;
	/** The cell painted at each raster pixel of the frame on display; null until the frame is painted. */
	@Nullable
	private PreviewPicking picking;
	private String frameIdentity = FluvialPreviewCoordinator.NO_OVERLAY;
	private boolean dirty;

	IsometricPreview(PreviewPanel panel) {
		super(panel, "isometric", 300);
	}

	@Override
	void regenerate(boolean resize, ReadyPreviewHold hold) {
		var request = this.panel.request();
		PreviewView view = this.panel.view();
		double zoom = this.panel.zoom();
		boolean fitted = this.panel.hydrology().realistic() && view.fit.fitted();
		int visibleSpan = fitted ? view.fit.span(zoom) : PreviewScale.worldSpan(zoom);
		float sampleScale = fitted ? visibleSpan / (float) PreviewTerrain.SIZE : PreviewScale.isometricSampleScale(zoom, this.width);
		var inputs = new Inputs(request.seed(), request.registries(), request.overlay(), request.view().showsBiomes(), view.centerX(), view.centerZ(), zoom, visibleSpan, fitted);
		var asked = this.frames.request(inputs, sampleScale, this.width, this.height, resize);
		// Without its frame the picture stays until the next one is painted, stretched to the new size and without a place under the mouse.
		if (resize && !asked.keepFrame()) this.forgetFrame();
		else if (asked.reproject()) {
			if (!this.frame.fitted()) this.project(this.frame);
			this.dirty = true;
		}
		if (!asked.generate()) {
			this.draft.request(asked.generation(), false);
			this.panel.frameSettled();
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
		this.projection = null;
		this.picking = null;
		this.dirty = false;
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
		this.frameIdentity = overlay;
		this.drafted();
	}

	@Override
	protected void drafted() {
		this.picking = null;
		this.project(this.frame);
		this.dirty = true;
	}

	@Override
	protected boolean showsDraft(@Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts) {
		return facts != null;
	}

	// The projection of every view that is not fitted to an island; it does not depend on the zoom.
	private FitIslandView.Projection unfitted(int tileSize) {
		return new FitIslandView.Projection(this.width, this.height, PreviewScale.isometricHalfWidth(this.width, tileSize),
			PreviewScale.isometricHalfHeight(this.width, tileSize));
	}

	private void project(PreviewFrame frame) {
		int tileSize = frame.size();
		if (!frame.fitted()) {
			this.projection = this.unfitted(tileSize);
			return;
		}
		var facts = shownFacts(this.facts, tileSize, this.panel.coordinator());
		Tile tile = frame.tile();
		int maxLift = 0;
		for (int z = 0; z < tileSize; z++) {
			for (int x = 0; x < tileSize; x++) {
				// A draft lifts its READY columns alone.
				float height = tile == null ? 0.0F : PreviewSurfaceHeight.top(tile.lookup(x, z), frame.realistic());
				if (facts != null && facts.solid(x, z) != Integer.MIN_VALUE) height = frame.levels().scale(Math.max(facts.solid(x, z), facts.fluid(x, z)));
				maxLift = Math.max(maxLift, Math.abs(NoiseUtil.round(height * 2 * frame.heightScaleFactor())));
			}
		}
		this.projection = FitIslandView.Projection.fitted(tileSize, maxLift);
	}

	@Override
	void redraw() {
		if (this.frame != null) this.dirty = true;
	}

	@Override
	void paintPending() {
		if (this.dirty) this.paint();
	}

	@Override
	void refine(@Nullable FluvialPreviewCoordinator.ReadyFacts ready) {
		var grid = this.refiner.poll(ready, true);
		if (grid == null || this.frame == null) return;
		this.facts = grid;
		// A fitted frame keeps its projection until the copy is exact, so nothing moves.
		if (this.frame.fitted() && this.refiner.complete()) this.project(this.frame);
		this.dirty = true;
	}

	@Override
	PreviewPan.Offset frameOffset() {
		if (this.frame == null || this.projection == null) return PreviewPan.Offset.NONE;
		PreviewView view = this.panel.view();
		if (view.anchor() != null) return this.anchoredOffset(view.anchor());
		return PreviewPan.isometricOffset(this.projection, this.frame.sampleScale(), this.frame.centerX(), this.frame.centerZ(), view.centerX(), view.centerZ(),
			this.width, this.height);
	}

	@Override
	protected PreviewPan.Lens frameLens() {
		return PreviewPan.Lens.isometric(this.projection, this.frame.sampleScale(), this.frame.heightScaleFactor(), this.width, this.height);
	}

	// Asked for only after a turn of the wheel, which leaves Fit.
	@Override
	protected PreviewPan.Lens viewLens() {
		double zoom = this.panel.zoom();
		return PreviewPan.Lens.isometric(this.unfitted(PreviewTerrain.SIZE), PreviewScale.isometricSampleScale(zoom, this.width), PreviewScale.heightScaleFactor(zoom),
			this.width, this.height);
	}

	@Override
	protected double heightUnder(double mouseX, double mouseY) {
		if (this.frame == null || this.frame.tile() == null || this.picking == null || this.projection == null) return Double.NaN;
		int[] raster = PreviewPicking.rasterUnderMouse(mouseX, mouseY, this.getX(), this.getY(), this.frameOffset(), this.width, this.height, this.projection);
		int picked = this.picking.cellAt(raster[0], raster[1]);
		if (picked < 0) return Double.NaN;
		int size = this.frame.size();
		int x = picked % size, z = picked / size;
		var grid = this.shownFacts();
		// As painted: a column stands at its ground, or at the water over it.
		float height = PreviewFrame.columnHeight(grid, this.frame.tile().lookup(x, z), this.frame.levels(), this.frame.realistic(), x, z);
		if (grid != null && grid.solid(x, z) != Integer.MIN_VALUE && grid.fluid(x, z) != Integer.MIN_VALUE) height = Math.max(height, this.frame.levels().scale(grid.fluid(x, z)));
		int lift = NoiseUtil.round(height * this.projection.halfWidth() * 2 * this.frame.heightScaleFactor());
		return PreviewPicking.heightOnColumn(PreviewPicking.column(this.projection, x - size / 2, z - size / 2, lift), height, raster[1]);
	}

	@Override
	protected PreviewPan.Centre dragged(double dx, double dy, int fromX, int fromZ) {
		// The picture follows the mouse: a drag moves the centre along the isometric axes it shows.
		return PreviewPan.isometricDrag(this.projection, this.frame.sampleScale(), dx, dy, this.width, this.height, fromX, fromZ);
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
		graphics.enableScissor(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height);
		graphics.blit(this.textureId, this.getX() + shift.pixelX(), this.getY() + shift.pixelY(), this.width, this.height, 0.0F, 0.0F,
			pixels.getWidth(), pixels.getHeight(), pixels.getWidth(), pixels.getHeight());
		graphics.disableScissor();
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
		// A draft is no frame of the result.
		if (this.frame.tile() != null) this.panel.coordinator().frameShown(true, this.frameIdentity);
	}

	private void paintTerrain(NativeImage pixels) {
		pixels.fillRect(0, 0, pixels.getWidth(), pixels.getHeight(), 0xFF000000);

		Tile tile = this.frame.tile();
		int tileSize = this.frame.size();
		int blockWidth = this.projection.halfWidth() * 2;
		float heightScale = blockWidth * this.frame.heightScaleFactor();
		int halfTile = tileSize / 2;
		RenderMode mode = this.panel.mode();
		var grid = this.shownFacts();
		boolean coloured = grid != null && grid.colours(mode);
		RealisticMarks marks = this.shownMarks();
		BiomeMap biomes = this.frame.biomes(mode);
		PreviewPicking picking = new PreviewPicking(pixels.getWidth(), pixels.getHeight());

		for (int z = 0; z < tileSize; z++) {
			for (int x = 0; x < tileSize; x++) {
				Cell cell = tile == null ? null : tile.lookup(x, z);
				// A READY column stands at its solid top, and its water is drawn above it, in every view.
				boolean placed = grid != null && grid.solid(x, z) != Integer.MIN_VALUE;
				// A draft draws its READY columns alone, in the view's READY colours or a neutral ground.
				if (cell == null && !placed) continue;
				int baseColor = cell == null ? ReadyPreviewDraft.LAND : biomes != null ? biomes.color(x, z) : this.frame.heights().color(mode, cell,
					tile.lookup(Math.min(x + 1, tileSize - 1), z), tile.lookup(x, Math.min(z + 1, tileSize - 1)), this.frame.sampleScale());
				boolean cutOff = cell != null && this.frame.heights().cutsOff(mode, cell);
				if (coloured) baseColor = grid.color(x, z, baseColor);
				if (marks != null && !cutOff) {
					if (!marks.owned(x, z)) baseColor = UncomputedShade.apply(baseColor, x, z);
					// A sample can miss a river that is narrower than the way to the next one.
					if (!coloured) baseColor = RealisticMarks.blendWater(baseColor, marks.waterShade(x, z));
					if (marks.outline(x, z)) baseColor = ISLAND_OUTLINE;
				}
				int shadedColor = cutOff ? baseColor : this.jitterColor(baseColor, x, z);
				float solid = cell == null ? 0.0F : PreviewSurfaceHeight.top(cell, this.frame.realistic());
				int fluid = Integer.MIN_VALUE;
				if (placed) {
					solid = this.frame.levels().scale(grid.solid(x, z));
					fluid = grid.fluid(x, z);
				}
				int lift = NoiseUtil.round(solid * heightScale);
				PreviewPicking.Column column = PreviewPicking.column(this.projection, x - halfTile, z - halfTile, lift);
				int left = column.left(), top = column.top(), bottom = column.ground() + column.blockHeight();

				fillRect(pixels, left, top, left + column.blockWidth(), top + column.blockHeight(), shadedColor);
				fillRect(pixels, left, top + column.blockHeight(), left + column.halfWidth(), bottom, this.sideColor(shadedColor, 0.75F, z == tileSize - 1));
				fillRect(pixels, left + column.halfWidth(), top + column.blockHeight(), left + column.blockWidth(), bottom, this.sideColor(shadedColor, 0.60F, x == tileSize - 1));
				if (fluid != Integer.MIN_VALUE) {
					int fluidLift = NoiseUtil.round(this.frame.levels().scale(fluid) * heightScale);
					var surface = PreviewPicking.column(this.projection, x - halfTile, z - halfTile, Math.max(lift, fluidLift));
					// The colours of the flow view tell one water from another.
					int waterColor = coloured && mode == RenderMode.FLUVIAL_FLOW ? shadedColor : RealisticMarks.blendWater(shadedColor, 0.55F);
					fillRect(pixels, left, surface.top(), left + column.blockWidth(), top + column.blockHeight(), waterColor);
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

	private static void fillRect(NativeImage image, int startX, int startY, int endX, int endY, int color) {
		for (int y = Math.max(0, startY); y < Math.min(image.getHeight(), endY); y++) {
			for (int x = Math.max(0, startX); x < Math.min(image.getWidth(), endX); x++) {
				image.setPixelRGBA(x, y, color);
			}
		}
	}

	@Override
	protected void drawSpawn(GuiGraphics graphics) {
		Integer color = this.spawnColor();
		if (color == null) return;
		PreviewPan.Centre spawn = this.panel.terrain().spawn();
		Tile tile = this.frame.tile();
		int tileSize = this.frame.size();
		float scale = this.frame.sampleScale();
		int x = NoiseUtil.round(((float) (spawn.x() - this.frame.centerX()) / scale) + tileSize / 2.0F);
		int z = NoiseUtil.round(((float) (spawn.z() - this.frame.centerZ()) / scale) + tileSize / 2.0F);
		if (x < 0 || x >= tileSize || z < 0 || z >= tileSize) return;
		float height = PreviewFrame.columnHeight(this.shownFacts(), tile == null ? null : tile.lookup(x, z), this.frame.levels(), this.frame.realistic(), x, z);
		if (Float.isNaN(height)) return;

		int halfWidth = this.projection.halfWidth();
		int dx = x - tileSize / 2, dz = z - tileSize / 2;
		int rasterX = this.projection.left(dx, dz) + halfWidth;
		int rasterY = this.projection.top(dx, dz) - NoiseUtil.round(height * halfWidth * 2 * this.frame.heightScaleFactor()) + this.projection.halfHeight();
		PreviewPan.Offset shift = this.frameOffset();
		int markerX = this.getX() + shift.pixelX() + Math.round(rasterX * (float) this.width / this.projection.width());
		int markerY = this.getY() + shift.pixelY() + Math.round(rasterY * (float) this.height / this.projection.height());
		SpawnCross.draw(FluvialCanvas.of(graphics, Minecraft.getInstance().font), markerX, markerY, color);
	}

	@Override
	@Nullable
	Place place(double mouseX, double mouseY) {
		if (this.frame == null || this.frame.tile() == null || this.picking == null || !this.isMouseOver(mouseX, mouseY)) return null;
		// The cell the painter drew under the mouse, heights and sides included, through the shift a drag gives the frame.
		int[] raster = PreviewPicking.rasterUnderMouse(mouseX, mouseY, this.getX(), this.getY(), this.frameOffset(), this.width, this.height, this.projection);
		int picked = this.picking.cellAt(raster[0], raster[1]);
		if (picked < 0) return null;
		int size = this.frame.size();
		int x = picked % size, z = picked / size;
		return this.panel.describe(this.frame, this.shownFacts(), x, z, this.frame.centerX() + NoiseUtil.round((x - size / 2) * this.frame.sampleScale()),
			this.frame.centerZ() + NoiseUtil.round((z - size / 2) * this.frame.sampleScale()));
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
		this.releaseTexture();
	}
}
