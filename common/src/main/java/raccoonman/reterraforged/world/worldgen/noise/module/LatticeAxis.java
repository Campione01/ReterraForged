package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

final class LatticeAxis {
	private LatticeAxis() {}

	static int index(float coordinate) {
		// The legacy floor subtracts one even at negative integers, including -2^31.
		if (Math.abs(coordinate) < 0x1p31F) return NoiseUtil.floor(coordinate);
		// At 2^55 the spacing of adjacent floats is already the entire 32-bit hash period.
		return Math.abs(coordinate) < 0x1p55F ? (int) (long) coordinate : 0;
	}

	static float offset(float coordinate, int index) {
		return Math.abs(coordinate) < 0x1p31F ? coordinate - index : 0.0F;
	}

	static int round(float coordinate) {
		// Beyond the signed range a float is already integral.
		return Math.abs(coordinate) < 0x1p31F ? NoiseUtil.round(coordinate) : index(coordinate);
	}
}
