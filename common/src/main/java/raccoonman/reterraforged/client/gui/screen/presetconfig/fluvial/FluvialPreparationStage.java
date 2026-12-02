package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

// The stages of the preparation service (FluvialPreparationProgress.Stage) by name, plus IDLE before a run reports.
public enum FluvialPreparationStage {
	IDLE,
	ANCHOR,
	DOMAIN,
	LATTICE,
	SAMPLING,
	EXCLUSION,
	CONDITIONING,
	EVOLUTION,
	NETWORK,
	STORED_FORM,
	SERIALIZING,
	VERIFYING,
	MANIFEST,
	READY
}
