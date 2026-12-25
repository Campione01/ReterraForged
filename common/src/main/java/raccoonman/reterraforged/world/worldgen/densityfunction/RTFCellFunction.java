package raccoonman.reterraforged.world.worldgen.densityfunction;

/** Marker for density wrappers that preserve access to an underlying RTF cell sampler. */
public interface RTFCellFunction {
	CellSampler rtf$unwrap();
}
