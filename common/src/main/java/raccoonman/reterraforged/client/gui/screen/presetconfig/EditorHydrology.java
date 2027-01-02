package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateText;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateTracking;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** The computed rivers of the preset in the editor: what a Start would compute now, its forecast, and the button that starts and cancels it. */
final class EditorHydrology implements HydrologyGroup.Computation {
	private static final Component START = FluvialStartLabel.START;
	private static final Component RECALCULATE = FluvialStartLabel.RECALCULATE;
	private static final Component CANCEL = Component.translatable(RTFTranslationKeys.GUI_BUTTON_CANCEL_FLUVIAL);
	private static final Component CANCELLING = Component.translatable(RTFTranslationKeys.GUI_BUTTON_CANCELLING_FLUVIAL);
	// What each label of the button does, shown as its tooltip.
	private static final Map<Component, Component> HELP = Map.of(
		START, help(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL),
		RECALCULATE, help(RTFTranslationKeys.GUI_BUTTON_RECALCULATE_FLUVIAL),
		CANCEL, help(RTFTranslationKeys.GUI_BUTTON_CANCEL_FLUVIAL),
		CANCELLING, help(RTFTranslationKeys.GUI_BUTTON_CANCELLING_FLUVIAL));

	private final PresetConfigScreen screen;

	EditorHydrology(PresetConfigScreen screen) {
		this.screen = screen;
	}

	private Preset preset() {
		return this.screen.editedPreset();
	}

	FluvialPreviewCoordinator coordinator() {
		return this.screen.fluvialCoordinator();
	}

	boolean realistic() {
		return this.preset().rivers().hydrologyMode == HydrologyMode.REALISTIC;
	}

	@Override
	public FluvialEstimateSession estimateSession() {
		return this.screen.estimateSession();
	}

	@Override
	public FluvialPreparationOptions fluvialPreparationOptions() {
		return this.screen.fluvialPreparationOptions();
	}

	@Override
	public void setFluvialPreparationOptions(FluvialPreparationOptions options) {
		this.screen.setFluvialPreparationOptions(options);
	}

	@Override
	public PreviewCacheClearing previewCacheClearing() {
		return this.screen.previewCacheClearing();
	}

	/** The request the editor's settings make now; a change of anything in the fingerprints makes a READY result STALE. */
	void updateDraft() {
		Preset current = this.preset();
		var draft = this.screen.fluvialDraft(current, this.screen.seed());
		var placement = FluvialEstimateSession.Placement.of(current.filters());
		this.coordinator().editing(this.screen.presetKey());
		this.coordinator().updateDraft(this.realistic(), draft, placement);
		this.updateEstimate(draft, placement);
	}

	// The time forecast only exists for the full mode; both modes check memory, so Quick Hydrology runs the estimate too.
	private void updateEstimate(@Nullable FluvialDraft draft, FluvialEstimateSession.Placement placement) {
		var session = this.estimateSession();
		if (draft == null) {
			session.update(null, null);
			return;
		}
		var confirm = this.coordinator().spawnConfirmation(draft);
		Preset current = this.preset();
		// Quick mode has no ETA: its estimate is the memory check and, after an automatic spawn change, the primary island.
		Object shown = draft.fastMode() ? new FluvialEstimateSession.QuickInputs(draft, placement) :FluvialEstimateSession.Inputs.of(draft, current.fluvialErosion(),
			current.world().properties.spawnType, placement, session.key(), this::sameIsland);
		FluvialEstimateTracking.update(session, this.coordinator(), shown, confirm, (cancelled, primary) -> {
			var frozen = this.frozenRequest();
			var options = new FluvialPreparationOptions(draft.timeBudgetSeconds());
			// The primary island only counts for the key it was found under, so a preset that changed since then reports none.
			var proof = primary != null && !draft.selectedSpawn() && shown.equals(estimateKeyOf(frozen.preset(), draft.seed(), options)) ? primary : null;
			return this.screen.realisticPreparation().estimateFullMode(frozen.preset(), frozen.noises(), draft.seed(), options, cancelled, proof);
		});
	}

	@Nullable
	private static Object estimateKeyOf(Preset frozen, long seed, FluvialPreparationOptions options) {
		var draft = RealisticPreparation.draft(frozen, seed, options);
		if (draft == null) return null;
		var placement = FluvialEstimateSession.Placement.of(frozen.filters());
		if (draft.fastMode()) return new FluvialEstimateSession.QuickInputs(draft, placement);
		return FluvialEstimateSession.Inputs.of(draft, frozen.fluvialErosion(), frozen.world().properties.spawnType, placement, null,(fromSeed, input, fromX, fromZ, toX, toZ) -> false);
	}

