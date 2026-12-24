package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.WrappedToast;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

/**
 * The toast of one Export as Datapack, drawn as the hydrology line's notice: up from the start of the export, its text changed in place when
 * the export ends, and gone {@link #DISPLAY_MILLIS} after that (at once after a failure, which gets the usual failure toast). A
 * system toast hides five seconds after its last change, which a long export outlasts, and a second toast for the outcome would
 * have to slide in after the export instead of showing when it ends.
 */
final class ExportToast implements Toast {
	/** How long the outcome stays, as long as a system toast's text (before the player's notification time multiplier). */
	static final long DISPLAY_MILLIS = 5000L;

	private final Face face;
	private State state = State.EXPORTING;
	private long endedAt = -1L;

	ExportToast(Face face) {
		this.face = face;
	}

	void exported(Component title, Component message) {
		this.face.retitle(title, message);
		this.face.tone(StatusTone.READY);
		this.state = State.EXPORTED;
	}

	void failed() {
		this.state = State.FAILED;
	}

	@Override
	public Toast.Visibility render(GuiGraphics guiGraphics, ToastComponent toasts, long time) {
		this.face.draw(guiGraphics, toasts, time);
		return this.visibility(time, toasts.getNotificationDisplayTimeMultiplier());
	}

	/** Shown while the export is written; after it, for DISPLAY_MILLIS times the multiplier from the first frame that shows the outcome. */
	Toast.Visibility visibility(long time, double multiplier) {
		return switch (this.state) {
			case EXPORTING -> Toast.Visibility.SHOW;
			case FAILED -> Toast.Visibility.HIDE;
			case EXPORTED -> {
				if (this.endedAt < 0L) this.endedAt = time;
				yield time - this.endedAt < DISPLAY_MILLIS * multiplier ? Toast.Visibility.SHOW : Toast.Visibility.HIDE;
			}
		};
	}

	@Override
	public int width() {
		return this.face.width();
	}

	@Override
	public int height() {
		return this.face.height();
	}

	private enum State {
		EXPORTING, EXPORTED, FAILED
	}

	/** What the toast looks like: its background, title and message, with its text and state replaceable. */
	interface Face {
		int width();

		int height();

		void draw(GuiGraphics guiGraphics, ToastComponent toasts, long time);

		void retitle(Component title, @Nullable Component message);

		default void tone(StatusTone tone) {
		}
	}

	/**
	 * The export's look on a screen this wide: the hydrology line's notice, running while the export is written, its path wrapped
	 * under the title where the screen is too narrow for one line, so a long path shows whole on a 640-wide GUI too. The width is
	 * fixed by the first text, and the export's path, which every text of the export carries, is the widest part of it.
	 */
	static Face face(Font font, int screenWidth, Component title, Component message) {
		WrappedToast toast = WrappedToast.of(font, new SystemToastId(), title, message, screenWidth, StatusTone.COMPUTING);
		return new Face() {
			@Override
			public int width() {
				return toast.width();
			}

			@Override
			public int height() {
				return toast.height();
			}

			@Override
			public void draw(GuiGraphics guiGraphics, ToastComponent toasts, long time) {
				toast.render(guiGraphics, toasts, time);
			}

			@Override
			public void retitle(Component title, @Nullable Component message) {
				toast.reset(title, message);
			}

			@Override
			public void tone(StatusTone tone) {
				toast.tone(tone);
			}
		};
	}

	/** The notice of an export on the game's toasts, laid out for the screen's width when the export starts. */
	static DatapackExport.Notice notice(ToastComponent toasts) {
		Minecraft minecraft = toasts.getMinecraft();
		return new Notice(toasts::addToast,
			(title, message) -> face(minecraft.font, minecraft.getWindow().getGuiScaledWidth(), title, message),
			(title, reason) -> Toasts.notify(title, reason, SystemToastId.PACK_LOAD_FAILURE, StatusTone.FAILED));
	}

	/** One toast per export: added when it starts, given the outcome in place; a failure also gets the failure toast with its reason. */
	static final class Notice implements DatapackExport.Notice {
		private final Consumer<Toast> add;
		private final BiFunction<Component, Component, Face> faces;
		private final BiConsumer<String, Component> failure;
		@Nullable
		private ExportToast toast;

		Notice(Consumer<Toast> add, BiFunction<Component, Component, Face> faces, BiConsumer<String, Component> failure) {
			this.add = add;
			this.faces = faces;
			this.failure = failure;
		}

		@Override
		public void exporting(Path output) {
			this.toast = new ExportToast(this.faces.apply(Component.translatable(RTFTranslationKeys.GUI_BUTTON_EXPORT_PROGRESS), Component.literal(output.toString())));
			this.add.accept(this.toast);
		}

		@Override
		public void exported(Path output) {
			if (this.toast == null) {
				this.exporting(output);
			}
			this.toast.exported(Component.translatable(RTFTranslationKeys.GUI_BUTTON_EXPORT_SUCCESS), Component.literal(output.toString()));
		}

		@Override
		public void failed(Path output, String reason) {
			if (this.toast != null) {
				this.toast.failed();
			}
			this.failure.accept(Tooltips.failTranslationKey(RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK), Component.literal(reason));
		}
	}
}
