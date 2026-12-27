package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/** The button for the view of the preview: the views of every tab, and the map of the biome mods while a tab offers it. */
final class MapViews {
	private MapViews() {
	}

	/** The view a page opens with. */
	static RenderMode first(boolean offersMods) {
		return offersMods ? RenderMode.BIOME_MOD : RenderMode.BIOME_TYPE;
	}

	/** The view a page opens with after {@code chosen} on another page: that of the mods, where there is one, unless the player has left the usual one. */
	static RenderMode opening(@Nullable RenderMode chosen, boolean offersMods) {
		return chosen == null || chosen == first(false) ? first(offersMods) : chosen;
	}

	/** The view of a tab that is laid out anew: the one on display. {@code before}: the button that showed it, null when the editor opens. */
	static RenderMode laidOut(@Nullable CycleButton<RenderMode> before, @Nullable RenderMode chosen, boolean offersMods) {
		return before == null ? opening(chosen, offersMods) : before.getValue();
	}

	/** @param offersMods asked at every click; after its answer has changed, {@link #offerChanged} has to be called */
	static CycleButton<RenderMode> button(BooleanSupplier offersMods, RenderMode view, CycleButton.OnValueChange<RenderMode> changed) {
		CycleButton<RenderMode> button = PresetWidgets.createEnumCycle(offersMods, RenderMode.ON_EVERY_PAGE, List.of(RenderMode.values()), view,
			RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, changed);
		offerChanged(button, offersMods.getAsBoolean());
		return button;
	}

	/** To the view a page with mods opens with, unless the player has left the one without them. The button does not report that as a change. */
	static void modsArrived(CycleButton<RenderMode> button) {
		button.setValue(button.getValue() == first(false) ? first(true) : button.getValue());
	}

	/** Leaves a view that is no longer offered. The button does not report that as a change. */
	static void offerChanged(CycleButton<RenderMode> button, boolean offersMods) {
		RenderMode view = button.getValue();
		// Also where the view stays: the button counts its values, and they have moved.
		button.setValue(view == RenderMode.BIOME_MOD && !offersMods ? RenderMode.BIOME_TYPE : view);
	}
}
