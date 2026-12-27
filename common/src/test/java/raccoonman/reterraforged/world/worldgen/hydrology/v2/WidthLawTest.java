package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** A network without the epochs' axes sizes its rivers as the full mode does once its parameter says so. */
class WidthLawTest {
    private static final double[] CATCHMENTS = {1, 100_000, 400_000, 3_000_000, 60_000_000, 1e12};

    @Test
    void theParameterAloneGivesTheDimensionsOfTheFullMode() {
        var full = new ChannelNetwork.Parameters().set("c4Hydraulics", "1");
        var quick = new ChannelNetwork.Parameters().set("widthLaw", "1");
        assertFalse(quick.c4Hydraulics);
        assertEquals(full.baseWidthLimit(), quick.baseWidthLimit());
        for (double area : CATCHMENTS) {
            double width = full.baseWidth(area);
            assertEquals(width, quick.baseWidth(area));
            assertEquals(full.baseDepth(area, width), quick.baseDepth(area, width));
        }
        assertEquals(6.0, quick.baseWidth(400_000));
        assertEquals(2.3, quick.baseDepth(400_000, 6.0));
    }

    @Test
    void theParametersNameItOnlyWhereItIsSet() {
        var usual = new ChannelNetwork.Parameters();
        assertFalse(usual.asMap().containsKey("widthLaw"));
        assertEquals(1, new ChannelNetwork.Parameters().set("widthLaw", "1").asMap().get("widthLaw"));
        assertThrows(IllegalArgumentException.class, () -> usual.set("widthLaw", "0.5"));
        // The coefficients: 0.008 sqrt(A) wide, 1 + 0.35 sqrt(w) deep.
        assertEquals(8.0, usual.baseWidth(1_000_000), 1e-12);
        assertEquals(1.0 + 0.35 * Math.sqrt(8.0), usual.baseDepth(1_000_000, 8.0), 1e-12);
    }
}
