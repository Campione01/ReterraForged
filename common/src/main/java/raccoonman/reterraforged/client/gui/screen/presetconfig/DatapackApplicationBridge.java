package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.nio.file.Path;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.WorldDataConfiguration;
import raccoonman.reterraforged.client.gui.screen.RealisticCreateCheck;

/** Implemented on CreateWorldScreen by MixinCreateWorldScreen. */
public interface DatapackApplicationBridge {
    /** Observes the next datapack reload: null on success, the failure otherwise, or a failure when no reload started. */
    void reterraforged$setDatapackApplicationListener(Consumer<Throwable> listener);

    void reterraforged$clearDatapackApplicationListener();

    /** Reloads the selected packs even when the selection did not change, which tryApplyNewDataPacks would skip. */
    void reterraforged$reloadSelectedDataPacks(PackRepository repository, Consumer<WorldDataConfiguration> callback);

    /** The screen's temporary datapack folder, which Create copies into the world; null when the screen never made one. */
    @Nullable
    Path reterraforged$tempDataPackDir();

    /** The REALISTIC check of this screen's Create presses. */
    RealisticCreateCheck.State reterraforged$createCheck();

    /** Presses Create again, as a passed check does. */
    void reterraforged$create();

    /** The preset editor's REALISTIC state for this screen, made when Customize first opens it after the last one closed. */
    PresetEditorSession reterraforged$editorSession();
}
