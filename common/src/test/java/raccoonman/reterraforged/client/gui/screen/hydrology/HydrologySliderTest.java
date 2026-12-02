package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** A setting slider sends one value when the player lets go, never while dragging or when the server's value arrives. */
class HydrologySliderTest {
	private final List<Integer> sent = new ArrayList<>();

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	private HydrologySlider slider(int value) {
		HydrologySlider slider = new HydrologySlider(0, 8192, 256, value, blocks -> Component.literal(Integer.toString(blocks)), this.sent::add);
		slider.setRectangle(200, 20, 0, 0);
		return slider;
	}

	@Test
	void arrowKeysStepAndSendEachStep() {
		HydrologySlider slider = this.slider(2048);
		slider.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
		slider.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
		slider.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
		assertEquals(List.of(2304, 2048, 1792), this.sent);
		assertEquals("1792", slider.getMessage().getString());
	}

	@Test
	void theEndsSendNothingMore() {
		HydrologySlider slider = this.slider(0);
		slider.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
		assertEquals(List.of(), this.sent);
	}

	@Test
	void aDragSendsOnceOnReleaseAndSnapsToTheStep() {
		HydrologySlider slider = this.slider(0);
		slider.onClick(100, 10);
		assertEquals(List.of(), this.sent, "nothing while the handle is held");
		slider.showServerValue(512);
		int held = slider.intValue();
		slider.released();
		assertEquals(List.of(held), this.sent, "the server's value does not move a held handle");
		assertEquals(0, held % 256);
	}

	@Test
	void theServersValueShowsWithoutBeingSentBack() {
		HydrologySlider slider = this.slider(0);
		slider.showServerValue(3000);
		assertEquals(3072, slider.intValue(), "shown on the nearest step");
		slider.released();
		assertEquals(List.of(), this.sent, "the server's value is not sent back");
	}

	@Test
	void anInactiveSliderIgnoresKeys() {
		HydrologySlider slider = this.slider(1024);
		slider.active = false;
		slider.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(List.of(), this.sent);
		assertEquals(1024, slider.intValue());
	}
}
