package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Width and depth of a river in blocks from its catchment in blocks^2 (weighted by runoff), before bends, mouths and the room between its
 * banks change them. Which of the two laws a network has stands in its parameters, see {@link ChannelNetwork.Parameters#hydraulicLaw}.
 */
final class WidthLaw {
    static final double MAX_WIDTH_BLOCKS = 96.0, MAX_DEPTH_BLOCKS = 12.0;
    private static final double MIN_WIDTH_BLOCKS = 3.0, MIN_DEPTH_BLOCKS = 1.5;
    /** Catchment of a river 6 wide and 2.3 deep. */
    private static final double REFERENCE_AREA = 400_000.0, REFERENCE_WIDTH_BLOCKS = 6.0, REFERENCE_DEPTH_BLOCKS = 2.3;
    private static final double DEPTH_EXPONENT = 0.32;

    private WidthLaw() {}

    static double hydraulicWidth(double weightedArea) {
        return Math.clamp(REFERENCE_WIDTH_BLOCKS * Math.sqrt(weightedArea / REFERENCE_AREA), MIN_WIDTH_BLOCKS, MAX_WIDTH_BLOCKS);
    }

    static double hydraulicDepth(double weightedArea) {
        return Math.clamp(REFERENCE_DEPTH_BLOCKS * Math.pow(weightedArea / REFERENCE_AREA, DEPTH_EXPONENT), MIN_DEPTH_BLOCKS, MAX_DEPTH_BLOCKS);
    }

    /** The law by the coefficients of the network. */
    static double coefficientWidth(ChannelNetwork.Parameters p, double weightedArea) {
        return Math.max(p.minWidth, Math.min(p.maxWidth, p.widthCoefficient * Math.sqrt(weightedArea)));
    }

    static double coefficientDepth(ChannelNetwork.Parameters p, double width) {
        return Math.max(1.0, Math.min(p.maxDepth, p.depthBase + p.depthCoefficient * Math.sqrt(width)));
    }
}
