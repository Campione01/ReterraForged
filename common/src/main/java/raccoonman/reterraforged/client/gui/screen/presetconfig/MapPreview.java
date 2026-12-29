package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** The land from above. */
final class MapPreview extends PreviewCanvas {
	private static final int SIZE = PreviewTerrain.SIZE;
	private static final int STROKE = 2;

	private final DynamicTexture texture = new DynamicTexture(new NativeImage(SIZE, SIZE, true));
	private final ResourceLocation textureId = Minecraft.getInstance().getTextureManager()
		.register(RTFCommon.MOD_ID + "-preview-" + Integer.toUnsignedString(System.identityHashCode(this)), this.texture);
	private final PreviewSession session = new PreviewSession();

	MapPreview(PreviewPanel panel) {
		super(panel, "map", 150);
	}

	@Override
	void regenerate(boolean resize, ReadyPreviewHold hold) {
		long generation = this.session.begin();
		var request = this.panel.request();
		PreviewView view = this.panel.view();
		int sampleScale = this.sampleScale();
		var frame = new PreviewFrame(null, view.centerX(), view.centerZ(), sampleScale, SIZE * sampleScale, 0.0F, PreviewHeights.of(request.preset().world().properties),
			view.fit.fitted(), request.result() != null);
		this.make(request, generation, frame, false, hold, show -> Minecraft.getInstance().execute(() -> {
			if (this.session.isCurrent(generation)) show.run();
		}));
	}

	private int sampleScale() {
		double zoom = this.panel.zoom();
		return this.panel.hydrology().realistic() ? this.panel.view().fit.span(zoom) / SIZE : PreviewScale.sampleScale(zoom);
	}

	@Override
	protected PreviewSession session() {
		return this.session;
	}

	@Override
	protected boolean isometric() {
		return false;
	}

	@Override
	protected void framed(String overlay) {
		this.redraw();
		this.panel.coordinator().frameShown(false, overlay);
	}

	@Override
	protected void drafted() {
		this.redraw();
	}

	@Override
	protected boolean showsDraft(@Nullable RealisticMarks marks, @Nullable ReadyPreviewFacts.Grid facts) {
		return marks != null || facts != null;
	}

	@Override
	void redraw() {
		if (this.frame == null) return;
		RenderMode mode = this.panel.mode();
		ReadyPreviewFacts.Grid grid = this.shownFacts();
		ReadyPreviewFacts.Grid facts = grid != null && grid.colours(mode) ? grid : null;
		Tile tile = this.frame.tile();
		if (tile == null) this.paintDraft(facts);
		else this.paint(tile, mode, facts);
		this.texture.upload();
	}

