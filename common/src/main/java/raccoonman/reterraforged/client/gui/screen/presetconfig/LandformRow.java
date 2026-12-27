package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;
import java.util.function.DoubleSupplier;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.widget.WidgetList;

/** One landform: its name and its weight, which open and close its settings. */
final class LandformRow extends WidgetList.Entry<AbstractWidget> {
	private static final int OPEN_HEIGHT = 22;
	private static final int FRAME_HEIGHT = 20;
	private static final int SIGN_X = 6;
	private static final int NAME_X = 16;
	private static final int WEIGHT_FROM_RIGHT = 6;
	private static final int GAP = 6;
	private static final int GROUND = 0xCD000000;
	private static final int OPEN = 0xFFFFFFFF;
	private static final int HOVERED = 0xFF808080;
	private static final int NAME = 0xFFFFFF;
	private static final int WEIGHT = 0xA0A0A0;

	private final SettingsHost editor;
	private final String name;
	private final List<WidgetList.Entry<AbstractWidget>> details;

	/**
	 * @param name its translation key
	 * @param weight asked in every frame
	 * @param pressed called when the row is clicked
	 */
	LandformRow(SettingsHost editor, String name, DoubleSupplier weight, Runnable pressed, List<? extends AbstractWidget> settings) {
		super(new Area(editor, name, weight, pressed));
		this.editor = editor;
		this.name = name;
		this.details = settings.stream().<WidgetList.Entry<AbstractWidget>>map(Detail::new).toList();
	}

	String name() {
		return this.name;
	}

	boolean isOpen() {
		return this.editor.folds().isOpen(this.name);
	}

	/** The rows below this one while it is open. */
	List<WidgetList.Entry<AbstractWidget>> details() {
		return this.details;
	}

	/** Up to three decimals, as its slider has them, and at least one. */
	static String weightText(double weight) {
		String text = String.format(Locale.ROOT, "%.3f", weight);
		int end = text.length();
		while (text.charAt(end - 1) == '0' && text.charAt(end - 2) != '.') end--;
		return text.substring(0, end);
	}

	/** The weight as the row shows it: a small screen has room for the number alone. */
	static String shownWeight(EditorLayout layout, double weight) {
		String number = weightText(weight);
		return layout.compact() ? number : Component.translatable(RTFTranslationKeys.GUI_SLIDER_TERRAIN_WEIGHT).getString() + " " + number;
	}

	/** How much of a row this wide is there for the name, beside a weight this wide. */
	static int nameRoom(int rowWidth, int weightWidth) {
		return rowWidth - WEIGHT_FROM_RIGHT - weightWidth - GAP - NAME_X;
	}

	@Override
	protected int rowHeight(int usual) {
		return this.isOpen() ? OPEN_HEIGHT : this.editor.layout().foldedRowHeight();
	}

	@Override
	public void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
		AbstractWidget area = this.getWidget();
		area.setRectangle(width, this.isOpen() ? FRAME_HEIGHT : this.editor.layout().foldedRowHeight(), left, top);
		area.render(guiGraphics, mouseX, mouseY, partialTicks);
	}

	private final class Detail extends IndentedRow {
		private Detail(AbstractWidget widget) {
			super(widget);
		}

		@Override
		protected int indent() {
			return LandformRow.this.editor.layout().landformIndent();
		}

		@Override
		protected int rowHeight(int usual) {
			return OPEN_HEIGHT;
		}
	}

	private static final class Area extends AbstractButton {
		private final SettingsHost editor;
		private final String name;
		private final DoubleSupplier weight;
		private final Runnable pressed;

		private Area(SettingsHost editor, String name, DoubleSupplier weight, Runnable pressed) {
			super(0, 0, 0, 0, Component.translatable(name));
			this.editor = editor;
			this.name = name;
			this.weight = weight;
			this.pressed = pressed;
		}

		@Override
		public void onPress() {
			this.pressed.run();
		}

		@Override
		protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
			Minecraft minecraft = Minecraft.getInstance();
			Font font = minecraft.font;
			int left = this.getX(), top = this.getY(), right = left + this.getWidth(), bottom = top + this.getHeight();
			boolean open = this.editor.folds().isOpen(this.name);
			if (open) {
				guiGraphics.fill(left, top, right, bottom, GROUND);
				guiGraphics.renderOutline(left, top, this.getWidth(), this.getHeight(), OPEN);
			} else if (this.active && (this.isHovered() || this.isFocused() && minecraft.getLastInputType().isKeyboard())) {
				guiGraphics.renderOutline(left, top, this.getWidth(), this.getHeight(), HOVERED);
			}

			String shownWeight = shownWeight(this.editor.layout(), this.weight.getAsDouble());
			int weightWidth = font.width(shownWeight);
			int weightX = right - WEIGHT_FROM_RIGHT - weightWidth;
			int textY = top + (this.getHeight() - 8) / 2;
			String shownName = PreviewLegendLayout.shorten(this.getMessage().getString(), nameRoom(this.getWidth(), weightWidth), font::width);
			guiGraphics.drawString(font, Folds.sign(open), left + SIGN_X, textY, NAME);
			guiGraphics.drawString(font, shownName, left + NAME_X, textY, NAME);
			guiGraphics.drawString(font, shownWeight, weightX, textY, WEIGHT);
		}

		@Override
		protected void updateWidgetNarration(NarrationElementOutput output) {
			this.defaultButtonNarrationText(output);
		}
	}
}
