package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.floats.FloatConsumer;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.ValueButton;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Settings that belong together. The controls are made once for a preset and stay the same objects; which of them are shown may change. */
abstract class SettingsGroup {
	protected final SettingsHost editor;

	SettingsGroup(SettingsHost editor) {
		this.editor = editor;
	}

	/** Adds the rows that are there to be used with the preset as it is now. */
	abstract void show(Rows rows);

	/** Before every frame in which the settings can be used. */
	void update() {
	}

	/** The player has set the spawn on the map. */
	void spawnSelected() {
	}

	/** What the map of the biome mods is drawn from; null for a group without it, and while there is none. */
	@Nullable
	BiomeModMap.Source biomeMods() {
		return null;
	}

	/** Whether the map shows the biome mods now, whose colours the rows of the mods then name. */
	void biomeModsShown(boolean shown) {
	}

	protected final Slider whole(int now, int min, int max, String name, Change change, IntConsumer write) {
		return PresetWidgets.createIntSlider(now, min, max, name, (slider, value) -> {
			write.accept((int) slider.scaleValue(value));
			this.editor.changed(change);
			return value;
		});
	}

	protected final Slider real(float now, float min, float max, String name, Change change, FloatConsumer write) {
		return PresetWidgets.createFloatSlider(now, min, max, name, (slider, value) -> {
			write.accept((float) slider.scaleValue(value));
			this.editor.changed(change);
			return value;
		});
	}

	/** A slider that stops at the multiples of a step. It writes and reports only another value than {@code setting} has. */
	protected final Slider stepped(DoubleSupplier setting, float min, float max, int stepsToOne, String name, Change change, FloatConsumer write) {
		return PresetWidgets.createFloatSlider((float) setting.getAsDouble(), min, max, name, (slider, value) -> {
			float stop = Math.round(slider.scaleValue(value) * stepsToOne) / (float) stepsToOne;
			if (stop != (float) setting.getAsDouble()) {
				write.accept(stop);
				this.editor.changed(change);
			}
			return slider.getSliderValue(stop);
		});
	}

	protected final CycleButton<Boolean> toggle(boolean now, String name, Change change, Consumer<Boolean> write) {
		return PresetWidgets.createToggle(now, name, (button, value) -> {
			write.accept(value);
			this.editor.changed(change);
		});
	}

	protected final <T extends Enum<T>> CycleButton<T> choice(Collection<T> values, T now, String name, Change change, Consumer<T> write) {
		return PresetWidgets.createEnumCycle(values, now, name, (button, value) -> {
			write.accept(value);
			this.editor.changed(change);
		});
	}

	protected final ValueButton<Integer> seed(int now, String name, IntConsumer write) {
		return PresetWidgets.createRandomButton(name, now, value -> {
			write.accept(value);
			this.editor.changed(Change.MAP);
		});
	}

	/** The rows of a tab. A control has the same row every time, so it keeps the focus and a drag goes on when others come and go. */
	static final class Rows {
		private final Map<AbstractWidget, WidgetList.Entry<AbstractWidget>> made = new IdentityHashMap<>();
		private List<WidgetList.Entry<AbstractWidget>> shown = new ArrayList<>();

		/** All rows of these groups, from the first one on. */
		List<WidgetList.Entry<AbstractWidget>> of(List<? extends SettingsGroup> groups) {
			this.shown = new ArrayList<>();
			groups.forEach(group -> group.show(this));
			return this.shown;
		}

		Rows heading(String name) {
			this.shown.add(new HeadingRow(name, this.shown.isEmpty()));
			return this;
		}

		/** Adds the button; whether it is unfolded, so that its rows follow. */
		boolean unfolded(FoldButton button) {
			button.update();
			this.add(button);
			return button.isOpen();
		}

		Rows add(AbstractWidget... controls) {
			for (AbstractWidget control : controls) this.shown.add(this.made.computeIfAbsent(control, WidgetList.Entry::new));
			return this;
		}

		Rows add(List<? extends WidgetList.Entry<AbstractWidget>> rows) {
			this.shown.addAll(rows);
			return this;
		}

		/** Unless {@link HiddenSettings} lists the control under this name. */
		Rows addNamed(AbstractWidget control, String... name) {
			return HiddenSettings.hides(name) ? this : this.add(control);
		}

		/** Unless {@link HiddenSettings} lists the control for the way this preset places its biomes. */
		Rows addFor(Preset preset, AbstractWidget control, String name) {
			return HiddenSettings.hides(preset, name) ? this : this.add(control);
		}
	}
}
