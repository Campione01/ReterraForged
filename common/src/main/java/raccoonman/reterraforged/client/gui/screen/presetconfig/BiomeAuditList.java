package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAuditView.Line;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAuditView.Mod;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Row;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Status;
import raccoonman.reterraforged.client.gui.widget.WidgetList;

/** The mods and their biomes in the biome check. There can be thousands of rows, so only those of open mods exist and their places are reckoned once. */
final class BiomeAuditList extends WidgetList<AbstractWidget> {
	private static final int NAME = 0xFFFFFF;
	private static final int QUIET = 0xA5A5A5;
	private static final int DISTANCE = 0x9B9B9B;
	private static final int PROBLEM = 0xE0C474;
	private static final int MOD_GROUND = 0x5F000000;
	private static final int HOVERED = 0x18FFFFFF;
	private static final int TEXT_Y = 6;
	private static final int REASON_Y = 18;
	private static final int FROM_RIGHT = 7;
	private static final int GAP = 10;

	private final BiomeAuditView view;
	private final BiomeAuditLayout layout;
	private final Font font;
	private final Runnable changed;
	private final Consumer<BlockPos> locate;
	private List<Line> lines = List.of();
	/** Where each row begins below the first one, and at the end where the last one ends. */
	private int[] tops = { 0 };

	/**
	 * @param changed called after a mod has been opened or closed
	 * @param locate given the block the player wants to see on the map
	 */
	BiomeAuditList(Minecraft minecraft, BiomeAuditLayout layout, BiomeAuditView view, Runnable changed, Consumer<BlockPos> locate) {
		super(minecraft, layout.list().width(), layout.listHeight(), layout.listY(), layout.rowPitch());
		this.view = view;
		this.layout = layout;
		this.font = minecraft.font;
		this.changed = changed;
		this.locate = locate;
		this.setX(layout.list().x());
		this.setRows(layout.rowWidth(), SCROLLBAR_WIDTH);
	}

	/** Rows that are there already stay the same, as they may have the focus. */
	void show(List<Line> lines) {
		this.tops = new int[lines.size() + 1];
		for (int i = 0; i < lines.size(); i++) {
			Line line = lines.get(i);
			this.tops[i + 1] = this.tops[i] + (line.heading() ? this.layout.rowPitch() : this.heightOf(this.view.row(line.biome()).status()));
		}
		if (lines.equals(this.lines)) return;
		Map<Line, Entry<AbstractWidget>> made = new HashMap<>();
		for (int i = 0; i < this.lines.size(); i++) made.put(this.lines.get(i), this.children().get(i));
		List<Entry<AbstractWidget>> rows = new ArrayList<>(lines.size());
		for (Line line : lines) {
			var row = made.get(line);
			rows.add(row != null ? row : line.heading() ? new ModRow(line.mod()) : new BiomeRow(line.biome()));
		}
		this.lines = lines;
		double scroll = this.getScrollAmount();
		this.replaceEntries(rows);
		this.setScrollAmount(scroll);
	}

	private int heightOf(Status status) {
		return status == Status.EXCLUDED ? this.layout.reasonPitch() : this.layout.rowPitch();
	}

	@Override
	protected int heightOfRowsBefore(int index) {
		return this.tops[index];
	}

	@Override
	public int getRowLeft() {
		return this.getX() + this.layout.rowInset();
	}

	static Component status(Status status) {
		return Component.translatable(switch (status) {
			case FOUND -> RTFTranslationKeys.GUI_AUDIT_RESULT_FOUND;
			case UNSEEN -> RTFTranslationKeys.GUI_AUDIT_RESULT_NOT_FOUND_YET;
			case TIMED_OUT -> RTFTranslationKeys.GUI_AUDIT_RESULT_TIMED_OUT;
			case OTHER_DIMENSION -> RTFTranslationKeys.GUI_AUDIT_RESULT_OTHER_DIMENSION;
			case UNKNOWN -> RTFTranslationKeys.GUI_AUDIT_RESULT_EXTERNAL_SOURCE;
			case EXCLUDED -> RTFTranslationKeys.GUI_AUDIT_RESULT_NEVER_APPEARS;
		});
	}

	private static int color(Status status) {
		return switch (status) {
			case FOUND -> 0x98D488;
			case UNSEEN -> 0xC8C8C8;
			case TIMED_OUT -> PROBLEM;
			case OTHER_DIMENSION -> 0x8E98A4;
			case UNKNOWN -> 0xB8A88C;
			case EXCLUDED -> 0xE07A68;
		};
	}

	/** With commas, as the page has all its numbers. */
	static String number(long value) {
		return String.format(Locale.ROOT, "%,d", value);
	}

	/** Every reason the check can prove says the same: no source of the Overworld has the biome. */
	static Component reason() {
		return Component.translatable(RTFTranslationKeys.GUI_AUDIT_REASON_PREFIX, Component.translatable(RTFTranslationKeys.GUI_AUDIT_REASON_NO_SOURCE));
	}

	static Component summary(Mod mod) {
		String found = number(mod.found()), all = number(mod.size());
		return mod.issues() == 0 ? Component.translatable(RTFTranslationKeys.GUI_AUDIT_MOD_SUMMARY, found, all)
			: Component.translatable(RTFTranslationKeys.GUI_AUDIT_MOD_SUMMARY_ISSUES, found, all, number(mod.issues()));
	}

	private final class ModRow extends Entry<AbstractWidget> {
		private ModRow(Mod mod) {
			super(new ModArea(mod));
		}

