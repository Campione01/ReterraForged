package com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.adaptations;

public record EnhancedTerrainAdaptation(int getKernelSize, double getBottomOffset, Padding getPadding) {
	public int getKernelRadius() {
		return this.getKernelSize / 2;
	}

	public record Padding(int top, int bottom) {}
}
