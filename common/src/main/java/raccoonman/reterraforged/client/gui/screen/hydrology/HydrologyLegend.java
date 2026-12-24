package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/**
 * The map's key. It shows the six things almost every map holds, and the rarer states only while the server counts them, the map
 * shows them or the selected landmass is in one, so it stays at two rows; its tooltip lists all thirteen with what the textures
 * mean. A narrow screen gives it one row of swatches, and the stacked map tab two columns beside the map.
 */
final class HydrologyLegend {
	static final int SWATCH = 7;
	// Space between a swatch and its label, and after the label before the next item.
	static final int LABEL_GAP = 3;
	static final int ITEM_GAP = 8;
	/** Between the swatches of the one-row legend. */
	static final int SWATCH_GAP = 4;
	/** A legend row: nine pixels of text and two between rows. */
	static final int ROW = 11;
	/** The labelled legend's inner margin, sideways. */
	static final int PADDING = 6;
	/** The width of a column of the stacked legend, and the gap between two. */
	static final int COLUMN = 96;
	static final int COLUMN_GAP = 4;

	enum Item { STATE, LAND, SEA, UNKNOWN, RIVER }

	record Entry(Item item, @Nullable HydrologySnapshot.State state, Component label) {
		/** A rarer entry, shown only while it is on the map or the server counts it. */
		boolean optional() {
			return switch (this.item) {
				case STATE -> switch (this.state) {
					case COMPUTING, QUEUED, DAMAGED, TEMPORARILY_UNAVAILABLE, RTF_RIVERS -> true;
					default -> false;
				};
				case LAND, UNKNOWN -> true;
				case SEA, RIVER -> false;
			};
		}
	}

	private HydrologyLegend() {
	}