		@Override
		public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
			this.getWidget().setRectangle(width, BiomeAuditList.this.layout.rowPitch() - 1, left, top);
			this.getWidget().render(graphics, mouseX, mouseY, partialTicks);
		}
	}

	private final class ModArea extends AbstractButton {
		private static final int SIGN_X = 5;
		private static final int NAME_X = 15;
		private final Mod mod;

		private ModArea(Mod mod) {
			super(0, 0, 0, 0, Component.literal(mod.name()));
			this.mod = mod;
		}

		@Override
		public void onPress() {
			BiomeAuditList.this.view.openOrClose(this.mod);
			BiomeAuditList.this.changed.run();
		}

		@Override
		protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
			Font font = BiomeAuditList.this.font;
			int left = this.getX(), top = this.getY(), right = left + this.getWidth();
			graphics.fill(left, top, right, top + this.getHeight(), MOD_GROUND);
			if (this.isHovered() || this.isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard()) graphics.fill(left, top, right, top + this.getHeight(), HOVERED);
			String summary = summary(this.mod).getString();
			int summaryX = right - FROM_RIGHT - font.width(summary);
			graphics.drawString(font, Folds.sign(BiomeAuditList.this.view.open(this.mod)), left + SIGN_X, top + TEXT_Y, NAME);
			graphics.drawString(font, PreviewLegendLayout.shorten(this.mod.name(), summaryX - GAP - left - NAME_X, font::width), left + NAME_X, top + TEXT_Y, NAME);
			graphics.drawString(font, summary, summaryX, top + TEXT_Y, this.mod.issues() == 0 ? QUIET : PROBLEM);
		}

		@Override
		protected void updateWidgetNarration(NarrationElementOutput output) {
			this.defaultButtonNarrationText(output);
		}
	}

	private final class BiomeRow extends Entry<AbstractWidget> {
		private static final int BUTTON_FROM_RIGHT = 5;
		private static final int BUTTON_HEIGHT = 16;
		private static final int BUTTON_GAP = 8;
		private final int biome;

		/** @param biome its place in the rows of the check */
		private BiomeRow(int biome) {
			super(Button.builder(Component.translatable(RTFTranslationKeys.GUI_AUDIT_JUMP), button -> BiomeAuditList.this.locate.accept(BiomeAuditList.this.view.row(biome).hit())).build());
			this.biome = biome;
			this.getWidget().visible = false;
		}

		@Override
		protected int rowHeight(int usual) {
			return BiomeAuditList.this.heightOf(BiomeAuditList.this.view.row(this.biome).status());
		}

		@Override
		public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
			Font font = BiomeAuditList.this.font;
			Row row = BiomeAuditList.this.view.row(this.biome);
			if (hovered) graphics.fill(left, top, left + width, top + this.rowHeight(0) - 1, HOVERED);
			int right = left + width - FROM_RIGHT;
			this.placeButton(row.hit(), left + width - BUTTON_FROM_RIGHT, top);
			if (row.hit() != null) {
				this.getWidget().render(graphics, mouseX, mouseY, partialTicks);
				String distance = Component.translatable(RTFTranslationKeys.GUI_AUDIT_DISTANCE, number(Math.round(row.distance()))).getString();
				right = this.getWidget().getX() - BUTTON_GAP - font.width(distance);
				graphics.drawString(font, distance, right, top + TEXT_Y, DISTANCE);
				right -= GAP;
			}
			String status = status(row.status()).getString();
			right -= font.width(status);
			graphics.drawString(font, status, right, top + TEXT_Y, color(row.status()));

			List<String> help = new ArrayList<>();
			int nameX = left + BiomeAuditList.this.layout.indent();
			this.drawCut(graphics, BiomeAuditList.this.view.name(this.biome), nameX, top + TEXT_Y, right - GAP - nameX, NAME, help);
			if (row.status() == Status.EXCLUDED) this.drawCut(graphics, reason().getString(), nameX, top + REASON_Y, left + width - FROM_RIGHT - nameX, QUIET, help);
			if (row.status() == Status.UNKNOWN) help.add(Component.translatable(Tooltips.translationKey(RTFTranslationKeys.GUI_AUDIT_RESULT_EXTERNAL_SOURCE)).getString());
			var screen = Minecraft.getInstance().screen;
			if (hovered && !help.isEmpty() && screen != null && !this.getWidget().isHovered()) {
				screen.setTooltipForNextRenderPass(Tooltips.create(Component.literal(String.join("\n", help))), DefaultTooltipPositioner.INSTANCE, false);
			}
		}

		private void placeButton(@Nullable BlockPos hit, int right, int top) {
			AbstractWidget button = this.getWidget();
			if (hit != null && !button.visible) {
				button.setTooltip(Tooltips.create(Component.translatable(Tooltips.translationKey(RTFTranslationKeys.GUI_AUDIT_JUMP), hit.getX(), hit.getY(), hit.getZ())));
			}
			button.visible = hit != null;
			// The label of some languages needs a little more than the button has on a small screen.
			int width = Math.max(BiomeAuditList.this.layout.locateWidth(), BiomeAuditList.this.font.width(button.getMessage()) + 4);
			button.setRectangle(width, BUTTON_HEIGHT, right - width, top + 2);
		}

		/** What does not fit goes into the help in full. */
		private void drawCut(GuiGraphics graphics, String text, int x, int y, int room, int color, List<String> help) {
			String shown = PreviewLegendLayout.shorten(text, room, BiomeAuditList.this.font::width);
			graphics.drawString(BiomeAuditList.this.font, shown, x, y, color);
			if (!shown.equals(text)) help.add(text);
		}
	}
}
