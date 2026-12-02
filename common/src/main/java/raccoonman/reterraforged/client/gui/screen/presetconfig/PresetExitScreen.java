package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FocusableTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;

/**
 * The question before the editor is left with unsaved changes, laid out like vanilla's dialog for a report left unsent (its
 * WarningScreen): a bold title, the message in a box, Keep Editing and Save on the first row, Leave Without Saving below.
 * Escape keeps editing. Unlike WarningScreen, the message box is narrowed until its lines are balanced.
 */
final class PresetExitScreen extends Screen {
	// WarningScreen's margin around the message box and padding inside it.
	private static final int MESSAGE_MARGIN = 100;
	private static final int MESSAGE_PADDING = 12;

	private final Request request;
	private final Component message;
	private final Component narration;
	private final FrameLayout layout = new FrameLayout(0, 0, this.width, this.height);
	@Nullable
	private FocusableTextWidget messageWidget;
	private boolean chosen;

	PresetExitScreen(Request request) {
		super(title(request));
		this.request = request;
		this.message = message(request);
		this.narration = CommonComponents.joinForNarration(this.title, this.message);
	}

	/** A built-in preset has no file, so its dialog asks about discarding rather than saving. */
	static Component title(Request request) {
		String key = request.canSave() ? RTFTranslationKeys.GUI_UNSAVED_CHANGES_TITLE : RTFTranslationKeys.GUI_UNSAVED_CHANGES_DISCARD_TITLE;
		return Component.translatable(key, request.presetName()).withStyle(ChatFormatting.BOLD);
	}

	static Component message(Request request) {
		return Component.translatable(request.canSave() ? RTFTranslationKeys.GUI_UNSAVED_CHANGES_MESSAGE : RTFTranslationKeys.GUI_UNSAVED_CHANGES_BUILTIN);
	}

	@Override
	protected void init() {
		LinearLayout column = this.layout.addChild(LinearLayout.vertical().spacing(8));
		column.defaultCellSetting().alignHorizontallyCenter();
		column.addChild(new StringWidget(this.getTitle(), this.font));
		this.messageWidget = column.addChild(new FocusableTextWidget(this.messageWidth(), this.message, this.font, MESSAGE_PADDING),
			(settings) -> settings.padding(MESSAGE_PADDING));
		this.messageWidget.setCentered(false);
		Buttons buttons = buttons(this.request, this::choose);
		LinearLayout footer = column.addChild(LinearLayout.vertical().spacing(8));
		footer.defaultCellSetting().alignHorizontallyCenter();
		LinearLayout row = footer.addChild(LinearLayout.horizontal().spacing(8));
		row.addChild(buttons.keepEditing());
		row.addChild(buttons.save());
		footer.addChild(buttons.discard());
		this.layout.visitWidgets(this::addRenderableWidget);
		this.repositionElements();
	}

	@Override
	protected void repositionElements() {
		if (this.messageWidget != null) {
			this.messageWidget.setMaxWidth(this.messageWidth());
		}
		this.layout.arrangeElements();
		FrameLayout.centerInRectangle(this.layout, this.getRectangle());
	}

	private int messageWidth() {
		return messageWidth(this.width, (width) -> this.font.split(this.message, width).size());
	}

	/** {@code lineCount}: the number of lines the message wraps into at a given width. */
	static int messageWidth(int screenWidth, IntUnaryOperator lineCount) {
		return BalancedWrap.width(Math.max(1, screenWidth - MESSAGE_MARGIN), lineCount);
	}

	@Override
	public Component getNarrationMessage() {
		return this.narration;
	}

	static Buttons buttons(Request request, Consumer<Choice> choose) {
		Button keepEditing = Button.builder(Component.translatable(RTFTranslationKeys.GUI_UNSAVED_CHANGES_KEEP_EDITING), (button) -> choose.accept(Choice.KEEP_EDITING)).build();
		Button save = Button.builder(Component.translatable(RTFTranslationKeys.GUI_UNSAVED_CHANGES_SAVE), (button) -> choose.accept(Choice.SAVE)).build();
		save.active = request.canSave();
		Button discard = Button.builder(Component.translatable(RTFTranslationKeys.GUI_UNSAVED_CHANGES_DISCARD), (button) -> choose.accept(Choice.DISCARD)).build();
		return new Buttons(keepEditing, save, discard);
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return true;
	}

	@Override
	public void onClose() {
		this.choose(Choice.KEEP_EDITING);
	}

	private void choose(Choice choice) {
		if (this.chosen) {
			return;
		}
		this.chosen = true;
		this.request.choose().accept(choice);
	}

	/** {@code canSave}: false for a built-in preset, which has no file. */
	record Request(Component presetName, boolean canSave, Consumer<Choice> choose) {
	}

	record Buttons(Button keepEditing, Button save, Button discard) {
	}
}
