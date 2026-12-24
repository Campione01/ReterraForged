package raccoonman.reterraforged.world.worldgen.hydrology.domain;

public record HydrologyBounds(int minX, int minZ, int maxX, int maxZ) {
	public HydrologyBounds {
		if (maxX < minX || maxZ < minZ) {
			throw new IllegalArgumentException("Invalid hydrology bounds");
		}
	}

	public int width() {
		return Math.addExact(Math.subtractExact(this.maxX, this.minX), 1);
	}

	public int height() {
		return Math.addExact(Math.subtractExact(this.maxZ, this.minZ), 1);
	}

	public boolean contains(int x, int z) {
		return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
	}

	public HydrologyBounds expand(int blocks) {
		if (blocks < 0) {
			throw new IllegalArgumentException("Expansion must be non-negative");
		}
		return new HydrologyBounds(
			Math.subtractExact(this.minX, blocks),
			Math.subtractExact(this.minZ, blocks),
			Math.addExact(this.maxX, blocks),
			Math.addExact(this.maxZ, blocks)
		);
	}
}