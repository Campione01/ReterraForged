package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/**
 * The landmass map: the visible tiles' pictures, panned by dragging or the arrow keys and zoomed by scrolling or +/-. A click
 * without a drag, or Enter on the keyboard cross, picks the block under it. The screen notices a moved view on its next tick.
 */
final class HydrologyMapWidget extends AbstractWidget {
	/** The note strip's offset from the map's corner, clear of the frame's brass mark. */
	static final int NOTE_INSET = 6;
	/** A narrow map's note wraps rather than hiding its end; a 134 px map needs two lines. */
	static final int NOTE_LINES = 3;
	/** The note's text starts right of its brass bar, and leaves this much to its right edge. */
	static final int NOTE_TEXT_X = 7;
	static final int NOTE_TEXT_RIGHT = 6;
	static final int NOTE_TEXT_TOP = 3;
	/**
	 * The mark's least side: the frame's three lines and a pixel of ground on each side of the state's swatch, so the mark still
	 * shows at the widest zoom, where a map cell is a few pixels across.
	 */
	static final int MARK_MIN = HydrologyLegend.SWATCH + 8;

	interface Listener {
		/** A block was picked by a click or by Enter on the keyboard cross. */
		void picked(int blockX, int blockZ);
	}

	// Arrow keys move the view by an eighth of its side.
	private static final double KEY_PAN = 0.125D;
	// A press that moves less than this many GUI pixels is a click, not a drag.
	private static final double DRAG_SLOP = 2.0D;

	// The neighbours' versions count only while the tile holds the selection, whose ring runs on across the seams.
	private record TileTexture(DynamicTexture texture, ResourceLocation id, int version, @Nullable String selection, List<Integer> seams) {
	}

	/** Where the selected landmass lies, in blocks, and the state the map gives it, if any. */
	record Spot(String id, HydrologySnapshot.Bounds bounds, @Nullable HydrologySnapshot.State state) {
	}

	/** The mark on screen: its frame, and where the swatch of the landmass's state sits, at the landmass itself. */
	record Mark(HydrologyLayout.Rect frame, int swatchX, int swatchY, @Nullable HydrologySnapshot.State state) {
	}

	private final HydrologyScreenModel model;
	private final HydrologyMapView view;
	private final Listener listener;
	private final Map<HydrologyMapTile.Key, TileTexture> textures = new HashMap<>();
	private BooleanSupplier keyboardInput = () -> Minecraft.getInstance().getLastInputType().isKeyboard();
	@Nullable
	private String selectedId;
	@Nullable
	private Spot spot;
	@Nullable
	private int[] point;
	private boolean pressed;
	private boolean dragged;
	private double pressX;
	private double pressY;

