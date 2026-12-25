package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** The current request identity of a preset and seed (PIPELINE-SPEC 4.6); null while it cannot be built. */
public interface FluvialDraftSource {
	FluvialDraftSource NONE = (preset, seed) -> null;

	@Nullable
	FluvialDraft draft(Preset preset, long seed);
}
