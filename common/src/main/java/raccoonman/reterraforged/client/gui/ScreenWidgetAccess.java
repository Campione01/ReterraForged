package raccoonman.reterraforged.client.gui;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;

public interface ScreenWidgetAccess {
	<T extends GuiEventListener & Renderable> T invokeAddRenderableWidget(T listener);
}
