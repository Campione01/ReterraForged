package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

// The stages of the preparation service (FluvialPreparationProgress.Stage) by name, plus IDLE before a run reports.
public enum FluvialPreparationStage {
	IDLE,
	ANCHOR,
	DOMAIN,
	LATTICE,
	SAMPLING,
	CENSUS,
	EXCLUSION,
	CONDITIONING,
	EVOLUTION,
	NETWORK,
	STORED_FORM,
	RECALCULATING,
	SERIALIZING,
	VERIFYING,
	MANIFEST,
	READY
}
