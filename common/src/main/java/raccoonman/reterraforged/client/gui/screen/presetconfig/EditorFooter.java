package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.Tooltips;

/** The buttons at the bottom: Cancel, Done and, before them, that of the computation while the preset has one. */
final class EditorFooter {
	/**
	 * The computation's button.
	 *
	 * @param labels every label it can have, for a width that stays
	 * @param help what its tooltip shows; the supplied text is null for none
	 */
	record Action(Supplier<Component> message, List<Component> labels, Button.OnPress onPress, BooleanSupplier active, Supplier<Component> help) {
	}

	private final Button cancel;
	private final Button done;
	private final Supplier<Component> whyNotDone;
	@Nullable
	private final Action action;
	@Nullable
	private final Button compute;
	// So that a tooltip is made again only when it says something else.
	@Nullable
	private Component shownHelp, shownReason;

	/** @param whyNotDone why Done cannot be pressed now; the supplied text is null while it can */
	EditorFooter(EditorLayout layout, Font font, Runnable cancel, Runnable done, Supplier<Component> whyNotDone, @Nullable Action action) {
		int label = action == null ? 0 : action.labels().stream().mapToInt(font::width).max().orElse(0);
		EditorLayout.Span[] spans = layout.buttonRow(label);
		int first = action == null ? 0 : 1;
		this.whyNotDone = whyNotDone;
		this.action = action;
		this.compute = action == null ? null : button(action.message().get(), action.onPress(), spans[0], layout);
		this.cancel = button(CommonComponents.GUI_CANCEL, button -> cancel.run(), spans[first], layout);
		this.done = button(CommonComponents.GUI_DONE, button -> done.run(), spans[first + 1], layout);
		this.update(false);
	}

	private static Button button(Component message, Button.OnPress onPress, EditorLayout.Span span, EditorLayout layout) {
		return Button.builder(message, onPress).bounds(span.x(), layout.buttonY(), span.width(), EditorLayout.CONTROL_HEIGHT).build();
	}

	/** From left to right. */
	List<Button> buttons() {
		return this.compute == null ? List.of(this.cancel, this.done) : List.of(this.compute, this.cancel, this.done);
	}

	/** Before every frame. {@code locked}: the editor cannot be left now; the computation's button answers for itself. */
	void update(boolean locked) {
		this.cancel.active = !locked;
		Component reason = this.whyNotDone.get();
		this.done.active = !locked && reason == null;
		if (!Objects.equals(reason, this.shownReason)) {
			this.shownReason = reason;
			this.done.setTooltip(reason == null ? null : Tooltips.create(reason));
		}
		if (this.compute == null) return;
		this.compute.setMessage(this.action.message().get());
		this.compute.active = this.action.active().getAsBoolean();
		Component help = this.action.help().get();
		if (Objects.equals(help, this.shownHelp)) return;
		this.shownHelp = help;
		this.compute.setTooltip(help == null ? null : Tooltips.create(help));
	}
}
