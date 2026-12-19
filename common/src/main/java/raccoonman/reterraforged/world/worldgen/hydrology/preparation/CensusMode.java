package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

/** Fixed for the process so admission and all worker lanes use the same plan. */
enum CensusMode {
	OFF, PROOF, CONTOUR;

	static final CensusMode ACTIVE = parse(System.getProperty("rtf.fluvial.census", "proof"));

	static CensusMode parse(String value) {
		if ("proof".equals(value)) return PROOF;
		if ("proof-contour".equals(value)) return CONTOUR;
		return OFF;
	}
}