	private void paintDraft(@Nullable ReadyPreviewFacts.Grid facts) {
		NativeImage pixels = this.texture.getPixels();
		RealisticMarks marks = this.shownMarks();
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) pixels.setPixelRGBA(x, z, ReadyPreviewDraft.mapPixel(x, z, SIZE, facts, marks, ISLAND_OUTLINE));
		}
	}

	private void paint(Tile tile, RenderMode mode, @Nullable ReadyPreviewFacts.Grid facts) {
		int width = tile.getBlockSize().size();
		NativeImage pixels = this.texture.getPixels();
		RealisticMarks marks = this.shownMarks();
		BiomeMap biomes = this.frame.biomes(mode);
		PreviewHeights heights = this.frame.heights();
		tile.iterate((cell, x, z) -> {
			if (x < STROKE || z < STROKE || x >= width - STROKE || z >= width - STROKE) {
				pixels.setPixelRGBA(x, z, Color.BLACK.getRGB());
				return;
			}
			int color = biomes != null ? biomes.color(x, z) : heights.color(mode, cell, tile.lookup(x + 1, z), tile.lookup(x, z + 1), this.frame.sampleScale());
			if (facts != null) color = facts.color(x, z, color);
			if (marks != null && !heights.cutsOff(mode, cell)) {
				if (!marks.owned(x, z)) color = UncomputedShade.apply(color, x, z);
				if (facts == null) color = RealisticMarks.blendWater(color, marks.waterShade(x, z));
				if (marks.outline(x, z)) color = ISLAND_OUTLINE;
			}
			pixels.setPixelRGBA(x, z, color);
		});
	}

	@Override
	void refine(@Nullable FluvialPreviewCoordinator.ReadyFacts ready) {
		var grid = this.refiner.poll(ready, this.panel.mode().fluvialFacts());
		if (grid == null || this.frame == null) return;
		this.facts = grid;
		this.redraw();
	}

	@Override
	protected void drawPicture(GuiGraphics graphics) {
		PreviewPan.Offset shift = this.frameOffset();
		if (this.frame == null || this.frame.tile() == null || shift.pixelX() != 0 || shift.pixelY() != 0) this.drawEmpty(graphics);
		if (this.frame == null) return;
		RenderSystem.enableBlend();
		RenderSystem.defaultBlendFunc();
		graphics.enableScissor(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height);
		graphics.blit(this.textureId, this.getX() + shift.pixelX(), this.getY() + shift.pixelY(), 0, 0, this.width, this.height, this.width, this.height);
		graphics.disableScissor();
	}

	@Override
	protected void drawSpawn(GuiGraphics graphics) {
		Integer color = this.spawnColor();
		if (color == null || this.frame.tile() == null) return;
		PreviewPan.Centre spawn = this.panel.terrain().spawn();
		int span = this.frame.visibleSpan();
		// On the picture, wherever that stands.
		PreviewPan.Offset shift = this.frameOffset();
		int x = this.getX() + this.width / 2 + NoiseUtil.round((float) (spawn.x() - this.frame.centerX()) / span * this.width + shift.x());
		int y = this.getY() + this.height / 2 + NoiseUtil.round((float) (spawn.z() - this.frame.centerZ()) / span * this.height + shift.y());
		if (x < this.getX() || x > this.getX() + this.width || y < this.getY() || y > this.getY() + this.height) return;
		SpawnCross.draw(FluvialCanvas.of(graphics, Minecraft.getInstance().font), x, y, color);
	}

	@Override
	PreviewPan.Offset frameOffset() {
		if (this.frame == null) return PreviewPan.Offset.NONE;
		PreviewView view = this.panel.view();
		if (view.anchor() != null) return this.anchoredOffset(view.anchor());
		return PreviewPan.mapOffset(this.frame.centerX(), this.frame.centerZ(), view.centerX(), view.centerZ(), this.frame.visibleSpan(), this.width, this.height);
	}

	@Override
	protected PreviewPan.Lens frameLens() {
		return PreviewPan.Lens.map(this.frame.visibleSpan(), this.width, this.height);
	}

	@Override
	protected PreviewPan.Lens viewLens() {
		return PreviewPan.Lens.map(SIZE * this.sampleScale(), this.width, this.height);
	}

	@Override
	protected double heightUnder(double mouseX, double mouseY) {
		return 0.0D;
	}

	@Override
	protected PreviewPan.Centre dragged(double dx, double dy, int fromX, int fromZ) {
		int span = Math.max(1, this.frame.visibleSpan());
		return new PreviewPan.Centre(fromX - NoiseUtil.round((float) (dx * span / this.width)), fromZ - NoiseUtil.round((float) (dy * span / this.height)));
	}

	@Override
	@Nullable
	Place place(double mouseX, double mouseY) {
		if (this.frame == null || this.frame.tile() == null) return null;
		// The pixel shown under the mouse, through the shift a drag gives the frame, read against the frame's own centre.
		PreviewPicking.Pick pick = PreviewPicking.mapUnderMouse(mouseX, mouseY, this.getX(), this.getY(), this.width, this.frameOffset(), this.frame.size(),
			(int) this.frame.sampleScale(), this.frame.centerX(), this.frame.centerZ());
		return pick == null ? null : this.panel.describe(this.frame, this.shownFacts(), pick.cellX(), pick.cellZ(), pick.worldX(), pick.worldZ());
	}

	@Override
	void close() {
		this.session.close();
		super.close();
		Minecraft.getInstance().getTextureManager().release(this.textureId);
	}
}
