package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;

/** Without its evidence, its samples ahead or its node certificate the final publication has the same output and only takes longer. */
class FinalSectionEvidenceTest {
	@BeforeAll static void bootstrap() { FluvialTransportTestBootstrap.bootstrap(); }

	/** Half the island's side in blocks: the trough has to gather well over the 400,000 square blocks at which a river starts. */
	private static final int HALF_SIDE = 512;

	/** A square island whose two slopes meet in a trough that falls to the northern coast. */
	private static boolean trough(int x, int z, Cell cell, float water) {
		boolean dry = Math.abs(x) <= HALF_SIDE && Math.abs(z) <= HALF_SIDE;
		cell.height = water + (dry ? (5 + .08F * Math.abs(x) + .04F * (z + HALF_SIDE)) / 256F : -.02F);
		return dry;
	}

	@Test @ResourceLock(Resources.SYSTEM_ERR)
	void theFinalPublicationOfARiverIslandUsesAllThree() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().fastMode = false;
		var preparation = CanonicalWorldFixture.preparation(preset, 42L, () -> 2L << 30, FinalSectionEvidenceTest::trough,
			new AtomicInteger());
		var work = PreparationWork.fixed(4, Thread.NORM_PRIORITY - 1, () -> false);
		var domain = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(BlockPos.ZERO, work)).descriptor();
		var plan = assertInstanceOf(LandmassPreparation.Plan.class,
			preparation.plan(domain, new LandmassPreparation.Named(FluvialQuality.DRAFT)));
		String property = "rtf.fluvial.publicationMetrics", prior = System.getProperty(property);
		var error = System.err;
		var log = new ByteArrayOutputStream();
		LandmassPreparation.Computation outcome;
		try (var capture = new PrintStream(log, true, StandardCharsets.UTF_8)) {
			System.setProperty(property, "true");
			System.setErr(capture);
			outcome = preparation.compute(plan, work);
		} finally {
			System.setErr(error);
			error.print(log.toString(StandardCharsets.UTF_8));
			if (prior == null) System.clearProperty(property);
			else System.setProperty(property, prior);
		}
		var computed = assertInstanceOf(LandmassPreparation.Computed.class, outcome);
		assertFalse(computed.coreResult().stored.landformFacts().valleys().isEmpty(), "sections are measured only in a valley");
		String metrics = log.toString(StandardCharsets.UTF_8);
		assertTrue(count(metrics, "RTF_LIGHT_FINITE ", "bounded") + count(metrics, "RTF_LIGHT_FINITE ", "sampled") > 0,
			"finiteness evidence");
		assertTrue(count(metrics, "RTF_SAMPLE_AHEAD ", "taken") > 0, "samples ahead");
		assertTrue(count(metrics, "RTF_NODE_TILES ", "certified") > 0, "tiles owned by their nodes");
		// No column of this river is edited, and then the merge has no use for its lanes. HybridPublicationTest covers them.
	}

	/** The sum of one counter over all lines with this start. */
	private static long count(String metrics, String start, String counter) {
		var value = Pattern.compile("\\b" + counter + "=(\\d+)");
		return metrics.lines().filter(line -> line.startsWith(start)).map(value::matcher).filter(Matcher::find)
			.mapToLong(match -> Long.parseLong(match.group(1))).sum();
	}
}
