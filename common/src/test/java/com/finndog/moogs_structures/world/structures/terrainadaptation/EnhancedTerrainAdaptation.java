package com.finndog.moogs_structures.world.structures.terrainadaptation;

import java.util.Optional;

public record EnhancedTerrainAdaptation(int getKernelSize, double getBottomOffset, Padding getPadding, Optional<Band> getBand) {
	public int getKernelRadius() {
		return this.getKernelSize / 2;
	}

	public record Padding(int top, int bottom) {}
	public record Band(int top) {}
}
