package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.widget.WidgetList;

/** One biome mod: its name with the share of the land it can expect, which open and close its settings, and the checkbox that turns it on. */
final class ModEntryRow extends WidgetList.Entry<AbstractWidget> {
	private static final int BOX_Y = 1;
	private static final int TEXT_Y = 6;
	private static final int FRAME_ABOVE = 2;
	private static final int FRAME_HEIGHT = 24;
	private static final int SWATCH_AT = 5;
	private static final int SWATCH = PreviewKeys.SWATCH;
	private static final float SWATCH_OFF = 0.4F;

	private static final int BLACK = 0xFF000000;
	private static final int OPEN = 0xFFFFFFFF;
	private static final int HOVERED = 0xFF808080;
	private static final int NAME_ON = 0xFFFFFF;
	private static final int SHARE_ON = 0xA0A0A0;
	private static final int OFF = 0x808080;

	private final NameArea area;
	private final Checkbox box;
	private final Tooltip onlyMod = Tooltips.create(RTFTranslationKeys.GUI_BIOME_MODS_LAST_MOD);

	/** @param open called when the name of a mod that is on is clicked */
	ModEntryRow(String name, Font font, boolean enabled, Runnable open, Checkbox.OnValueChange change) {
		this(new NameArea(Component.literal(name), open), Checkbox.builder(CommonComponents.EMPTY, font).selected(enabled).onValueChange(change).build());
		this.box.setMessage(this.area.getMessage());
		this.box.setWidth(Checkbox.getBoxSize(font));
	}

	private ModEntryRow(NameArea area, Checkbox box) {
		super(area);
		this.area = area;
		this.box = box;
	}

	/**
	 * @param share of the land, from 0 to 1
	 * @param only whether no other mod is on, so that this one cannot be turned off
	 */
	void update(boolean enabled, double share, boolean open, boolean only) {
		this.area.active = enabled;
		this.area.open = open;
		this.area.share = shareText(enabled, share);
		this.box.active = !only;
		this.box.setTooltip(only ? this.onlyMod : null);
	}

	/** @param color as 0xAARRGGBB, or 0 for a row without a swatch */
	void setSwatch(int color) {
		this.area.swatch = color;
	}

	Component share() {
		return this.area.share;
	}

	Checkbox box() {
		return this.box;
	}

	static Component shareText(boolean enabled, double share) {
		if (!enabled) return Component.literal("\u2014");
		if (share > 0.0D && share < 0.01D) return Component.translatable(RTFTranslationKeys.GUI_BIOME_MODS_SHARE_BELOW_ONE);
		return Component.literal(Math.round(share * 100.0D) + "%");
	}

	@Override
	public List<AbstractWidget> children() {
		return List.of(this.area, this.box);
	}

	@Override
	public List<AbstractWidget> narratables() {
		return this.children();
	}

	@Override
	public void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
		int boxX = Layout.boxX(width);
		this.area.rowWidth = width;
		this.area.setRectangle(boxX, WidgetList.WIDGET_HEIGHT, left, top);
		this.area.render(guiGraphics, mouseX, mouseY, partialTicks);
		this.box.setPosition(left + boxX, top + BOX_Y);
		this.box.render(guiGraphics, mouseX, mouseY, partialTicks);
	}

	/** Where the parts of a row stand, in GUI pixels from its left end. The share ends before the checkbox and the name before the share. */
	record Layout(int nameX, int nameRoom, int shareX) {
		private static final int BOX_FROM_RIGHT = 19;
		private static final int GAP = 6;
		private static final int NAME_X = 5;
		private static final int NAME_X_BESIDE_SWATCH = 18;

		static int boxX(int rowWidth) {
			return rowWidth - BOX_FROM_RIGHT;
		}

		static Layout of(int rowWidth, boolean swatch, int shareWidth) {
			int nameX = swatch ? NAME_X_BESIDE_SWATCH : NAME_X;
			int shareX = boxX(rowWidth) - GAP - shareWidth;
			return new Layout(nameX, shareX - GAP - nameX, shareX);
		}
	}

	private static final class NameArea extends AbstractButton {
		private final Runnable onPress;
		private final Tooltip fullName;
		private final Tooltip shareHelp = Tooltips.create(RTFTranslationKeys.GUI_BIOME_MODS_SHARE_HELP);
		private int rowWidth;
		private boolean open;
		private int swatch;
		private Component share = CommonComponents.EMPTY;

		private NameArea(Component name, Runnable onPress) {
			super(0, 0, 0, 0, name);
			this.onPress = onPress;
			this.fullName = Tooltips.create(name);
		}

		@Override
		public void onPress() {
			this.onPress.run();
		}

		@Override
		protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
			Minecraft minecraft = Minecraft.getInstance();
			Font font = minecraft.font;
			int left = this.getX();
			int top = this.getY();
			if (this.open) {
				guiGraphics.fill(left, top - FRAME_ABOVE, left + this.rowWidth, top - FRAME_ABOVE + FRAME_HEIGHT, BLACK);
				guiGraphics.renderOutline(left, top - FRAME_ABOVE, this.rowWidth, FRAME_HEIGHT, OPEN);
			} else if (this.active && (this.isHovered() || this.isFocused() && minecraft.getLastInputType().isKeyboard())) {
				guiGraphics.renderOutline(left, top - FRAME_ABOVE, this.rowWidth, FRAME_HEIGHT, HOVERED);
			}
			if (this.swatch != 0) {
				guiGraphics.fill(left + SWATCH_AT, top + SWATCH_AT, left + SWATCH_AT + SWATCH + 2, top + SWATCH_AT + SWATCH + 2, BLACK);
				guiGraphics.fill(left + SWATCH_AT + 1, top + SWATCH_AT + 1, left + SWATCH_AT + 1 + SWATCH, top + SWATCH_AT + 1 + SWATCH,
					this.active ? this.swatch : dim(this.swatch));
			}

			int shareWidth = font.width(this.share);
			Layout layout = Layout.of(this.rowWidth, this.swatch != 0, shareWidth);
			String name = this.getMessage().getString();
			String shown = PreviewLegendLayout.shorten(name, layout.nameRoom(), font::width);
			guiGraphics.drawString(font, shown, left + layout.nameX(), top + TEXT_Y, this.active ? NAME_ON : OFF);
			guiGraphics.drawString(font, this.share, left + layout.shareX(), top + TEXT_Y, this.active ? SHARE_ON : OFF);

			boolean overShare = mouseX >= left + layout.shareX() && mouseX < left + layout.shareX() + shareWidth;
			this.setTooltip(overShare && this.active ? this.shareHelp : overShare || shown.equals(name) ? null : this.fullName);
		}

		private static int dim(int color) {
			int red = (int) ((color >> 16 & 0xFF) * SWATCH_OFF);
			int green = (int) ((color >> 8 & 0xFF) * SWATCH_OFF);
			int blue = (int) ((color & 0xFF) * SWATCH_OFF);
			return BLACK | red << 16 | green << 8 | blue;
		}

		@Override
		protected void updateWidgetNarration(NarrationElementOutput output) {
			this.defaultButtonNarrationText(output);
		}
	}
}
