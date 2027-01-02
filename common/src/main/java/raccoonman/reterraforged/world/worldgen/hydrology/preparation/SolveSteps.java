package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress.Step;

/** Where the optional steps of a solve stand inside their stage. The one table for the callbacks and for the bar. */
final class SolveSteps {
	/** The fractions of STORED_FORM at which the solver's own callbacks end the packing and the joins. */
	static final double PACKED = 0.5, JOINED = 0.75;
	/** The fractions of SERIALIZING at which the raster and the whole form are on the disk. The geometry of the landmass follows. */
	static final double RASTER_WRITTEN = 0.4, FORM_WRITTEN = 0.88;

	/** What has to run for a step to count. */
	enum Phase {
		/** From the first epoch to the last commit. */
		EPOCHS,
		/** From the last commit to the network. */
		ROUTING,
		/** From the start of the stored form to its end. */
		PACKING,
		/** From the packed form to the end of the solve. */
		PUBLISHING
	}

	/**
	 * Thousandths: of the epochs, of the way from the last commit to the network, or of the whole stored form. Beside the marks of
	 * the solver's own callbacks each step has the room that its time took in the full solves of seeds 42, 14 and 29 on 5dc0db9b.
	 */
	record Span(Phase phase, int from, int to) {
		int at(int completed, int total) { return this.from + (int) ((long) (this.to - this.from) * completed / total); }
	}

	private SolveSteps() {}

	static Span of(Step step) {
		return switch (step) {
			case EPOCH -> new Span(Phase.EPOCHS, 0, 1000);
			case PITS -> new Span(Phase.ROUTING, 0, 90);
			case RETREAT -> new Span(Phase.ROUTING, 90, 270);
			case FANS -> new Span(Phase.ROUTING, 270, 420);
			case CHANNELS -> new Span(Phase.ROUTING, 420, 515);
			case COURSES -> new Span(Phase.ROUTING, 515, 750);
			case GORGES -> new Span(Phase.ROUTING, 750, 870);
			case LEVEES -> new Span(Phase.ROUTING, 870, 990);
			case SWEEP -> new Span(Phase.PACKING, 0, 47);
			case DISCOVER -> new Span(Phase.PACKING, 47, 137);
			case GROUPS -> new Span(Phase.PACKING, 137, 172);
			case RELIEF -> new Span(Phase.PACKING, 172, 303);
			case PANELS -> new Span(Phase.PACKING, 303, 308);
			case PANELS_WIDE -> new Span(Phase.PACKING, 308, 442);
			case PANELS_FAR -> new Span(Phase.PACKING, 442, 491);
			case TILES -> new Span(Phase.PACKING, 491, 495);
			case JOIN_BUILD -> new Span(Phase.PUBLISHING, 500, 650);
			case JOIN_RECOVER -> new Span(Phase.PUBLISHING, 650, 740);
			case VALLEYS -> new Span(Phase.PUBLISHING, 750, 760);
			case TERRACES -> new Span(Phase.PUBLISHING, 760, 761);
			case GENERATE -> new Span(Phase.PUBLISHING, 773, 791);
			case MEASURE -> new Span(Phase.PUBLISHING, 791, 838);
			case RESOLVE -> new Span(Phase.PUBLISHING, 838, 861);
			case COMPOSE -> new Span(Phase.PUBLISHING, 861, 862);
			case SAFETY -> new Span(Phase.PUBLISHING, 862, 863);
			case TREADS -> new Span(Phase.PUBLISHING, 863, 865);
			case JOINT -> new Span(Phase.PUBLISHING, 865, 866);
			case RELICTS -> new Span(Phase.PUBLISHING, 866, 867);
			case DRY_MATERIAL -> new Span(Phase.PUBLISHING, 867, 943);
			case MATERIAL -> new Span(Phase.PUBLISHING, 943, 953);
			case SETTLE -> new Span(Phase.PUBLISHING, 953, 955);
			case DELTAS -> new Span(Phase.PUBLISHING, 955, 971);
			case RILLS -> new Span(Phase.PUBLISHING, 971, 986);
			case GLACIERS -> new Span(Phase.PUBLISHING, 986, 999);
		};
	}

	/** The fraction of STORED_FORM at which a step begins. */
	static double begins(Step step) { return of(step).from / 1000.0; }
}
