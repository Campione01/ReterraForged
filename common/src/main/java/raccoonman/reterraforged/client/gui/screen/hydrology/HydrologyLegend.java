package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/** The map's key: each landmass state, then the ground without one, and rivers, flowing left to right in as few rows as fit. */
final class HydrologyLegend {
	static final int SWATCH = 7;
	// Space between a swatch and its label, and after the label before the next item.
	static final int LABEL_GAP = 3;
	static final int ITEM_GAP = 9;

	enum Item { STATE, LAND, SEA, UNKNOWN, RIVER }

	record Entry(Item item, HydrologySnapshot.State state, Component label) {
	}

	private HydrologyLegend() {
	}

	static List<Entry> entries() {
		List<Entry> entries = new ArrayList<>();
		for (HydrologySnapshot.State state : HydrologySnapshot.State.values()) {
			entries.add(new Entry(Item.STATE, state, HydrologyText.state(state)));
		}
		entries.add(new Entry(Item.LAND, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_LAND)));
		entries.add(new Entry(Item.SEA, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_SEA)));
		entries.add(new Entry(Item.UNKNOWN, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_UNKNOWN)));
		entries.add(new Entry(Item.RIVER, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_RIVER)));
		return entries;
	}

	/** Where each item starts, as {x, row}, when the items flow into a width. */
	static List<int[]> flow(List<Entry> entries, ToIntFunction<Component> width, int areaWidth) {
		List<int[]> places = new ArrayList<>();
		int x = 0;
		int row = 0;
		for (Entry entry : entries) {
			int itemWidth = SWATCH + LABEL_GAP + width.applyAsInt(entry.label());
			if (x > 0 && x + itemWidth > areaWidth) {
				x = 0;
				row++;
			}
			places.add(new int[] { x, row });
			x += itemWidth + ITEM_GAP;
		}
		return places;
	}

	static int rows(Font font, int areaWidth) {
		List<int[]> places = flow(entries(), font::width, areaWidth);
		return places.isEmpty() ? 0 : places.getLast()[1] + 1;
	}

	/** The legend on the map's chassis, whose solid floor is its ground, its labels without shadow. */
	static void render(GuiGraphics graphics, Font font, HydrologyLayout.Rect area) {
		List<Entry> entries = entries();
		List<int[]> places = flow(entries, font::width, area.width());
		for (int i = 0; i < entries.size(); i++) {
			int x = area.x() + places.get(i)[0];
			int y = area.y() + places.get(i)[1] * HydrologyLayout.LINE;
			swatch(graphics, x, y + 1, entries.get(i));
			graphics.drawString(font, HydrologyRows.fit(font, entries.get(i).label(), area.right() - x - SWATCH - LABEL_GAP), x + SWATCH + LABEL_GAP, y,
				HydrologyPalette.TEXT_DIM, false);
		}
	}

	/** The colour of a swatch texel, drawn with the same rules as the map. */
	static int texel(Entry entry, int dx, int dz) {
		return switch (entry.item()) {
			case STATE -> HydrologyMapRaster.stateTexel(entry.state(), dx, dz);
			case LAND -> HydrologyPalette.LAND_UNKNOWN_OWNER;
			case SEA -> HydrologyPalette.SEA;
			case UNKNOWN -> dx % 2 == 0 && dz % 2 == 0 ? HydrologyPalette.UNKNOWN_DOT : HydrologyPalette.UNKNOWN;
			case RIVER -> dz >= 2 && dz <= 4 ? HydrologyPalette.river(HydrologyRiverTile.RiverKind.ACTIVE) : HydrologyPalette.SEA;
		};
	}

	private static void swatch(GuiGraphics graphics, int x, int y, Entry entry) {
		for (int dz = 0; dz < SWATCH; dz++) {
			for (int dx = 0; dx < SWATCH; dx++) {
				graphics.fill(x + dx, y + dz, x + dx + 1, y + dz + 1, texel(entry, dx, dz));
			}
		}
		graphics.renderOutline(x - 1, y - 1, SWATCH + 2, SWATCH + 2, FluvialUiPalette.EDGE_OUTER);
	}
}
