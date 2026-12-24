package raccoonman.reterraforged.mixin;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.google.common.collect.ImmutableList;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.WorldDataConfiguration;
import raccoonman.reterraforged.client.gui.screen.RealisticCreateCheck;
import raccoonman.reterraforged.client.gui.screen.RealisticCreatePreflight;
import raccoonman.reterraforged.client.gui.screen.presetconfig.DatapackApplicationBridge;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetEditorSession;

@Mixin(CreateWorldScreen.class)
abstract class MixinCreateWorldScreen implements DatapackApplicationBridge {
	@Shadow
	@Final
	WorldCreationUiState uiState;
	@Shadow
	@Nullable
	private Path tempDataPackDir;
	@Unique
	private Consumer<Throwable> reterraforged$datapackApplicationListener;
	@Unique
	private RealisticCreateCheck.State reterraforged$createCheck = new RealisticCreateCheck.State();
	@Unique
	@Nullable
	private PresetEditorSession reterraforged$editorSession;

	@Shadow
	private void onCreate() {
		throw new AssertionError();
	}

	@Shadow
	private void applyNewPackConfig(PackRepository repository, WorldDataConfiguration configuration, Consumer<WorldDataConfiguration> callback) {
		throw new AssertionError();
	}

	@Override
	public void reterraforged$setDatapackApplicationListener(Consumer<Throwable> listener) {
		if (listener == null) {
			throw new IllegalArgumentException("Datapack application listener is required");
		}
		if (this.reterraforged$datapackApplicationListener != null) {
			throw new IllegalStateException("A datapack application is already being observed");
		}
		this.reterraforged$datapackApplicationListener = listener;
	}

	@Override
	public void reterraforged$clearDatapackApplicationListener() {
		this.reterraforged$datapackApplicationListener = null;
	}

	// The configuration tryApplyNewDataPacks builds, applied without its "unchanged selection" shortcut.
	@Override
	public void reterraforged$reloadSelectedDataPacks(PackRepository repository, Consumer<WorldDataConfiguration> callback) {
		List<String> selected = ImmutableList.copyOf(repository.getSelectedIds());
		List<String> disabled = repository.getAvailableIds().stream().filter((id) -> !selected.contains(id)).collect(ImmutableList.toImmutableList());
		WorldDataConfiguration configuration = new WorldDataConfiguration(new DataPackConfig(selected, disabled), this.uiState.getSettings().dataConfiguration().enabledFeatures());
		this.applyNewPackConfig(repository, configuration, callback);
	}

	@Override
	@Nullable
	public Path reterraforged$tempDataPackDir() {
		return this.tempDataPackDir;
	}

	@Override
	public RealisticCreateCheck.State reterraforged$createCheck() {
		return this.reterraforged$createCheck;
	}

	@Override
	public void reterraforged$create() {
		this.onCreate();
	}

	@Override
	public PresetEditorSession reterraforged$editorSession() {
		if (this.reterraforged$editorSession == null || this.reterraforged$editorSession.closed()) {
			this.reterraforged$editorSession = PresetEditorSession.create();
		}
		return this.reterraforged$editorSession;
	}

	// Create World ends through here both ways: popScreen (Cancel or Escape) and createNewWorld, after the world took the packs.
	@Inject(method = "removeTempDataPackDir", at = @At("HEAD"))
	private void reterraforged$closeEditorSession(CallbackInfo info) {
		PresetEditorSession session = this.reterraforged$editorSession;
		this.reterraforged$editorSession = null;
		if (session != null) {
			session.close();
		}
	}

	// Leaving Create World stops its check before vanilla removes the temporary datapacks that the check reads.
	@Inject(method = "popScreen", at = @At("HEAD"))
	private void reterraforged$stopTheRealisticCheck(CallbackInfo info) {
		this.reterraforged$createCheck.cancel();
	}

	// tryApplyNewDataPacks returns without a reload when the enabled packs did not change, and opens the experimental-features
	// confirmation instead when asked to: the first is a failure for an observer, the second is pending until the player answers.
	@Inject(method = "tryApplyNewDataPacks", at = @At("RETURN"))
	private void reterraforged$reportApplicationThatDidNotStart(PackRepository repository, boolean confirmExperimental, Consumer<WorldDataConfiguration> callback, CallbackInfo info) {
		Consumer<Throwable> listener = this.reterraforged$datapackApplicationListener;
		if (listener == null || Minecraft.getInstance().screen instanceof ConfirmExperimentalFeaturesScreen) {
			return;
		}
		this.reterraforged$datapackApplicationListener = null;
		listener.accept(new IllegalStateException("Datapack validation did not start: the selected datapacks did not change"));
	}

	@ModifyArg(
		method = "applyNewPackConfig",
		at = @At(
			value = "INVOKE",
			target = "Ljava/util/concurrent/CompletableFuture;handleAsync(Ljava/util/function/BiFunction;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"
		),
		index = 0
	)
	private BiFunction<Void, Throwable, Object> reterraforged$observeDatapackApplication(BiFunction<Void, Throwable, Object> original) {
		Consumer<Throwable> listener = this.reterraforged$datapackApplicationListener;
		if (listener == null) {
			return original;
		}
		this.reterraforged$datapackApplicationListener = null;
		return (result, failure) -> {
			Object handled = original.apply(result, failure);
			listener.accept(failure);
			return handled;
		};
	}

	// Both the Create button and Enter reach world creation through onCreate. The REALISTIC check runs first, while the screen
	// still holds every setting. It alone decides: it reads the binding of the pack that wins when the world loads, so no
	// other record of an earlier published pack can stop a world that this check accepted. A check that must still read the
	// landmass payloads cancels this press and presses Create again once they pass.
	@Inject(method = "onCreate", at = @At("HEAD"), cancellable = true)
	private void reterraforged$checkTheRealisticDatapack(CallbackInfo info) {
		if (!RealisticCreatePreflight.allowsCreate((CreateWorldScreen) (Object) this)) {
			info.cancel();
		}
	}
}
