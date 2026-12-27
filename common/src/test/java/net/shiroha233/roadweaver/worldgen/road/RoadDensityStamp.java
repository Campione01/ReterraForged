package net.shiroha233.roadweaver.worldgen.road;

public record RoadDensityStamp(int height) {
	public boolean isEmpty() {
		return this.height == 0;
	}

	public int targetY(int x, int z) {
		return this.height - (15 - x) - (15 - z);
	}
}
