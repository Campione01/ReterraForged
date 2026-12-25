package raccoonman.reterraforged.client.gui.widget;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

class SliderTest {
	@Test
	void programmaticZoomRefreshesItsDisplayedValueWithoutInvokingTheCallback() {
		var changes = new AtomicInteger();
		var zoom = Component.literal("Zoom");
		var slider = new Slider(0, 0, 100, 20, 68, 1, 100, zoom, Slider.Format.INT, (widget, value) -> {
			changes.incrementAndGet();
			return value;
		});
		slider.setValue(67.0 / 99.0);
		assertEquals(CommonComponents.optionNameValue(zoom, Component.literal("68")), slider.getMessage());
		slider.setValue(0.0);
		assertEquals(CommonComponents.optionNameValue(zoom, Component.literal("1")), slider.getMessage());
		slider.setValue(0.5);
		assertEquals(CommonComponents.optionNameValue(zoom, Component.literal("50")), slider.getMessage());
		assertEquals(0, changes.get());
	}
}
