package raccoonman.reterraforged.client.gui.fluvialui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

import net.minecraft.resources.ResourceLocation;

/** A canvas that records what the panels draw, measuring text as the game font does: nine pixels for CJK, at most six otherwise. */
public final class RecordingCanvas implements FluvialCanvas {
	public static final ToIntFunction<String> GAME_WIDTH = text -> text.codePoints().map(c -> c >= 0x2E80 ? 9 : 6).sum();
	public static final int GLYPH = 9;

	public final List<Op> ops = new ArrayList<>();

	public record Op(String kind, int x, int y, int width, int height, int color, String text, float scale, ResourceLocation sprite, int u, int v) {
		public int right() {
			return this.x + this.width;
		}

		public int bottom() {
			return this.y + this.height;
		}
	}

	@Override
	public void fill(int x0, int y0, int x1, int y1, int color) {
		this.ops.add(new Op("fill", x0, y0, x1 - x0, y1 - y0, color, null, 1.0F, null, 0, 0));
	}

	@Override
	public void sprite(ResourceLocation sprite, int x, int y, int width, int height) {
		this.ops.add(new Op("sprite", x, y, width, height, 0, null, 1.0F, sprite, 0, 0));
	}

	@Override
	public void spriteRegion(ResourceLocation sprite, int textureWidth, int textureHeight, int u, int v, int x, int y, int width, int height) {
		this.ops.add(new Op("region", x, y, width, height, 0, null, 1.0F, sprite, u, v));
	}

	@Override
	public int width(String text) {
		return GAME_WIDTH.applyAsInt(text);
	}

	@Override
	public int text(String text, int x, int y, int color) {
		int width = this.width(text);
		this.ops.add(new Op("text", x, y, width, GLYPH, color, text, 1.0F, null, 0, 0));
		return width;
	}

	@Override
	public void scaledText(String text, int x, int y, float scale, int dx, int dy, int color) {
		this.ops.add(new Op("scaled", x, y, (int) Math.ceil(this.width(text) * scale), (int) Math.ceil(GLYPH * scale), color, text, scale, null, dx, dy));
	}

	public List<Op> of(String kind) {
		return this.ops.stream().filter(op -> op.kind.equals(kind)).toList();
	}

	public List<String> texts() {
		return this.ops.stream().filter(op -> op.text != null).map(Op::text).toList();
	}
}
