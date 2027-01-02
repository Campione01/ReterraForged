package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;

/**
 * The editor's REALISTIC state for one Create World screen. Customize makes a new editor screen every time it opens; the computed
 * result stays here until Create World itself goes away (Cancel there, or the world is created), so the preset list's Export finds
 * it however the editor was left: Escape, Cancel, Done or "<<".
 */
public final class PresetEditorSession implements AutoCloseable {
	private final FluvialPreviewCoordinator coordinator;
	private final Supplier<RealisticPreparation> preparations;
	@Nullable
	private RealisticPreparation preparation;
	private boolean closed;
	FluvialPreparationOptions preparationOptions = FluvialPreparationOptions.DEFAULT;
	/** The {@link PresetLibrary#key} of the preset the last editor had open, with which the next one opens; null before the first. */
	@Nullable
	String openPreset;
	/** The seed of the last editor, if Create World did not get it; null for none. */
	@Nullable
	UnappliedSeed unappliedSeed;

	/** A seed that only the editor had, and that of Create World at the time. With another seed there now, the player has gone on with that one. */
	record UnappliedSeed(long editor, long createWorld) {
	}

	PresetEditorSession(FluvialPreviewCoordinator coordinator, Supplier<RealisticPreparation> preparations) {
		this.coordinator = coordinator;
		this.preparations = preparations;
	}

	/** A session of the game's Create World screen: client callbacks, the editor's preview store under the game directory. */
	public static PresetEditorSession create() {
		return new PresetEditorSession(new FluvialPreviewCoordinator((task) -> Minecraft.getInstance().execute(task), Util::getMillis),
			() -> new RealisticPreparation(RealisticPreparation.previewRoot(Minecraft.getInstance().gameDirectory.toPath())));
	}

	FluvialPreviewCoordinator coordinator() {
		return this.coordinator;
	}

	/** One preview store, service and executor for every editor of this Create World screen, made when REALISTIC first starts. */
	synchronized RealisticPreparation preparation() {
		if (this.closed) {
			throw new IllegalStateException("The preset editor session is closed");
		}
		if (this.preparation == null) {
			this.preparation = this.preparations.get();
		}
		return this.preparation;
	}

	public synchronized boolean closed() {
		return this.closed;
	}

	/** An editor screen closed: its result stays for the next one, but a run nobody can follow any more is cancelled. */
	void editorClosed() {
		if (this.coordinator.state() == FluvialPreviewState.COMPUTING) {
			this.coordinator.cancel();
		}
	}

	/** Create World went away: the result and its pinned files are released. */
	@Override
	public synchronized void close() {
		if (this.closed) {
			return;
		}
		this.closed = true;
		this.coordinator.close();
		if (this.preparation != null) {
			this.preparation.close();
		}
	}
}
