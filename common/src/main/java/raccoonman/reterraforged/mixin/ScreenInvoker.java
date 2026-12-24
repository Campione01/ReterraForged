package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import raccoonman.reterraforged.client.gui.ScreenWidgetAccess;

//a bit unnecessary but whatever
//addRenderableWidget can be overridden so we don't use an access widener
@Deprecated
@Mixin(Screen.class)
public interface ScreenInvoker extends ScreenWidgetAccess {

	@Invoker("addRenderableWidget")
    <T extends GuiEventListener & Renderable> T invokeAddRenderableWidget(T guiEventListener);
}
