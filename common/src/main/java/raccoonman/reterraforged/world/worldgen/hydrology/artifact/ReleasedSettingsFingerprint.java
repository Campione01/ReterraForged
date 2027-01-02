package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;

/**
 * The shaping identity in the worlds of the releases 0.0.9, producer {@link StoredFormFiles#BANK_AND_LAKE_PROD_ALGORITHM_VERSION},
 * 0.0.10, producer {@link StoredFormFiles#NATURAL_RIVERS_PROD_ALGORITHM_VERSION}, 0.0.11 and 0.0.12, producers
 * {@link StoredFormFiles#RIVER_DELTAS_PROD_ALGORITHM_VERSION} and {@link StoredFormFiles#COMPACT_FILES_PROD_ALGORITHM_VERSION},
 * 0.0.13-dev.1, producer {@link StoredFormFiles#RIVER_KINDS_PROD_ALGORITHM_VERSION}, the pool ends of
 * {@link StoredFormFiles#POOL_LIPS_PROD_ALGORITHM_VERSION} and the river plan of 0.0.13-dev.3,
 * {@link StoredFormFiles#RIVER_PLAN_PROD_ALGORITHM_VERSION}. The finer rivers, open mouths and soft waters of
 * {@link StoredFormFiles#FINER_RIVERS_PROD_ALGORITHM_VERSION} through {@link StoredFormFiles#SOFT_WATERS_PROD_ALGORITHM_VERSION}
 * use the same shaping settings.
 * <p>
 * Frozen: the fields, their order, the mapping version, the rock constants and the river rules are those
 * {@link CanonicalSettingsFingerprint} had in those releases. It must not follow them when they change, or those worlds are refused as
 * prepared with other settings.
 */
final class ReleasedSettingsFingerprint {
	private static final int MAGIC = 0x52544653, VERSION = 1, PUBLIC_PARAMETERS_VERSION = 3;
	private static final int FIXED_BYTES = 4 * Integer.BYTES + 3 * Double.BYTES;
	private static final String ROCK = "\"hardRate\":0.55,\"weakRetreat\":true,\"sideCut\":\"SECTION\"";
	private static final String RIVERS = ",\"naturalCourses\":true,\"naturalReceivers\":true";
	private static final String DELTAS = ROCK + RIVERS + ",\"riverDeltas\":true";
	private static final String KINDS = DELTAS + ",\"widths\":true,\"dryPath\":true,\"floors\":true,\"fans\":true,\"starts\":true"
		+ ",\"types\":true,\"bends\":true,\"levees\":true,\"creeks\":true,\"lakes\":true,\"mouths\":true"
		+ ",\"surface\":true,\"gorges\":true,\"sides\":true,\"plants\":true";

	private static final String PLAN = KINDS + ",\"poolLips\":true,\"middleBars\":true,\"bayGrass\":true,\"longArms\":true,\"shortRims\":true";
	private static final String FINER_RIVERS = PLAN + ",\"guidedJoins\":true,\"headHollows\":true,\"riffleFronts\":true"
		+ ",\"looseBanks\":true,\"lakeRidges\":true,\"variedBars\":true";

	private ReleasedSettingsFingerprint() {
	}

	/** The identity in the worlds of 0.0.9. */
	static ArtifactFingerprint of(FluvialErosionSettings settings) { return of(settings, ROCK); }

	/** The identity in the worlds of 0.0.10. */
	static ArtifactFingerprint ofNaturalRivers(FluvialErosionSettings settings) { return of(settings, ROCK + RIVERS); }

	/** The identity in the worlds of 0.0.11 and 0.0.12. */
	static ArtifactFingerprint ofRiverDeltas(FluvialErosionSettings settings) { return of(settings, DELTAS); }

	/** The release enabled all fifteen pieces, in this order, independent of the active build's switches. */
	static ArtifactFingerprint ofRiverKinds(FluvialErosionSettings settings) { return of(settings, KINDS); }

	static ArtifactFingerprint ofPoolLips(FluvialErosionSettings settings) { return of(settings, KINDS + ",\"poolLips\":true"); }

	static ArtifactFingerprint ofRiverPlan(FluvialErosionSettings settings) { return of(settings, PLAN); }

	static ArtifactFingerprint ofFinerRivers(FluvialErosionSettings settings) { return of(settings, FINER_RIVERS); }

	private static ArtifactFingerprint of(FluvialErosionSettings settings, String rules) {
		String text = "round6=" + settings.landscapeAge + "/" + settings.sedimentTicks + "/" + settings.meanderTicks + "/" + settings.historyTicks
			+ "/" + settings.densityTicks + "\n";
		if (settings.runoffProfile != FluvialRunoffProfile.LEGACY) text += "\nrunoffProfile=" + settings.runoffProfile.getSerializedName();
		byte[] named = (text + "\nstrata={" + rules + "}").getBytes(StandardCharsets.UTF_8);
		return ArtifactFingerprint.hash(ByteBuffer.allocate(FIXED_BYTES + named.length).putInt(MAGIC).putInt(VERSION).putInt(PUBLIC_PARAMETERS_VERSION)
			.putDouble(settings.erosionStrength).putDouble(settings.valleyWidth).putDouble(settings.lakeAmount).putInt(settings.evolutionSeed)
			.put(named).array());
	}
}
