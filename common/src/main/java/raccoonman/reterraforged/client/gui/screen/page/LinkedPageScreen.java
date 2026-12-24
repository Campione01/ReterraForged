package raccoonman.reterraforged.client.gui.screen.page;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.widget.Label;

public abstract class LinkedPageScreen extends Screen {
	public Button previousButton,
				  nextButton,
				  cancelButton,
				  doneButton,
				  footerActionButton;
	protected Page currentPage;
	private boolean footerLocked;
	private boolean previousWasActive;
	private boolean nextWasActive;
	private boolean cancelWasActive;
	private boolean doneWasActive;
	// The page's own controls the lock holds (Page.lockedControls), with the state it found them in.
	private final Map<AbstractWidget, Boolean> controlsWereActive = new IdentityHashMap<>();
	// The help the footer action's tooltip shows, so the tooltip is made again only when the action's label changes.
	Component footerActionHelp;

	protected LinkedPageScreen() {
		super(CommonComponents.EMPTY);
	}

	// Builds the current page again, for a page whose controls depend on one of its own values.
	public void refreshPage() {
		this.rebuildWidgets();
	}
	
	public void setPage(Page page) {
		this.currentPage.onClose();
		this.currentPage = page;
		this.rebuildWidgets();
	}

	@Override
	public void init() {
		super.init();
		// The buttons below are new ones; a lock that is still held takes them over on the next frame.
		this.footerLocked = false;
		this.controlsWereActive.clear();

		int buttonsCenter = this.width/2;
        int buttonWidth = 50;
        int buttonHeight = 20;
        int buttonPad = 2;
        int buttonsRow = this.height - 25;

		this.previousButton = Button.builder(Component.literal("<<"), (b) -> {
			this.currentPage.previous().ifPresent(this::setPage);
		}).bounds(buttonsCenter - (buttonWidth * 2 + (buttonPad * 3)), buttonsRow, buttonWidth, buttonHeight).build();
		this.previousButton.active = this.currentPage.previous().isPresent();

		this.nextButton = Button.builder(Component.literal(">>"), (b) -> {
			this.currentPage.next().ifPresent(this::setPage);
		}).bounds(buttonsCenter + buttonWidth + (buttonPad * 3), buttonsRow, buttonWidth, buttonHeight).build();
		this.nextButton.active = this.currentPage.next().isPresent();

		this.cancelButton = Button.builder(CommonComponents.GUI_CANCEL, (b) -> {
			this.onClose();
		}).bounds(buttonsCenter - buttonWidth - buttonPad, buttonsRow, buttonWidth, buttonHeight).build();

		this.doneButton = Button.builder(CommonComponents.GUI_DONE, (b) -> {
			if (this.onDone()) {
				this.closeAfterDone();
			}
		}).bounds(buttonsCenter + buttonPad, buttonsRow, buttonWidth, buttonHeight).build();

		this.footerActionButton = null;
		this.footerActionHelp = null;
		this.currentPage.footerAction().ifPresent(action -> {
			List<Component> labels = this.currentPage.footerActionLabels();
			int naturalWidth = labels.isEmpty() ? buttonWidth : FooterActionLayout.naturalWidth(buttonWidth, labels, this.font::width);
			FooterActionLayout layout = FooterActionLayout.centered(this.width, buttonWidth, buttonPad, naturalWidth);
			this.footerActionButton = Button.builder(action.message().get(), action.onPress())
				.bounds(layout.actionX(), buttonsRow, layout.buttonWidth(), buttonHeight)
				.build();
			this.footerActionButton.active = action.active().getAsBoolean();
			this.showFooterHelp(action);
		});

		this.currentPage.init();

		// these must be overlayed onto the current page
		this.addRenderableOnly(new Label(16, 10, 20, 20, this.currentPage.title()));

		this.addRenderableWidget(this.cancelButton);
		this.addRenderableWidget(this.doneButton);
		this.addRenderableWidget(this.previousButton);
		this.addRenderableWidget(this.nextButton);
		if (this.footerActionButton != null) {
			this.addRenderableWidget(this.footerActionButton);
		}
	}

