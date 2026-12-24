package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

/** Selected once per final survey. Shore discovery and Q4 always use exact tiles. */
enum PublicationMode {
	NATIVE, HYBRID;

	static PublicationMode selected() {
		return parse(System.getProperty("rtf.fluvial.publication", "hybrid"));
	}

	static PublicationMode parse(String option) {
		return "hybrid".equals(option) ? HYBRID : NATIVE;
	}
}