	HydrologyMapWidget(HydrologyScreenModel model, HydrologyMapView view, Listener listener) {
		super(0, 0, 0, 0, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP));
		this.model = model;
		this.view = view;
		this.listener = listener;
	}

	/** @param spot where the selection lies, for a mark where the map's samples cannot ring it */
	void select(@Nullable String id, @Nullable Spot spot) {
		this.selectedId = id;
		this.spot = spot;
	}

	/** Where the last input came from, for tests without a game. */
	void useKeyboardInput(BooleanSupplier keyboardInput) {
		this.keyboardInput = keyboardInput;
	}

	/** The map is driven by the keyboard: it has the focus and the last input was a key. */
	boolean keyboardFocus() {
		return this.visible && this.isFocused() && this.keyboardInput.getAsBoolean();
	}

	/** The pregeneration point to mark, or null for none. */
	void markPoint(@Nullable int[] point) {
		this.point = point;
	}

	/** The block under a GUI point of the map. */
	int blockXAt(double mouseX) {
		return (int) Math.floor(this.view.blockX((mouseX - this.getX()) / this.width));
	}

	int blockZAt(double mouseY) {
		return (int) Math.floor(this.view.blockZ((mouseY - this.getY()) / this.height));
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		int x = this.getX(), y = this.getY();
		graphics.fill(x, y, x + this.width, y + this.height, HydrologyPalette.UNKNOWN);
		graphics.enableScissor(x, y, x + this.width, y + this.height);
		Set<HydrologyMapTile.Key> visible = this.view.visibleTiles();
		boolean anyTile = false;
		for (HydrologyMapTile.Key key : visible) {
			HydrologyMapTile tile = this.model.tile(key);
			if (tile == null) {
				continue;
			}
			anyTile = true;
			TileTexture texture = this.texture(key, tile, visible);
			double left = x + this.view.shareX(key.originX()) * this.width;
			double top = y + this.view.shareZ(key.originZ()) * this.height;
			float scale = (float) (HydrologyLimits.TILE_BLOCKS / (double) this.view.span() * this.width / HydrologyMapRaster.SIZE);
			PoseStack pose = graphics.pose();
			pose.pushPose();
			pose.translate(left, top, 0.0D);
			pose.scale(scale, scale, 1.0F);
			graphics.blit(texture.id(), 0, 0, 0.0F, 0.0F, HydrologyMapRaster.SIZE, HydrologyMapRaster.SIZE, HydrologyMapRaster.SIZE, HydrologyMapRaster.SIZE);
			pose.popPose();
		}
		this.releaseTexturesOutside(visible);
		Mark mark = this.mark();
		if (mark != null) {
			drawMark(graphics, mark);
		}
		if (this.point != null) {
			this.cross(graphics, this.screenX(this.point[0] + 0.5D), this.screenY(this.point[1] + 0.5D), 4, HydrologyPalette.TEXT_NOTE);
		}
		boolean keyboard = this.keyboardFocus();
		if (keyboard) {
			this.cross(graphics, x + this.width / 2, y + this.height / 2, 5, HydrologyPalette.CURSOR);
		}
		graphics.disableScissor();
		Font font = Minecraft.getInstance().font;
		FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
		if (!anyTile) {
			FluvialText.drawCentered(canvas, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_LOADING).getString(), x + this.width / 2,
				y + this.height / 2 - 4, this.width - 8, HydrologyPalette.TEXT_DIM);
		}
		// The map's frame is the previews' own: brass corners on the slate edge; keyboard focus still shows as the white outline.
		canvas.sprite(FluvialUiSprites.PANEL_FRAME, x - 1, y - 1, this.width + 2, this.height + 2);
		if (keyboard) {
			graphics.renderOutline(x - 1, y - 1, this.width + 2, this.height + 2, HydrologyPalette.CURSOR);
		}
		Component badge = this.badge(visible);
		if (badge != null) {
			// Detail still to come: a quiet strip with a brass bar inside the frame's corner, without an icon that would read as a box to tick.
			Locale locale = RealisticRefusalScreen.locale(Minecraft.getInstance().getLanguageManager().getSelected());
			List<String> lines = noteLines(font::width, badge.getString(), this.width, locale);
			int w = noteWidth(font::width, lines, this.width);
			int left = x + NOTE_INSET, top = y + NOTE_INSET, height = noteHeight(lines.size());
			canvas.fill(left, top, left + w, top + height, HydrologyPalette.EDGE);
			canvas.fill(left + 1, top + 1, left + w - 1, top + height - 1, HydrologyPalette.MAP_NOTE);
			canvas.fill(left + 1, top + 1, left + 3, top + height - 1, HydrologyPalette.BRASS);
			for (int i = 0; i < lines.size(); i++) {
				canvas.text(lines.get(i), left + NOTE_TEXT_X, top + NOTE_TEXT_TOP + i * HydrologyLayout.LINE, HydrologyPalette.MAP_NOTE_TEXT);
			}
		}
	}

	/** The note's height for this many lines: a line of text with three pixels above and below, eleven more for each further line. */
	static int noteHeight(int lines) {
		return 2 * NOTE_TEXT_TOP + 9 + (Math.max(1, lines) - 1) * HydrologyLayout.LINE;
	}

	/** The note's lines on a map this wide: wrapped at the language's breaks, the last cut only when even three do not hold it. */
	static List<String> noteLines(ToIntFunction<String> width, String text, int mapWidth, Locale locale) {
		return FluvialText.wrap(width, text, noteTextWidth(mapWidth), NOTE_LINES, locale).lines();
	}

	/** The strip's width: its widest line with the strip's margins, never past the frame's inset. */
	static int noteWidth(ToIntFunction<String> width, List<String> lines, int mapWidth) {
		int widest = lines.stream().mapToInt(width).max().orElse(0);
		return Math.min(mapWidth - 2 * NOTE_INSET, NOTE_TEXT_X + widest + NOTE_TEXT_RIGHT);
	}

	static int noteTextWidth(int mapWidth) {
		return mapWidth - 2 * NOTE_INSET - NOTE_TEXT_X - NOTE_TEXT_RIGHT;
	}

	// One line about missing detail in view: river detail still loading or not resident, or owners not yet known.
	@Nullable
	private Component badge(Set<HydrologyMapTile.Key> visible) {
		boolean partial = false, notResident = false, ownersIncomplete = false;
		for (HydrologyMapTile.Key key : visible) {
			HydrologyRiverTile river = this.model.river(key);
			HydrologyMapTile tile = this.model.tile(key);
			partial |= river != null && river.detail() == HydrologyRiverTile.Detail.PARTIAL;
			notResident |= river != null && river.detail() == HydrologyRiverTile.Detail.NOT_RESIDENT;
			ownersIncomplete |= tile != null && !tile.ownershipComplete();
		}
		if (partial) return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_RIVERS_PARTIAL);
		if (notResident) return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_RIVERS_NOT_RESIDENT);
		if (ownersIncomplete) return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_OWNERS_INCOMPLETE);
		return null;
	}

	private int screenX(double blockX) {
		return (int) Math.floor(this.getX() + this.view.shareX(blockX) * this.width);
	}

	private int screenY(double blockZ) {
		return (int) Math.floor(this.getY() + this.view.shareZ(blockZ) * this.height);
	}

	/**
	 * The mark for a selection that holds none of the map's samples in view, so no ring can show it: most islets are smaller than
	 * one sample. Its frame closes the cells the landmass's bounds touch, at least {@link #MARK_MIN} across, and its state's swatch
	 * sits at the landmass. Null while the ring shows the selection, or the mark would be outside the map.
	 */
	@Nullable
	Mark mark() {
		Spot spot = this.spot;
		if (spot == null || !spot.id().equals(this.selectedId)) {
			return null;
		}
		for (HydrologyMapTile.Key key : this.view.visibleTiles()) {
			HydrologyMapTile tile = this.model.tile(key);
			if (tile != null && tile.owners().stream().anyMatch(owner -> owner.id().equals(spot.id()))) {
				return null;
			}
		}
		HydrologySnapshot.Bounds bounds = spot.bounds();
		double cell = HydrologyLimits.GRID_SPACING;
		int left = this.screenX(Math.floorDiv(bounds.minX(), HydrologyLimits.GRID_SPACING) * cell);
		int right = this.screenX((Math.floorDiv(bounds.maxX(), HydrologyLimits.GRID_SPACING) + 1) * cell);
		int top = this.screenY(Math.floorDiv(bounds.minZ(), HydrologyLimits.GRID_SPACING) * cell);
		int bottom = this.screenY((Math.floorDiv(bounds.maxZ(), HydrologyLimits.GRID_SPACING) + 1) * cell);
		if (right - left < MARK_MIN) {
			left = Math.floorDiv(left + right - MARK_MIN, 2);
			right = left + MARK_MIN;
		}
		if (bottom - top < MARK_MIN) {
			top = Math.floorDiv(top + bottom - MARK_MIN, 2);
			bottom = top + MARK_MIN;
		}
		if (right <= this.getX() || left >= this.getRight() || bottom <= this.getY() || top >= this.getBottom()) {
			return null;
		}
		int half = HydrologyLegend.SWATCH / 2;
		int swatchX = Math.clamp(this.screenX((bounds.minX() + bounds.maxX() + 1) / 2.0D) - half, left + 4, right - 4 - HydrologyLegend.SWATCH);
		int swatchZ = Math.clamp(this.screenY((bounds.minZ() + bounds.maxZ() + 1) / 2.0D) - half, top + 4, bottom - 4 - HydrologyLegend.SWATCH);
		return new Mark(new HydrologyLayout.Rect(left, top, right - left, bottom - top), swatchX, swatchZ, spot.state());
	}

	// Ink, brass, ink, so the frame reads on sea and land alike; the swatch is the legend's own, so the two read together.
	private static void drawMark(GuiGraphics graphics, Mark mark) {
		HydrologyLayout.Rect frame = mark.frame();
		graphics.renderOutline(frame.x(), frame.y(), frame.width(), frame.height(), HydrologyPalette.EDGE);
		graphics.renderOutline(frame.x() + 1, frame.y() + 1, frame.width() - 2, frame.height() - 2, HydrologyPalette.BRASS);
		graphics.renderOutline(frame.x() + 2, frame.y() + 2, frame.width() - 4, frame.height() - 4, HydrologyPalette.EDGE);
		if (mark.state() != null) {
			HydrologyLegend.swatch(graphics, mark.swatchX(), mark.swatchY(), mark.state());
		}
	}

	private void cross(GuiGraphics graphics, int cx, int cy, int arm, int color) {
		graphics.fill(cx - arm, cy, cx + arm + 1, cy + 1, color);
		graphics.fill(cx, cy - arm, cx + 1, cy + arm + 1, color);
	}

	private TileTexture texture(HydrologyMapTile.Key key, HydrologyMapTile tile, Set<HydrologyMapTile.Key> visible) {
		int version = this.model.tileVersion(key);
		boolean ringed = this.selectedId != null && tile.owners().stream().anyMatch(owner -> owner.id().equals(this.selectedId));
		HydrologyMapTile[] beside = new HydrologyMapTile[4];
		Integer[] seams = { -1, -1, -1, -1 };
		if (ringed) {
			// West, east, north, south: only the visible tiles are kept loaded, and at most four are.
			for (HydrologyMapTile.Key other : visible) {
				int dx = other.x() - key.x(), dz = other.z() - key.z();
				if (Math.abs(dx) + Math.abs(dz) != 1) {
					continue;
				}
				int side = dx < 0 ? 0 : dx > 0 ? 1 : dz < 0 ? 2 : 3;
				beside[side] = this.model.tile(other);
				if (beside[side] != null) {
					seams[side] = this.model.tileVersion(other);
				}
			}
		}
		List<Integer> seamVersions = ringed ? List.of(seams) : List.of();
		TileTexture current = this.textures.get(key);
		if (current != null && current.version() == version && Objects.equals(current.selection(), this.selectedId) && current.seams().equals(seamVersions)) {
			return current;
		}
		int[] argb = HydrologyMapRaster.paint(tile, this.model.river(key), this.selectedId,
			new HydrologyMapRaster.Around(beside[0], beside[1], beside[2], beside[3]));
		DynamicTexture texture = current != null ? current.texture() : new DynamicTexture(new NativeImage(HydrologyMapRaster.SIZE, HydrologyMapRaster.SIZE, false));
		NativeImage pixels = texture.getPixels();
		for (int i = 0; i < argb.length; i++) {
			pixels.setPixelRGBA(i % HydrologyMapRaster.SIZE, i / HydrologyMapRaster.SIZE, HydrologyMapRaster.abgr(argb[i]));
		}
		texture.upload();
		ResourceLocation id = current != null ? current.id()
			: Minecraft.getInstance().getTextureManager().register(RTFCommon.MOD_ID + "-hydrology-" + key.x() + "_" + key.z() + "-" + Integer.toUnsignedString(System.identityHashCode(this)), texture);
		TileTexture updated = new TileTexture(texture, id, version, this.selectedId, seamVersions);
		this.textures.put(key, updated);
		return updated;
	}

	private void releaseTexturesOutside(Set<HydrologyMapTile.Key> visible) {
		for (Iterator<Map.Entry<HydrologyMapTile.Key, TileTexture>> it = this.textures.entrySet().iterator(); it.hasNext();) {
			Map.Entry<HydrologyMapTile.Key, TileTexture> entry = it.next();
			if (!visible.contains(entry.getKey()) || this.model.tile(entry.getKey()) == null) {
				Minecraft.getInstance().getTextureManager().release(entry.getValue().id());
				it.remove();
			}
		}
	}

	/** Frees every tile picture; called when the screen goes away. */
	void releaseTextures() {
		for (TileTexture texture : this.textures.values()) {
			Minecraft.getInstance().getTextureManager().release(texture.id());
		}
		this.textures.clear();
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (!this.active || !this.visible || button != 0 || !this.isMouseOver(mouseX, mouseY)) {
			return false;
		}
		this.pressed = true;
		this.dragged = false;
		this.pressX = mouseX;
		this.pressY = mouseY;
		return true;
	}

	@Override
	public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
		if (!this.pressed || button != 0) {
			return false;
		}
		if (!this.dragged && Math.abs(mouseX - this.pressX) < DRAG_SLOP && Math.abs(mouseY - this.pressY) < DRAG_SLOP) {
			return true;
		}
		this.dragged = true;
		this.view.pan(-dragX / this.width, -dragY / this.height);
		return true;
	}

	@Override
	public boolean mouseReleased(double mouseX, double mouseY, int button) {
		if (!this.pressed || button != 0) {
			return false;
		}
		this.pressed = false;
		if (!this.dragged && this.isMouseOver(mouseX, mouseY)) {
			this.listener.picked(this.blockXAt(mouseX), this.blockZAt(mouseY));
		}
		return true;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (!this.active || !this.visible || !this.isMouseOver(mouseX, mouseY) || scrollY == 0) {
			return false;
		}
		this.view.zoom(scrollY > 0 ? 1 : -1, this.view.blockX((mouseX - this.getX()) / this.width), this.view.blockZ((mouseY - this.getY()) / this.height));
		return true;
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		if (!this.active || !this.visible || !this.isFocused()) {
			return false;
		}
		switch (keyCode) {
			case GLFW.GLFW_KEY_LEFT -> this.view.pan(-KEY_PAN, 0);
			case GLFW.GLFW_KEY_RIGHT -> this.view.pan(KEY_PAN, 0);
			case GLFW.GLFW_KEY_UP -> this.view.pan(0, -KEY_PAN);
			case GLFW.GLFW_KEY_DOWN -> this.view.pan(0, KEY_PAN);
			case GLFW.GLFW_KEY_EQUAL, GLFW.GLFW_KEY_KP_ADD, GLFW.GLFW_KEY_PAGE_UP -> this.view.zoom(1, this.view.centerX(), this.view.centerZ());
			case GLFW.GLFW_KEY_MINUS, GLFW.GLFW_KEY_KP_SUBTRACT, GLFW.GLFW_KEY_PAGE_DOWN -> this.view.zoom(-1, this.view.centerX(), this.view.centerZ());
			case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
				this.listener.picked((int) Math.floor(this.view.centerX()), (int) Math.floor(this.view.centerZ()));
				return true;
			}
			default -> {
				return false;
			}
		}
		return true;
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, this.getMessage());
		output.add(NarratedElementType.USAGE, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_TOOLTIP));
	}
}