	@Override
	public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
		this.updateFooter();
		super.renderBackground(guiGraphics, mouseY, mouseY, partialTicks);
		super.render(guiGraphics, mouseX, mouseY, partialTicks);
	}

	// While a page computes or the screen publishes, the page cannot be left by any button or by Escape.
	// Outside the lock the four buttons belong to the page (the preset list enables ">>" and Done only for a selected preset),
	// so the lock remembers what it found and hands it back.
	protected void updateFooter() {
		boolean locked = this.navigationLocked();
		if (locked) {
			if (!this.footerLocked) {
				this.previousWasActive = this.previousButton.active;
				this.nextWasActive = this.nextButton.active;
				this.cancelWasActive = this.cancelButton.active;
				this.doneWasActive = this.doneButton.active;
				for (AbstractWidget control : this.currentPage.lockedControls()) {
					this.controlsWereActive.put(control, control.active);
				}
			}
			this.previousButton.active = false;
			this.nextButton.active = false;
			this.cancelButton.active = false;
			this.doneButton.active = false;
			this.controlsWereActive.keySet().forEach(control -> control.active = false);
		} else if (this.footerLocked) {
			this.previousButton.active = this.previousWasActive;
			this.nextButton.active = this.nextWasActive;
			this.cancelButton.active = this.cancelWasActive;
			this.doneButton.active = this.doneWasActive;
			this.controlsWereActive.forEach((control, active) -> control.active = active);
			this.controlsWereActive.clear();
		}
		this.footerLocked = locked;
		this.currentPage.footerAction().ifPresent(action -> {
			if (this.footerActionButton != null) {
				this.footerActionButton.setMessage(action.message().get());
				this.footerActionButton.active = action.active().getAsBoolean();
				this.showFooterHelp(action);
			}
		});
	}

	private void showFooterHelp(FooterAction action) {
		Component help = action.help().get();
		if (!Objects.equals(help, this.footerActionHelp)) {
			this.footerActionHelp = help;
			this.footerActionButton.setTooltip(help == null ? null : Tooltips.create(help));
		}
	}

	protected boolean navigationLocked() {
		return this.interactionLocked() || this.currentPage.navigationLocked();
	}

	protected boolean interactionLocked() {
		return false;
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return !this.navigationLocked();
	}

	@Override
	public void onClose() {
		this.currentPage.onClose();
	}

	// Whether the screen closes now; a page that publishes asynchronously closes it itself.
	public boolean onDone() {
		return this.currentPage.onDone();
	}

	// Done closes through here rather than onClose, which Cancel and Escape also reach.
	protected void closeAfterDone() {
		this.onClose();
	}

	public interface Page {
		Component title();

		void init();

		Optional<Page> previous();

		Optional<Page> next();

		default Optional<FooterAction> footerAction() {
			return Optional.empty();
		}

		/** All labels for a stable action width, or an empty list for the default button width. */
		default List<Component> footerActionLabels() {
			return List.of();
		}

		default boolean navigationLocked() {
			return false;
		}

		/** The page's controls greyed out with the footer while the lock holds, and given back as the page left them. */
		default List<? extends AbstractWidget> lockedControls() {
			return List.of();
		}

		default void onClose() {
		}

		default boolean onDone() {
			return true;
		}
	}

	/** The page's own footer button: its label, what it does, whether it can be pressed, and the help its tooltip shows (null for none). */
	public record FooterAction(Supplier<Component> message, Button.OnPress onPress, BooleanSupplier active, Supplier<Component> help) {
		public FooterAction {
			if (message == null || onPress == null || active == null || help == null) throw new IllegalArgumentException("Footer action fields must not be null");
		}

		public FooterAction(Supplier<Component> message, Button.OnPress onPress, BooleanSupplier active) {
			this(message, onPress, active, () -> null);
		}
	}
}
