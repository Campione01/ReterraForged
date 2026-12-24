package raccoonman.reterraforged.client.gui;

import java.util.function.ToIntFunction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

public final class Toasts {
	private static final int SYSTEM_TOAST_MIN_WIDTH = 160;
	private static final int SYSTEM_TOAST_TEXT_INSETS = 30;

	public static void notify(String message, Component description, SystemToastId id) {
		Minecraft mc = Minecraft.getInstance();
		Component title = Component.translatable(message);
		int screenWidth = mc.getWindow().getGuiScaledWidth();
		if (shouldWrap(title, description, screenWidth, mc.font::width)) {
			mc.getToasts().addToast(WrappedToast.of(mc.font, id, title, description, screenWidth));
		} else {
			SystemToast.add(mc.getToasts(), id, title, description);
		}
	}

	/** A notice of the hydrology line: the slate notice in the state's colour, its message wrapped to the screen. */
	public static void notify(String message, Component description, SystemToastId id, StatusTone tone) {
		Minecraft mc = Minecraft.getInstance();
		mc.getToasts().addToast(WrappedToast.of(mc.font, id, Component.translatable(message), description, mc.getWindow().getGuiScaledWidth(), tone));
	}

	/** Any message too wide for one line on this screen wraps, so a long reason such as a file path shows whole with its title. */
	public static boolean shouldWrap(Component title, Component description, int screenWidth, ToIntFunction<Component> width) {
		return description != null && exceedsSingleLineWidth(title, description, screenWidth, width);
	}

	static boolean exceedsSingleLineWidth(Component title, Component description, int screenWidth, ToIntFunction<Component> width) {
		int titleWidth = width.applyAsInt(title);
		int descriptionWidth = description == null ? 0 : width.applyAsInt(description);
		return Math.max(SYSTEM_TOAST_MIN_WIDTH, SYSTEM_TOAST_TEXT_INSETS + Math.max(titleWidth, descriptionWidth)) > screenWidth;
	}
	
	public static void tryOrToast(String errorMessage, ThrowingRunnable r) {
		try {
			r.run();
		} catch(Exception e) {
			e.printStackTrace();
			String message = e.getMessage();
			Component messageComponent;
			if(message != null) {
				messageComponent = Component.literal(message);
			} else {
				messageComponent = Component.translatable(RTFTranslationKeys.NO_ERROR_MESSAGE);
			}
			
			notify(errorMessage, messageComponent, SystemToastId.PACK_LOAD_FAILURE);
		}
	}
	
	public interface ThrowingRunnable {
		void run() throws Exception;
	}
}