	// Whether island 0 of the result on display, computed for this seed and terrain, holds both blocks.
	private boolean sameIsland(long seed, String inputFingerprint, int fromX, int fromZ, int toX, int toZ) {
		FluvialResult drawn = this.coordinator().drawnResult();
		if (drawn == null || drawn.identity().seed() != seed || !drawn.identity().inputFingerprint().equals(inputFingerprint)) return false;
		return drawn.ownsAnchor(fromX, fromZ) && drawn.ownsAnchor(toX, toZ);
	}

	// The preset and its noise lookup are frozen as the previews build them.
	private void start() {
		this.updateDraft();
		// A settings change between rendering the footer and clicking it can invalidate the check.
		var estimate = this.estimateSession();
		if (!estimate.allowsStart()) return;
		estimate.suspend();
		var frozen = this.frozenRequest();
		estimate.start(this.coordinator(), this.screen.realisticPreparation().computation(frozen.preset(), frozen.noises()));
	}

	private record FrozenRequest(Preset preset, HolderGetter<Noise> noises) {
	}

	private FrozenRequest frozenRequest() {
		// The patch holds the preset it is made from, and the settings can go on changing it.
		HolderLookup.Provider provider = this.preset().copy().buildPatch(this.screen.getSettings().worldgenLoadContext());
		Preset frozen = provider.lookupOrThrow(RTFRegistries.PRESET).getOrThrow(Preset.KEY).value();
		return new FrozenRequest(frozen, provider.lookupOrThrow(RTFRegistries.NOISE));
	}

	/**
	 * Sets the spawn to a block the player has chosen. {@code redraw} runs where the result on display no longer belongs to it.
	 *
	 * @return whether the preset has computed rivers, whose request then follows the spawn
	 */
	static boolean selectSpawn(Preset preset, int x, int z, Runnable updateDraft, Supplier<String> drawnIdentity, Runnable redraw) {
		var spawn = preset.world().properties;
		boolean realistic = preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
		spawn.spawnType = SpawnType.USER_SELECTED;
		spawn.spawnX = x;
		spawn.spawnZ = z;
		if (realistic) updateDraft(updateDraft, drawnIdentity, redraw);
		return realistic;
	}

	/** {@code redraw} runs where the result on hand no longer belongs to the updated draft, or belongs to it again: the pictures are then made with another one. */
	static void updateDraft(Runnable updateDraft, Supplier<String> drawnIdentity, Runnable redraw) {
		String before = drawnIdentity.get();
		updateDraft.run();
		if (!before.equals(drawnIdentity.get())) redraw.run();
	}

	/** Why the world cannot be made with these settings yet: it needs a computation that belongs to them. Null while it can. */
	@Nullable
	Component whyNotDone() {
		var coordinator = this.coordinator();
		if (!this.realistic() || coordinator.state().busy() || coordinator.readyFor(coordinator.draft())) return null;
		if (coordinator.failedWithThisDraft()) {
			var display = coordinator.display();
			return Component.translatable(PreviewStatus.titleKey(display.previewFailed(), FluvialMessages.refused(display.failure())));
		}
		return Component.translatable(RTFTranslationKeys.fluvialStatus(coordinator.state() == FluvialPreviewState.STALE ? FluvialPreviewState.STALE : FluvialPreviewState.NO_RESULT));
	}

	/** The button of the footer; null while the preset has RTF's own rivers. */
	@Nullable
	EditorFooter.Action action() {
		if (!this.realistic()) return null;
		return new EditorFooter.Action(this::message, List.of(START, RECALCULATE, CANCEL, CANCELLING), button -> this.pressed(), this::pressable, this::currentHelp);
	}

	private void pressed() {
		var before = this.coordinator().state();
		if (before.cancellable()) {
			this.coordinator().cancel();
		} else if (this.coordinator().canStart()) {
			this.start();
		}
		RTFCommon.LOGGER.debug("REALISTIC footer pressed: {} -> {}", before, this.coordinator().state());
	}

	private boolean pressable() {
		return this.coordinator().state().cancellable() || this.coordinator().canStart() && this.estimateSession().allowsStart();
	}

	private Component message() {
		FluvialPreviewState state = this.coordinator().state();
		return switch (state) {
			case COMPUTING -> CANCEL;
			case CANCELLING -> CANCELLING;
			default -> FluvialStartLabel.of(state, this.coordinator().hasResult());
		};
	}

	private Component currentHelp() {
		if (!this.coordinator().state().busy()) {
			var state = this.estimateSession().state();
			if (state == FluvialEstimateSession.State.TOO_LARGE) return FluvialMessages.fullModeTooLarge();
			if (state == FluvialEstimateSession.State.ESTIMATING) return FluvialEstimateText.pending();
		}
		return footerHelp(this.message());
	}

	/** The help the button's tooltip shows while it carries this label. */
	static Component footerHelp(Component label) {
		return HELP.get(label);
	}

	private static Component help(String button) {
		return Component.translatable(Tooltips.translationKey(button));
	}
}
