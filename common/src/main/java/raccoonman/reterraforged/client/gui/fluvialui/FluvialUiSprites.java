package raccoonman.reterraforged.client.gui.fluvialui;

import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

/** The three GUI sprites of the hydrology panels, under textures/gui/sprites/fluvial. */
public final class FluvialUiSprites {
	/** 16 x 16, nine-sliced: ink edge, bevel and brass corner marks around a clear centre. */
	public static final ResourceLocation PANEL_FRAME = sprite("fluvial_panel_frame");
	/** 16 x 8 water bands, tiled across the progress channel. */
	public static final ResourceLocation WATER_FILL = sprite("bar_water_fill");
	/** 64 x 16 sheet of 8 x 8 state icons: the tones' in cells 0 to 8, then icons a screen draws by cell. */
	public static final ResourceLocation STATUS_ICONS = sprite("status_icons");
	public static final int WATER_WIDTH = 16;
	public static final int WATER_HEIGHT = 8;
	public static final int ICONS_WIDTH = 64;
	public static final int ICONS_HEIGHT = 16;
	public static final int ICON = 8;
	/** A neutral wave: land that keeps RTF's own rivers, as the hydrology screen marks an islet too small for its own river system. */
	public static final int RTF_RIVERS_ICON = 9;
	/** How long each of the computing icon's two frames shows. */
	public static final long ICON_FRAME_MILLIS = 400L;

	private FluvialUiSprites() {
	}

	private static ResourceLocation sprite(String name) {
		return ResourceLocation.fromNamespaceAndPath(RTFCommon.MOD_ID, "fluvial/" + name);
	}

	/** The icon's cell at this time: computing alternates two frames, the others have one. */
	public static int iconSlot(StatusTone tone, long nowMillis) {
		return tone == StatusTone.COMPUTING ? tone.iconSlot + (int) Math.floorMod(nowMillis / ICON_FRAME_MILLIS, 2L) : tone.iconSlot;
	}

	public static void drawIcon(FluvialCanvas canvas, StatusTone tone, int x, int y, long nowMillis) {
		drawIcon(canvas, iconSlot(tone, nowMillis), x, y);
	}

	/** Draws the icon in one cell of the sheet. */
	public static void drawIcon(FluvialCanvas canvas, int slot, int x, int y) {
		canvas.spriteRegion(STATUS_ICONS, ICONS_WIDTH, ICONS_HEIGHT, slot % 8 * ICON, slot / 8 * ICON, x, y, ICON, ICON);
	}
}
