package raccoonman.reterraforged.world.worldgen.hydrology;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;

/**
 * The erosion forcing a solve runs (revision 5, decision Q1 of 2026-11-19). Production is forcing B in its additive form at 0.85:
 * the relief starts at 0.85 of RTF's height above sea and is fed back in over the first 20 of the 30 erosion steps, every node
 * rising by its own base's rise. ErosionParameters' class defaults stay forcing A (no uplift), the off value and the control.
 * <p>
 * There is no forcing of the process: the forcing is a value of each request ({@code FluvialPreparationRequest}) and each
 * landmass preparation, taken once when they are made, from which both the solve's parameters and the settings identity are
 * computed. Nothing a preset, a datapack, a config file, a system property or the editor holds selects it; a control run with
 * forcing A is a request made through the preparation package's code-only control constructor, and it carries an identity of
 * its own.
 */
public enum ErosionForcing {
	/** No uplift: ErosionParameters' class defaults for the forcing parameters. Control only. */
	A(1.0, 0, false),
	/** Production. */
	B_ADDITIVE_085(0.85, 20, true);

	public static final ErosionForcing PRODUCTION = B_ADDITIVE_085;

	public final double upliftFactor;
	public final int upliftSteps;
	public final boolean upliftAdditive;

	ErosionForcing(double upliftFactor, int upliftSteps, boolean upliftAdditive) {
		this.upliftFactor = upliftFactor;
		this.upliftSteps = upliftSteps;
		this.upliftAdditive = upliftAdditive;
	}

	/** Sets the forcing's three erosion parameters on a builder of the class defaults. */
	public ErosionParameters.Builder apply(ErosionParameters.Builder builder) {
		return builder.set("upliftFactor", Double.toString(this.upliftFactor))
			.set("upliftSteps", Integer.toString(this.upliftSteps))
			.set("upliftAdditive", Boolean.toString(this.upliftAdditive));
	}
}
