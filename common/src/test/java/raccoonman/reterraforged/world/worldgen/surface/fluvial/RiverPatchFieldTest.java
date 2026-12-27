package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.world.level.block.Block;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class RiverPatchFieldTest {
	@BeforeAll static void start() {
		TestContexts.bootstrapMinecraft();
	}

	@Test void aSmallStreamAndADryScarLoseSingleBlocksAndPairsAcrossChunkEdges() {
		check(RiverMix.RIFFLE, 1);
		check(RiverMix.SCAR, RiverPatchField.SOIL);
	}

	private static void check(RiverMix mix, int field) {
		int size = 96;
		Block[] raw = new Block[size * size], finished = new Block[raw.length];
		for (int left = 0; left < size; left += 16) for (int top = 0; top < size; top += 16) {
			var patches = new RiverPatchField(true);
			for (int i = 0; i < 256; i++) {
				int x = left + (i & 15), z = top + (i >> 4);
				int index = x + z * size;
				x -= size / 2;
				z -= size / 2;
				int draw = field == RiverPatchField.SOIL ? RiverPatches.soil(971, x, z) : RiverPatches.along(971, x, z, field);
				raw[index] = mix.pick(draw, (short) 0);
				finished[index] = patches.paint(mix, (short) 0, 971, x, z, field);
			}
		}
		int singles = 0, pairs = 0;
		int[] steps = {-1, 1, -size, size};
		for (int x = 2; x < size - 2; x++) for (int z = 2; z < size - 2; z++) {
			int i = x + size * z;
			int before = connected(raw, i, steps);
			if (before == 1) singles++;
			if (before == 2) pairs++;
			assertTrue(connected(finished, i, steps) >= 3, mix + " at " + x + "," + z);
		}
		assertTrue(singles > 0 && pairs > 0);
	}

	private static int connected(Block[] blocks, int i, int[] steps) {
		int next = -1;
		for (int d : steps) if (blocks[i] == blocks[i + d]) {
			if (next != -1) return 3;
			next = i + d;
		}
		if (next < 0) return 1;
		for (int d : steps) if (next + d != i && blocks[next + d] == blocks[i]) return 3;
		return 2;
	}
}
