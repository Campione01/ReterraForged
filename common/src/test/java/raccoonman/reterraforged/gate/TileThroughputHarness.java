package raccoonman.reterraforged.gate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * Gate G3(1), not part of the test task: Tile throughput with REALISTIC off. Run it on both commits with the same arguments,
 * BelowNormal on CPUs 16-31, and compare the medians. Generates the same square of tiles around the nearest continent centre
 * in every round on one warm context (production tile size and the TestContexts batch count unless given), and prints a
 * checksum of the cells so both commits are known to do the same work.
 *
 * Arguments: [tilesPerSide=8] [warmupRounds=5] [rounds=15] [seed=0] [batchCount=TestContexts.BATCH_COUNT]
 * System property rtf.gate.quietLock: a file whose first line "HELD" means another session is timing; the harness then
 * refuses to measure (exit code 3).
 */
public final class TileThroughputHarness {
	private TileThroughputHarness() {}

	public static void main(String[] args) throws Exception {
		int side = args.length > 0 ? Integer.parseInt(args[0]) : 8;
		int warmup = args.length > 1 ? Integer.parseInt(args[1]) : 5;
		int rounds = args.length > 2 ? Integer.parseInt(args[2]) : 15;
		int seed = args.length > 3 ? Integer.parseInt(args[3]) : 0;
		int batchCount = args.length > 4 ? Integer.parseInt(args[4]) : TestContexts.BATCH_COUNT;
		if (quietLockHeld()) {
			System.out.println("QUIET.lock is HELD: not measuring");
			System.exit(3);
		}
		TestContexts.bootstrapMinecraft();
		Preset preset = TestContexts.preset();
		GeneratorContext context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, TestContexts.TILE_SIZE,
			(raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion.requiredRadius(preset.filters()) + 15) / 16, batchCount);
		long center = context.generator.getHeightmap().continent().getNearestCenter(0, 0);
		int tileX0 = (PosUtil.unpackLeft(center) >> 4 >> TestContexts.TILE_SIZE) - side / 2;
		int tileZ0 = (PosUtil.unpackRight(center) >> 4 >> TestContexts.TILE_SIZE) - side / 2;
		System.out.printf("commit %s, jdk %s, preset rtf_default, seed %d, %d x %d tiles of %d chunks, batchCount %d, %d processors%n",
			GateGolden.commit(), GateGolden.jdk(), seed, side, side, 1 << TestContexts.TILE_SIZE, batchCount, Runtime.getRuntime().availableProcessors());
		double[] perTile = new double[rounds];
		long checksum = 0;
		for (int round = -warmup; round < rounds; round++) {
			long start = System.nanoTime();
			long sum = CellHashes.FNV_OFFSET;
			for (int dz = 0; dz < side; dz++) {
				for (int dx = 0; dx < side; dx++) {
					try (Tile tile = context.generator.generate(tileX0 + dx, tileZ0 + dz).join()) {
						long[] hash = { sum };
						tile.iterate((cell, x, z) -> hash[0] = CellHashes.mix(hash[0], Float.floatToRawIntBits(cell.height)));
						sum = hash[0];
					}
				}
			}
			double ms = (System.nanoTime() - start) / 1e6 / (side * side);
			if (round == -warmup) {
				checksum = sum;
				System.out.printf("first round %.2f ms per tile (cold), height checksum %016x%n", ms, sum);
			} else if (sum != checksum) {
				throw new IllegalStateException("Tile heights differ between rounds");
			}
			if (round >= 0) {
				perTile[round] = ms;
			}
		}
		context.close();
		double[] sorted = perTile.clone();
		Arrays.sort(sorted);
		System.out.printf("ms per tile over %d rounds: median %.3f, min %.3f, max %.3f, p90 %.3f%n", rounds,
			sorted[rounds / 2], sorted[0], sorted[rounds - 1], sorted[Math.min(rounds - 1, (int) Math.ceil(rounds * 0.9) - 1)]);
		System.out.println("rounds " + Arrays.toString(Arrays.stream(perTile).map(v -> Math.round(v * 1000) / 1000.0).toArray()));
		System.exit(0);
	}

	private static boolean quietLockHeld() throws Exception {
		String lock = System.getProperty("rtf.gate.quietLock");
		if (lock == null || !Files.isRegularFile(Path.of(lock))) {
			return false;
		}
		String first = Files.readAllLines(Path.of(lock), StandardCharsets.UTF_8).stream().findFirst().orElse("").strip();
		return first.equalsIgnoreCase("HELD");
	}
}
