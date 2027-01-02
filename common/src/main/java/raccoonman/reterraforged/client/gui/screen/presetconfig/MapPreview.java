package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.RTFCommon;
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
		var request = this.panel.request(false);
		PreviewView view = this.panel.view(false);
		int sampleScale = this.sampleScale();
		var frame = new PreviewFrame(null, view.centerX(), view.centerZ(), sampleScale, SIZE * sampleScale, 0.0F, PreviewHeights.of(request.preset().world().properties),
			view.fit.fitted(), request.result() != null);
		this.make(request, generation, frame, false, hold, show -> Minecraft.getInstance().execute(() -> {
			if (this.session.isCurrent(generation)) show.run();
		}));
	}

	private int sampleScale() {
		double zoom = this.panel.zoom(false);
		return this.panel.hydrology().realistic() ? this.panel.view(false).fit.span(zoom) / SIZE : PreviewScale.sampleScale(zoom);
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
		RenderMode mode = this.panel.mode(false);
		ReadyPreviewFacts.Grid grid = this.shownFacts();
		ReadyPreviewFacts.Grid facts = grid != null && grid.colours(mode) ? grid : null;
		Tile tile = this.frame.tile();
		this.highlight = null;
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
		BiomeMap atlas = this.frame.atlas();
		if (mode == RenderMode.ATLAS && atlas != null) this.highlight = new AtlasHighlight(atlas, width);
		PreviewHeights heights = this.frame.heights();
		tile.iterate((cell, x, z) -> {
			if (x < STROKE || z < STROKE || x >= width - STROKE || z >= width - STROKE) {
				pixels.setPixelRGBA(x, z, Color.BLACK.getRGB());
				return;
			}
			int color = biomes != null ? biomes.color(x, z) : heights.color(mode, cell, tile.lookup(x + 1, z), tile.lookup(x, z + 1), this.frame.sampleScale());
			if (facts != null) color = facts.color(x, z, color);
			boolean outline = false;
			if (marks != null && !heights.cutsOff(mode, cell)) {
				if (!marks.owned(x, z)) color = UncomputedShade.apply(color, x, z);
				if (facts == null) color = PreviewFrame.shadeWater(mode, cell, this.frame.levels(), color, marks.waterShade(x, z));
				outline = marks.outline(x, z);
				if (outline) color = ISLAND_OUTLINE;
			}
			if (this.highlight != null && !outline) this.highlight.save(x, z, color);
			pixels.setPixelRGBA(x, z, color);
		});
	}

	@Override
	void refine(@Nullable FluvialPreviewCoordinator.ReadyFacts ready) {
		var grid = this.refiner.poll(ready, this.panel.mode(false).fluvialFacts());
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
		this.drawAtPicture(graphics, (x, y) -> graphics.blit(this.textureId, x, y, 0, 0, this.width, this.height, this.width, this.height));
	}

	@Override
	protected void drawSpawn(GuiGraphics graphics) {
		Integer color = this.spawnColor();
		if (color == null || this.frame.tile() == null) return;
		PreviewPan.Centre spawn = this.panel.terrain().spawn();
		int scale = WindowPixels.now().scale();
		// On the picture, wherever that stands.
		int[] at = PreviewPicking.mapPixelOf(this.frame.samples(), spawn.x(), spawn.z(), this.width, scale, this.frameOffset());
		if (at == null) return;
		SpawnCross.drawAtPixel(graphics, this.getX(), this.getY(), at[0], at[1], scale, color);
	}

	@Override
	PreviewPan.Offset frameOffset() {
		if (this.frame == null) return PreviewPan.Offset.NONE;
		PreviewView view = this.panel.view(false);
		var shift = view.anchor() != null ? this.anchoredOffset(view.anchor())
			: PreviewPan.mapOffset(this.frame.centerX(), this.frame.centerZ(), view.centerX(), view.centerZ(), this.frame.visibleSpan(), this.width, this.height);
		return new PreviewPan.Offset(shift.pixelX(), shift.pixelY());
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

	@Nullable
	private PreviewPicking.Pick pick(double mouseX, double mouseY) {
		if (this.frame == null || this.frame.tile() == null) return null;
		return PreviewPicking.mapUnderMouse(WindowPixels.now(), mouseX,mouseY, this.getX(), this.getY(), this.width, this.frameOffset(), this.frame.size(),
			(int) this.frame.sampleScale(), this.frame.centerX(), this.frame.centerZ());
	}

	@Override
	@Nullable
	ResourceKey<Biome> atlasBiome(double mouseX, double mouseY) {
		if (this.highlight == null || this.panel.mode(false) != RenderMode.ATLAS) return null;
		var pick = this.pick(mouseX, mouseY);
		return pick == null ? null : this.highlight.biome(pick.cellX(), pick.cellZ());
	}

	@Override
	@Nullable
	Place place(double mouseX, double mouseY) {
		var pick = this.pick(mouseX, mouseY);
		return pick == null ? null : this.panel.describe(false, this.frame, this.shownFacts(), pick.cellX(), pick.cellZ(), pick.worldX(), pick.worldZ());
	}

	@Override
	void close() {
		this.session.close();
		super.close();
		Minecraft.getInstance().getTextureManager().release(this.textureId);
	}
}
