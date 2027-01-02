package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

/** The text below the preview: how much land it shows and where the spawn is, and what lies under the mouse. */
final class PreviewInfo {
	private static final int VIEW_COLOR = 0xA0A0A0;
	private static final int PLACE_COLOR = 0xFFFFFF;
	private static final int NOTICE_COLOR = 0xF7D26A;
	private static final String BETWEEN = " \u00B7 ";
	private static final int GAP = 6;
	private static final int GLYPH = 8;
	/** The game puts a tooltip's text this much above the place it is asked for; this one begins 4 below the pointer. */
	private static final int BELOW_POINTER = 12 + 4;

	private PreviewInfo() {
	}

	/** @param span how many blocks the preview shows from one side to the other; 0 before the first picture */
	static String area(int span) {
		return span == 0 ? "" : name(RTFTranslationKeys.GUI_LABEL_PREVIEW_AREA) + " " + size(span);
	}

	private static String size(int span) {
		return span + "\u00D7" + span;
	}

	/** As much of the area as this room has a place for: with its name, without it, or nothing. */
	static String area(int span, int room, ToIntFunction<String> width) {
		String whole = area(span);
		if (whole.isEmpty() || width.applyAsInt(whole) <= room) return whole;
		String size = size(span);
		return width.applyAsInt(size) <= room ? size : "";
	}

	/** The area and the spawn in one line of this width; the spawn is whole. */
	static String atRest(int span, String spawn, int room, ToIntFunction<String> width) {
		return joined(area(span, room - width.applyAsInt(BETWEEN + spawn), width), spawn);
	}

