package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/** The button for the view of the preview: the views of every tab, the map of the biome mods while a tab offers it, and those of the rivers while some are drawn. */
final class MapViews {
	private MapViews() {
	}

	/**
	 * What there is to show.
	 *
	 * @param mods the biome mods, which belong to one tab
	 * @param rivers computed rivers; without them the views of the rivers would show the heights
	 * @param deposits the sediment of a computed history, which only the full mode has
	 */
	record Offer(boolean mods, boolean rivers, boolean deposits) {
		boolean has(RenderMode view) {
			return switch (view) {
				case BIOME_MOD -> this.mods;
				case FLUVIAL_DEPOSIT -> this.rivers && this.deposits;
				default -> this.rivers || !view.fluvialFacts();
			};
		}

		List<RenderMode> views() {
			return Arrays.stream(RenderMode.values()).filter(this::has).toList();
		}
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

	/** @param offer asked at every click; after its answer has changed, {@link #offerChanged} has to be called */
	static CycleButton<RenderMode> button(Supplier<Offer> offer, RenderMode view, CycleButton.OnValueChange<RenderMode> changed) {
		CycleButton<RenderMode> button = PresetWidgets.createEnumCycle(() -> offer.get().views(), view, RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, changed);
		offerChanged(button, offer.get());
		return button;
	}

	/** To the view a page with mods opens with, unless the player has left the one without them. The button does not report that as a change. */
	static void modsArrived(CycleButton<RenderMode> button, Offer offer) {
		if (button.getValue() == first(false)) button.setValue(first(true));
		// The rivers may have gone meanwhile.
		offerChanged(button, offer);
	}

	/** Leaves a view that is no longer offered. The button does not report that as a change. */
	static void offerChanged(CycleButton<RenderMode> button, Offer offer) {
		RenderMode view = button.getValue();
		// Also where the view stays: the button counts its values, and they have moved.
		button.setValue(offer.has(view) ? view : first(offer.mods()));
	}
}
