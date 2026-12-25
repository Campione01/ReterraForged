package raccoonman.reterraforged.client.gui;

import java.util.function.ToIntFunction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;

public final class Toasts {
	private static final int SYSTEM_TOAST_MIN_WIDTH = 160;
	private static final int SYSTEM_TOAST_TEXT_INSETS = 30;
	private static final String FLUVIAL_FAILURE = RTFTranslationKeys.fluvialStatus(FluvialPreviewState.FAILED);

	public static void notify(String message, Component description, SystemToastId id) {
		Minecraft mc = Minecraft.getInstance();
		Component title = Component.translatable(message);
		if (shouldWrap(message, title, description, mc.getWindow().getGuiScaledWidth(), mc.font::width)) {
			mc.getToasts().addToast(SystemToast.multiline(mc, id, title, description));
		} else {
			SystemToast.add(mc.getToasts(), id, title, description);
		}
	}

	static boolean shouldWrap(String message, Component title, Component description, int screenWidth, ToIntFunction<Component> width) {
		return description != null && isRealisticRefusal(message) && exceedsSingleLineWidth(title, description, screenWidth, width);
	}

	private static boolean isRealisticRefusal(String message) {
		return FLUVIAL_FAILURE.equals(message) || RTFTranslationKeys.GUI_FLUVIAL_SEED_CHANGED.equals(message)
			|| RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED.equals(message);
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