	static String spawn(WorldSettings.Properties properties) {
		return Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_SPAWN).getString() + spawnPlace(properties);
	}

	/** The chosen block, or the spawn type by the name its button shows. */
	static String spawnPlace(WorldSettings.Properties properties) {
		return properties.spawnType == SpawnType.USER_SELECTED ? "(" + properties.spawnX + ", " + properties.spawnZ + ")"
			: Component.translatable(RTFTranslationKeys.enumValue(properties.spawnType)).getString();
	}

	/**
	 * What lies under the mouse, in one line that is never cut.
	 *
	 * @param beside the names the line has no room for, to stand beside the pointer
	 */
	record PlaceLine(String text, List<String> beside) {
	}

	/**
	 * The value has its name in front of it, unless it is the name of a biome. Without room for all, the terrain goes first, which a view of its
	 * own shows, then the biome with its mod goes beside the pointer. The coordinates always stay. The atlas begins with the biome and has the
	 * height too.
	 */
	static PlaceLine place(RenderMode view, PreviewCanvas.Place place, int room, ToIntFunction<String> width) {
		String at = "(" + place.worldX() + ", " + place.worldZ() + ")";
		String value = value(view, place);
		boolean mods = view == RenderMode.BIOME_MOD;
		if (view == RenderMode.ATLAS) {
			String height = name(RTFTranslationKeys.GUI_LABEL_PREVIEW_HEIGHT) + " " + place.height();
			for (String line : List.of(joined(value, place.terrain(), height, at), joined(value, height, at))) {
				if (width.applyAsInt(line) <= room) return new PlaceLine(line, List.of());
			}
		}
		String whole = mods ? joined(value, place.mod(), at) : joined(place.terrain(), value, at);
		if (width.applyAsInt(whole) <= room) return new PlaceLine(whole, List.of());
		String shorter = joined(value.isEmpty() && !mods ? place.terrain() : value, at);
		boolean fits = width.applyAsInt(shorter) <= room;
		List<String> beside = fits && !mods ? List.of() : Stream.of(mods ? value : place.terrain(), mods ? place.mod() : value).filter(name -> !name.isEmpty()).distinct().toList();
		return new PlaceLine(fits ? shorter : at, beside);
	}

	private static String value(RenderMode view, PreviewCanvas.Place place) {
		String label = PreviewValueLine.key(view);
		// A zone of the sea has the name of its terrain, which is there already.
		if (view == RenderMode.TRANSITION_POINTS && place.value().equals(place.terrain())) return "";
		return place.value().isEmpty() || label.equals(RTFTranslationKeys.GUI_LABEL_PREVIEW_BIOME) ? place.value() : name(label) + " " + place.value();
	}

	// A river is the name of the terrain and of the biome.
	private static String joined(String... parts) {
		return String.join(BETWEEN, List.of(parts).stream().filter(part -> !part.isEmpty()).distinct().toList());
	}

	/** A label of a legend without the colon and the blank after it. */
	private static String name(String key) {
		String label = Component.translatable(key).getString().stripTrailing();
		return label.endsWith(":") || label.endsWith("\uFF1A") ? label.substring(0, label.length() - 1) : label;
	}

	/**
	 * Draws the text where {@link EditorLayout} has room for it. With one line, the notice takes that of the view, and the place under the
	 * mouse either's.
	 *
	 * @param notice what the settings need, while there is something
	 * @param place null while the mouse is not on the land
	 */
	static void draw(GuiGraphics graphics, Font font, Screen screen, EditorLayout layout, RenderMode view, int span, WorldSettings.Properties properties,
		@Nullable Component notice, @Nullable PreviewCanvas.Place place) {
		int left = layout.sideX(), width = layout.sideWidth(), y = layout.infoY();
		String spawn = spawn(properties);
		PlaceLine under = place == null ? null : place(view, place, width, font::width);
		String second = under != null ? under.text() : notice == null ? null : notice.getString();
		int secondColor = under != null ? PLACE_COLOR : NOTICE_COLOR;
		if (layout.infoLines() == 1) {
			String line = second != null ? second : atRest(span, spawn, width, font::width);
			graphics.drawString(font, line, left + (width - font.width(line)) / 2, y, second != null ? secondColor : VIEW_COLOR);
		} else {
			graphics.drawString(font, area(span, width - font.width(spawn) - GAP, font::width), left, y, VIEW_COLOR);
			graphics.drawString(font, spawn, left + width - font.width(spawn), y, VIEW_COLOR);
			if (second != null) graphics.drawString(font, second, left, y + layout.infoStep(), secondColor);
		}
		if (under != null && !under.beside().isEmpty()) showNames(screen, under.beside());
	}

	/** The area of the flat preview of a pair. */
	static String flatArea(int span) {
		return span == 0 ? "" : Component.translatable(RTFTranslationKeys.GUI_PREVIEW_AREA_2D, String.valueOf(span), String.valueOf(span)).getString();
	}

	/** That of the 3D one. {@code quarters}: how far it is turned, see {@link TurnButton#direction}. */
	static String solidArea(int span, int quarters) {
		return span == 0 ? "" : Component.translatable(RTFTranslationKeys.GUI_PREVIEW_AREA_3D, String.valueOf(span), String.valueOf(span), TurnButton.direction(quarters)).getString();
	}

	/** The spawn beside the seed of a pair: with its name, without it, or cut where even that has no room. */
	static String spawnBeside(WorldSettings.Properties properties, int room, ToIntFunction<String> width) {
		String whole = spawn(properties);
		return width.applyAsInt(whole) <= room ? whole : FluvialText.fit(width, spawnPlace(properties), room);
	}

	/**
	 * The text around two previews: the area below each, the spawn on the right of the row of the seed, and one line for both below.
	 *
	 * @param view that of the preview under the mouse
	 * @param spawnRoom what the row of the seed has left beside the seed and Fit Island
	 * @param notice what the settings need, while there is something
	 * @param place null while the mouse is not on the land
	 */
	static void drawPair(GuiGraphics graphics, Font font, Screen screen, EditorLayout layout, RenderMode view, int flatSpan, int solidSpan, int quarters,
		WorldSettings.Properties properties, int spawnRoom, @Nullable Component notice, @Nullable PreviewCanvas.Place place) {
		int left = layout.sideX(), width = layout.sideWidth(), y = layout.infoY();
		graphics.drawString(font, flatArea(flatSpan), left, y, VIEW_COLOR);
		graphics.drawString(font, solidArea(solidSpan, quarters), layout.pair().solidX(), y, VIEW_COLOR);
		String spawn = spawnBeside(properties, spawnRoom, font::width);
		graphics.drawString(font, spawn, left + width - font.width(spawn), layout.seedY() + (EditorLayout.CONTROL_HEIGHT - GLYPH) / 2, VIEW_COLOR);
		PlaceLine under = place == null ? null : place(view, place, width, font::width);
		if (under != null) graphics.drawString(font, under.text(), left, y + layout.infoStep(), PLACE_COLOR);
		else if (notice != null) graphics.drawString(font, notice, left, y + layout.infoStep(), NOTICE_COLOR);
		if (under != null && !under.beside().isEmpty()) showNames(screen, under.beside());
	}

	/** In full, beside the pointer and over everything else; the second one is grey. */
	private static void showNames(Screen screen, List<String> names) {
		List<FormattedCharSequence> lines = new ArrayList<>();
		for (String name : names) {
			lines.add((lines.isEmpty() ? Component.literal(name) : Component.literal(name).withStyle(ChatFormatting.GRAY)).getVisualOrderText());
		}
		screen.setTooltipForNextRenderPass(lines, (screenWidth, screenHeight, mouseX, mouseY, width, height) ->
			DefaultTooltipPositioner.INSTANCE.positionTooltip(screenWidth, screenHeight, mouseX, mouseY + BELOW_POINTER, width, height), false);
	}
}
