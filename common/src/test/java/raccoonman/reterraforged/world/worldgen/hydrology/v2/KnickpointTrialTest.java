package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KnickpointTrialTest {
    private final CutReceipt.Face lip = new CutReceipt.Face(110, 109, 0, 0);
    private final CutReceipt.Face foot = new CutReceipt.Face(100, 99, 1, 0);
    private final KnickpointTrial.SectionPair faces = new KnickpointTrial.SectionPair(10, 400, 106, 102, 9);

    private KnickpointTrial.IncisionReceipt budget(double threshold, double time, double energyVolume) {
        return new KnickpointTrial.IncisionReceipt(0.1, 1, threshold, 1, time, energyVolume);
    }

    @Test
    void closedThresholdCannotSpendIdleTime() {
        var closed = KnickpointTrial.evaluate(lip, foot, faces, budget(21, 1, Double.NaN));
        assertEquals(0, closed.trialVolume());
        assertEquals(KnickpointTrial.Limit.THRESHOLD, closed.first());
        assertEquals(0, closed.retreat());
        var equal = KnickpointTrial.evaluate(lip, foot, faces, budget(20, 1, 99));
        assertEquals(0, equal.trialVolume());
    }

    @Test
    void onlyRemainingTimeCountsAndNoTrialPaysOrMovesTheLip() {
        var event = KnickpointTrial.evaluate(lip, foot, faces, budget(15, 0.25, Double.NaN));
        assertEquals(1.125, event.trialVolume(), 1e-12);
        assertEquals(0, event.paidVolume());
        assertEquals(0, event.retreat());
        assertEquals(0, KnickpointTrial.evaluate(lip, foot, faces, budget(15, 0, 99)).trialVolume());
    }

    @Test
    void waterHeadExcludesPoolAndVolumeCannotExceedEitherBound() {
        var pool = new CutReceipt.Face(80, 99, 2, 0);
        var event = KnickpointTrial.evaluate(lip, pool, faces, budget(15, 1, 0.5));
        assertEquals(10, event.head());
        assertEquals(4, event.accessible());
        assertEquals(0.5, event.trialVolume());
        assertEquals(KnickpointTrial.Limit.ENERGY, event.first());
        var thin = new KnickpointTrial.SectionPair(10, 400, 106, 105.75, 9);
        var limited = KnickpointTrial.evaluate(lip, foot, thin, budget(15, 1, Double.NaN));
        assertEquals(2.25, limited.trialVolume());
        assertEquals(KnickpointTrial.Limit.THICKNESS, limited.first());
    }

    @Test
    void noAccessNoDropAndCoverAreSeparate() {
        var budget = budget(15, 1, Double.NaN);
        var buried = new KnickpointTrial.SectionPair(10, 400, 99, 98, 9);
        var fixed = new CutReceipt.Face(100, 99, 0, 0);
        var covered = new CutReceipt.Face(100, 99, 1, 0.2);
        assertEquals(KnickpointTrial.Limit.NO_ACCESS, KnickpointTrial.evaluate(lip, foot, buried, budget).first());
        assertEquals(KnickpointTrial.Limit.NO_DROP, KnickpointTrial.evaluate(lip, fixed, faces, budget).first());
        assertEquals(KnickpointTrial.Limit.COVER, KnickpointTrial.evaluate(lip, covered, faces, budget).first());
    }

    @Test
    void scalarClockResetsBetweenSitesAndAgreesWithTheFullReceipt() {
        var brief = new CutReceipt(false);
        var detailed = new CutReceipt();
        for (var cut : new CutReceipt[]{brief, detailed}) {
            cut.segment(1, false, 110, 108, 108, 1, 90, 1, 0, 0.6, CutReceipt.Exit.CONTACT);
            cut.segment(2, false, 108, 108, 96, 0.5, 109, 0.5, 0, 0.6, CutReceipt.Exit.THRESHOLD);
            assertEquals(0.4, cut.spent, 1e-12);
            assertEquals(0.6, cut.remaining);
        }
        brief.resetClock();
        assertEquals(1, brief.remaining);
        assertEquals(0, brief.segments);
    }
}
