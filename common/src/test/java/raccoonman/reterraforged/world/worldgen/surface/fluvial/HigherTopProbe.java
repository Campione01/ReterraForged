package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DrawnLoop;

/** Production biome and noise fills with the same preset on both sides of the height choice. */
public final class HigherTopProbe {
	private static final int OLD = 1024, TOP = 1216;
	private static final BlockPos SUMMIT = new BlockPos(-170856, 0, -696);

	public static void main(String[] args) throws Exception {
		PrintStream report = System.out;
		TestContexts.bootstrapMinecraft();
		NoiseRowsProbe.registerFunctions();
		var vanilla = VanillaRegistries.createLookup();
		var original = TestContexts.withRules(read("RTF_OWNER_PRESET"), WorldRules.LARGE_LANDMASSES);
		var chosen = withAir(read("RTF_HEIGHT_1216"));
		var x = TestContexts.withRules(read("RTF_HEIGHT_PRESET"), WorldRules.LARGE_LANDMASSES);
		var higher = withAir(x);
		for (int seed : new int[]{42, 22}) {
			compare("owner", original, chosen, seed, vanilla, report);
			compare("X", x, higher, seed, vanilla, report);
		}
	}

	private static Preset withAir(Preset preset) {
		var saved = TestContexts.withRules(preset.copy(), WorldRules.EXTRA_AIR);
		saved.world().properties.airSections = 12;
		return saved;
	}

	private static Preset read(String name) throws IOException {
		var json = JsonParser.parseString(Files.readString(Path.of(System.getenv(name))));
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}

	private static void compare(String name, Preset old, Preset raised, int seed, HolderLookup.Provider vanilla, PrintStream report)
			throws ReflectiveOperationException {
		try (var river = DrawnLoop.reader(true, true)) {
			// The same decided channel on both sides, without preparing a landmass.
			var island = new RealisticFluvialOverlay.Island(river, 0, 0, 127, 127);
			var overlay = new RealisticFluvialOverlay(List.of(island), 256);
			var binding = new FluvialWorldBinding.Result(overlay, null);
			old = old.copy();
			raised = raised.copy();
			if (seed == 42) old.rivers().hydrologyMode = raised.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			var low = new NoiseRowsProbe(old, seed, vanilla, binding);
			var high = new NoiseRowsProbe(raised, seed, vanilla, binding);
			try {
				if (seed == 42) {
					column(low, high, new ChunkPos(30410 >> 4, 17822 >> 4), false);
					column(low, high, new ChunkPos(27205 >> 4, 7455 >> 4), false);
					int wet = column(low, high, new ChunkPos(0, 3), true);
					assertTrue(wet > 0, "the reference channel needs wet columns");
					report.printf("HEIGHT_WORLD %s seed=42 chunks=3 wet=%d%n", name, wet);
				} else {
					int cut = column(low, high, new ChunkPos(SUMMIT), false);
					assertTrue(cut > 0, "the added rows must continue a column cut at the old roof");
					report.printf("HEIGHT_WORLD %s seed=22 x=%d z=%d cutColumns=%d%n", name, SUMMIT.getX(), SUMMIT.getZ(), cut);
				}
			} finally {
				state(low).closeGeneratorContext();
				state(high).closeGeneratorContext();
			}
		}
	}

	private static RTFRandomState state(NoiseRowsProbe probe) {
		return (RTFRandomState) (Object) probe.randomState;
	}

	private static ProtoChunk fill(NoiseRowsProbe probe, ChunkPos pos, boolean river) {
		var chunk = probe.fill(pos, DensityFunctions.BeardifierMarker.INSTANCE, true);
		chunk.setPersistedStatus(ChunkStatus.NOISE);
		if (river) {
			var manager = new BiomeManager(chunk::getNoiseBiome, BiomeManager.obfuscateSeed(42L));
			FluvialWaterPlacement.place(chunk, manager, state(probe).generatorContext(), Blocks.STONE.defaultBlockState(), probe.randomState);
		}
		return chunk;
	}

	private static int column(NoiseRowsProbe low, NoiseRowsProbe high, ChunkPos pos, boolean river) {
		var a = fill(low, pos, river);
		var b = fill(high, pos, river);
		assertEquals(OLD, a.getMaxBuildHeight());
		assertEquals(TOP, b.getMaxBuildHeight());
		assertEquals(a.getMinBuildHeight(), b.getMinBuildHeight());
		var first = state(low).generatorContext().cache.provideAtChunk(pos.x, pos.z);
		var second = state(high).generatorContext().cache.provideAtChunk(pos.x, pos.z);
		var before = new Cell();
		var after = new Cell();
		var point = new BlockPos.MutableBlockPos();
		int wet = 0;
		for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
			for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
				first.read(x, z, before);
				second.read(x, z, after);
				assertEquals(Float.floatToRawIntBits(before.height), Float.floatToRawIntBits(after.height));
				assertEquals(before.fluvialLandform, after.fluvialLandform);
				assertEquals(before.fluvialWaterLevel, after.fluvialWaterLevel);
				if (before.fluvialWaterLevel > 0) wet++;
				for (int y = a.getMinBuildHeight(); y < OLD; y++) {
					point.set(x, y, z);
					var block = a.getBlockState(point);
					if (block != b.getBlockState(point)) assertEquals(block, b.getBlockState(point), point.toString());
					if (((x | y | z) & 3) == 0) {
						assertEquals(a.getNoiseBiome(x >> 2, y >> 2, z >> 2).unwrapKey(), b.getNoiseBiome(x >> 2, y >> 2, z >> 2).unwrapKey());
					}
				}
			}
		}
		if (!pos.equals(new ChunkPos(SUMMIT))) return wet;
		// A cavity crosses the old roof at the survey point. Check the cut on the whole summit.
		int sx = SUMMIT.getX() & 15, sz = SUMMIT.getZ() & 15;
		int lowY = a.getHeight(Heightmap.Types.WORLD_SURFACE_WG, sx, sz);
		int peak = b.getHeight(Heightmap.Types.WORLD_SURFACE_WG, sx, sz);
		assertTrue(peak >= OLD && peak < TOP - 1, "summit Y " + peak);
		assertEquals((int) (second.lookup(SUMMIT.getX(), SUMMIT.getZ()).height * 256), peak);
		assertEquals(lowY, highestBelow(b, SUMMIT.getX(), SUMMIT.getZ(), OLD));
		int cut = 0;
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				int y = b.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
				assertTrue(y < TOP - 1);
				if (a.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) == OLD - 1 && y >= OLD) cut++;
				for (int j = y + 1; j < TOP; j++) {
					assertTrue(b.getBlockState(point.set(pos.getMinBlockX() + x, j, pos.getMinBlockZ() + z)).isAir());
				}
			}
		}
		return cut;
	}

	private static int highestBelow(ProtoChunk chunk, int x, int z, int limit) {
		var point = new BlockPos.MutableBlockPos();
		for (int y = limit - 1; y >= chunk.getMinBuildHeight(); y--) {
			if (!chunk.getBlockState(point.set(x, y, z)).isAir()) return y;
		}
		return chunk.getMinBuildHeight() - 1;
	}
}
