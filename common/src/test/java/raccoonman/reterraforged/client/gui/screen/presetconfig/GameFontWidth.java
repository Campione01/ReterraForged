package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.ToIntFunction;

import javax.imageio.ImageIO;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Text widths as the game's default font gives them, read from the game's own glyph sheets: a bitmap glyph advances by its inked
 * width scaled to eight pixels plus one, a space by four, and the CJK and full-width glyphs of the unicode sheet by nine.
 */
final class GameFontWidth implements ToIntFunction<String> {
	static final GameFontWidth INSTANCE = new GameFontWidth();
	private static final int SPACE = 4;
	private static final int UNIFONT = 9;

	private final Map<Integer, Integer> advances = new HashMap<>();

	private GameFontWidth() {
		JsonObject font = json("/assets/minecraft/font/include/default.json");
		for (JsonElement element : font.getAsJsonArray("providers")) {
			JsonObject provider = element.getAsJsonObject();
			if (!provider.get("type").getAsString().equals("bitmap")) continue;
			String file = provider.get("file").getAsString();
			if (!file.endsWith("font/ascii.png") && !file.endsWith("font/nonlatin_european.png")) continue;
			int height = provider.has("height") ? provider.get("height").getAsInt() : 8;
			this.sheet("/assets/minecraft/textures/" + file.substring(file.indexOf(':') + 1), provider, height);
		}
		this.advances.put((int) ' ', SPACE);
	}

	private void sheet(String path, JsonObject provider, int height) {
		BufferedImage image;
		try (InputStream in = GameFontWidth.class.getResourceAsStream(path)) {
			if (in == null) throw new IllegalStateException("missing " + path);
			image = ImageIO.read(in);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		var rows = provider.getAsJsonArray("chars");
		int cellHeight = image.getHeight() / rows.size();
		for (int row = 0; row < rows.size(); row++) {
			int[] codePoints = rows.get(row).getAsString().codePoints().toArray();
			int cellWidth = image.getWidth() / codePoints.length;
			for (int column = 0; column < codePoints.length; column++) {
				int inked = 0;
				for (int x = cellWidth - 1; x >= 0 && inked == 0; x--) {
					for (int y = 0; y < cellHeight; y++) {
						if ((image.getRGB(column * cellWidth + x, row * cellHeight + y) >>> 24) != 0) {
							inked = x + 1;
							break;
						}
					}
				}
				this.advances.putIfAbsent(codePoints[column], (int) (0.5F + inked * ((float) height / cellHeight)) + 1);
			}
		}
	}

	@Override
	public int applyAsInt(String text) {
		return text.codePoints().map(c -> this.advances.getOrDefault(c, UNIFONT)).sum();
	}

	private static JsonObject json(String path) {
		try (InputStream in = GameFontWidth.class.getResourceAsStream(path)) {
			if (in == null) throw new IllegalStateException("missing " + path);
			return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