	/** All thirteen entries, in the order they show. */
	static List<Entry> entries() {
		List<Entry> entries = new ArrayList<>();
		for (HydrologySnapshot.State state : List.of(HydrologySnapshot.State.READY, HydrologySnapshot.State.QUICK_HYDROLOGY, HydrologySnapshot.State.COMPUTING,
			HydrologySnapshot.State.QUEUED, HydrologySnapshot.State.UNCOMPUTED, HydrologySnapshot.State.REFUSED, HydrologySnapshot.State.RTF_RIVERS,
			HydrologySnapshot.State.DAMAGED,
			HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE)) {
			entries.add(new Entry(Item.STATE, state, HydrologyText.state(state)));
		}
		entries.add(new Entry(Item.LAND, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_LAND)));
		entries.add(new Entry(Item.SEA, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_SEA)));
		entries.add(new Entry(Item.RIVER, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_RIVER)));
		entries.add(new Entry(Item.UNKNOWN, null, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_UNKNOWN)));
		return entries;
	}

	/** What the map and the server's counts hold now: the rarer entries to show. */
	record Presence(Set<HydrologySnapshot.State> states, boolean land, boolean unknown) {
		static final Presence NONE = new Presence(Set.of(), false, false);

		boolean shows(Entry entry) {
			if (!entry.optional()) return true;
			return switch (entry.item()) {
				case STATE -> this.states.contains(entry.state());
				case LAND -> this.land;
				case UNKNOWN -> this.unknown;
				case SEA, RIVER -> true;
			};
		}

		/**
		 * @param tiles the tiles in view that have arrived
		 * @param missingTiles whether a tile in view has not arrived, which the map shows as unexplored
		 */
		static Presence of(@Nullable HydrologySnapshot.Activity activity, List<HydrologyMapTile> tiles, boolean missingTiles) {
			return of(tiles, missingTiles).withCounts(activity);
		}

		/** What the tiles in view hold, before the server's counts are added. */
		static Presence of(List<HydrologyMapTile> tiles, boolean missingTiles) {
			Set<HydrologySnapshot.State> states = EnumSet.noneOf(HydrologySnapshot.State.class);
			boolean land = false, unknown = missingTiles;
			for (HydrologyMapTile tile : tiles) {
				for (HydrologyMapTile.Owner owner : tile.owners()) {
					states.add(owner.state());
				}
				for (byte sample : tile.samples()) {
					land |= sample == HydrologyMapTile.LAND_UNKNOWN_OWNER;
					unknown |= sample == HydrologyMapTile.UNKNOWN;
				}
			}
			return new Presence(states, land, unknown);
		}

		/**
		 * Adds the states the server counts landmasses in, though none may be in view. Not the islets: most are smaller than one map
		 * sample and never show on the map, so their entry comes only from tiles that hold one, or from the selection.
		 */
		Presence withCounts(@Nullable HydrologySnapshot.Activity activity) {
			if (activity == null || activity.running() == 0 && activity.queued() == 0 && activity.damaged() == 0) {
				return this;
			}
			Set<HydrologySnapshot.State> states = EnumSet.noneOf(HydrologySnapshot.State.class);
			states.addAll(this.states);
			if (activity.running() > 0) states.add(HydrologySnapshot.State.COMPUTING);
			if (activity.queued() > 0) states.add(HydrologySnapshot.State.QUEUED);
			if (activity.damaged() > 0) states.add(HydrologySnapshot.State.DAMAGED);
			return new Presence(states, this.land, this.unknown);
		}

		/** Adds the selected landmass's state: the map marks the selection even where none of its samples are in view. */
		Presence withSelected(@Nullable HydrologySnapshot.State selected) {
			if (selected == null || this.states.contains(selected)) {
				return this;
			}
			Set<HydrologySnapshot.State> states = EnumSet.of(selected);
			states.addAll(this.states);
			return new Presence(states, this.land, this.unknown);
		}
	}

	/** The entries to show, the six usual ones and whichever rarer ones are present. */
	static List<Entry> shown(Predicate<Entry> present) {
		return entries().stream().filter(entry -> !entry.optional() || present.test(entry)).toList();
	}

	/** Where each item starts, as {x, row}, when the items flow into a width. */
	static List<int[]> flow(List<Entry> entries, ToIntFunction<Component> width, int areaWidth) {
		List<int[]> places = new ArrayList<>();
		int x = 0;
		int row = 0;
		for (Entry entry : entries) {
			int itemWidth = itemWidth(entry, width);
			if (x > 0 && x + itemWidth > areaWidth) {
				x = 0;
				row++;
			}
			places.add(new int[] { x, row });
			x += itemWidth + ITEM_GAP;
		}
		return places;
	}

	private static int itemWidth(Entry entry, ToIntFunction<Component> width) {
		return SWATCH + LABEL_GAP + width.applyAsInt(entry.label());
	}

	/** The rows a flow takes, with the caption at the end of its last row, or on a row of its own when the last is full. */
	static int rows(List<Entry> entries, ToIntFunction<Component> width, int areaWidth) {
		if (entries.isEmpty()) return 1;
		List<int[]> places = flow(entries, width, areaWidth);
		int[] last = places.getLast();
		int end = last[0] + itemWidth(entries.getLast(), width);
		return last[1] + 1 + (end + ITEM_GAP + width.applyAsInt(caption()) > areaWidth ? 1 : 0);
	}

	/** The entries a labelled legend shows in an area, dropping rarer ones from the end until they fit; empty if not even the usual six fit. */
	static List<Entry> fitting(Predicate<Entry> present, ToIntFunction<Component> width, HydrologyLayout.Rect area) {
		int rows = Math.max(0, (area.height() - 8 + 2) / ROW);
		List<Entry> entries = new ArrayList<>(shown(present));
		int inner = area.width() - 2 * PADDING;
		while (rows(entries, width, inner) > rows) {
			int optional = -1;
			for (int i = entries.size() - 1; i >= 0 && optional < 0; i--) {
				if (entries.get(i).optional()) optional = i;
			}
			if (optional < 0) return List.of();
			entries.remove(optional);
		}
		return entries;
	}

	static Component caption() {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TITLE).append(" ?");
	}

	/** The legend under the map: on its own glass panel, labelled when that fits, else as one row of swatches. */
	static void render(GuiGraphics graphics, Font font, HydrologyLayout.Rect area, Predicate<Entry> present) {
		graphics.fill(area.x() + 1, area.y() + 1, area.right() - 1, area.bottom() - 1, HydrologyPalette.PANEL);
		graphics.renderOutline(area.x(), area.y(), area.width(), area.height(), HydrologyPalette.EDGE);
		List<Entry> entries = fitting(present, font::width, area);
		if (entries.isEmpty()) {
			renderSwatches(graphics, font, area, shown(present));
			return;
		}
		int inner = area.width() - 2 * PADDING;
		int rows = rows(entries, font::width, inner);
		int top = area.y() + (area.height() - rows * ROW + 2) / 2;
		List<int[]> places = flow(entries, font::width, inner);
		for (int i = 0; i < entries.size(); i++) {
			int x = area.x() + PADDING + places.get(i)[0];
			int y = top + places.get(i)[1] * ROW;
			item(graphics, font, x, y, area.right() - PADDING, entries.get(i));
		}
		Component caption = caption();
		graphics.drawString(font, caption, area.right() - PADDING - font.width(caption), top + (rows - 1) * ROW, HydrologyPalette.TEXT_FAINT, false);
	}

	// One row: the title, the swatches, and a question mark at the end that says the tooltip holds the names.
	private static void renderSwatches(GuiGraphics graphics, Font font, HydrologyLayout.Rect area, List<Entry> entries) {
		int y = area.y() + (area.height() - 9) / 2 + 1;
		Component title = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TITLE);
		int x = area.x() + 5;
		graphics.drawString(font, title, x, y, HydrologyPalette.TEXT_DIM, false);
		int mark = area.right() - 5 - font.width("?");
		graphics.drawString(font, "?", mark, y, HydrologyPalette.TEXT_FAINT, false);
		x += font.width(title) + 6;
		for (Entry entry : entries) {
			if (x + SWATCH + 1 > mark - 4) break;
			swatch(graphics, x + 1, y, entry);
			x += SWATCH + 2 + SWATCH_GAP;
		}
	}

	/** The stacked map tab's legend: the shown entries in two columns beside the map, or one when the space is narrow. */
	static void renderColumns(GuiGraphics graphics, Font font, HydrologyLayout.Rect area, Predicate<Entry> present) {
		int columns = area.width() >= 2 * COLUMN + COLUMN_GAP - 16 ? 2 : 1;
		int columnWidth = columns == 2 ? (area.width() - COLUMN_GAP) / 2 : area.width();
		int rows = Math.max(1, area.height() / ROW);
		List<Entry> entries = new ArrayList<>(shown(present));
		while (entries.size() > rows * columns) {
			int optional = -1;
			for (int i = entries.size() - 1; i >= 0 && optional < 0; i--) {
				if (entries.get(i).optional()) optional = i;
			}
			if (optional < 0) break;
			entries.remove(optional);
		}
		// Row by row, left to right, in the order the wide legend reads.
		for (int i = 0; i < entries.size() && i / columns < rows; i++) {
			int x = area.x() + i % columns * (columnWidth + COLUMN_GAP);
			item(graphics, font, x + 1, area.y() + 2 + i / columns * ROW, x + columnWidth, entries.get(i));
		}
	}

	private static void item(GuiGraphics graphics, Font font, int x, int y, int right, Entry entry) {
		swatch(graphics, x, y + 1, entry);
		graphics.drawString(font, HydrologyRows.fit(font, entry.label(), right - x - SWATCH - LABEL_GAP), x + SWATCH + LABEL_GAP, y, HydrologyPalette.TEXT_DIM, false);
	}

	/** The tooltip over any legend: its title and all thirteen entries, the textured ones with what their texture means. */
	static List<FormattedCharSequence> tooltip() {
		List<FormattedCharSequence> lines = new ArrayList<>();
		lines.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TITLE).withStyle(style -> style.withColor(HydrologyPalette.TITLE)).getVisualOrderText());
		for (Entry entry : entries()) {
			Component text = explanation(entry);
			lines.add(FormattedCharSequence.composite(FormattedCharSequence.forward("■ ", Style.EMPTY.withColor(swatchColor(entry))),
				text.copy().withStyle(style -> style.withColor(HydrologyPalette.TEXT)).getVisualOrderText()));
		}
		return lines;
	}

	/** An entry's tooltip line: the five that need it say what they mean, the others their name. */
	static Component explanation(Entry entry) {
		if (entry.item() == Item.UNKNOWN) return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_UNKNOWN);
		if (entry.item() != Item.STATE) return entry.label();
		return switch (entry.state()) {
			case REFUSED -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_REFUSED);
			case QUICK_HYDROLOGY -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_QUICK);
			case RTF_RIVERS -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_RTF_RIVERS);
			case UNCOMPUTED -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_UNCOMPUTED);
			default -> entry.label();
		};
	}

	// The mark before a tooltip line: the map's hue, lifted where the map's own is too dark to read on the tooltip's near-black.
	private static int swatchColor(Entry entry) {
		return switch (entry.item()) {
			case STATE -> HydrologyPalette.state(entry.state());
			case LAND -> HydrologyPalette.LAND_UNKNOWN_OWNER;
			case SEA -> 0xFF3A5A80;
			case UNKNOWN -> 0xFF4A505A;
			case RIVER -> HydrologyPalette.river(HydrologyRiverTile.RiverKind.ACTIVE);
		};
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

	/** A state's swatch, as the map's mark of the selection shows it. */
	static void swatch(GuiGraphics graphics, int x, int y, HydrologySnapshot.State state) {
		swatch(graphics, x, y, new Entry(Item.STATE, state, Component.empty()));
	}

	private static void swatch(GuiGraphics graphics, int x, int y, Entry entry) {
		for (int dz = 0; dz < SWATCH; dz++) {
			for (int dx = 0; dx < SWATCH; dx++) {
				graphics.fill(x + dx, y + dz, x + dx + 1, y + dz + 1, texel(entry, dx, dz));
			}
		}
		graphics.renderOutline(x - 1, y - 1, SWATCH + 2, SWATCH + 2, HydrologyPalette.EDGE);
	}
}
