package com.terraformersmc.biolith.impl.biome;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/** Stands in for the class of Biolith, with the members that RTF reads. The same holds for its neighbours. */
public abstract class DimensionBiomePlacement {
	public static final ResourceKey<Biome> VANILLA_PLACEHOLDER = ResourceKey.create(Registries.BIOME, ResourceLocation.parse("biolith:vanilla"));

	protected final Collection<PlacementRequest> placementRequests = new ArrayList<>();
	protected final Collection<RemovalRequest> removalRequests = new ArrayList<>();
	protected final HashMap<ResourceKey<Biome>, ReplacementRequestSet> replacementRequests = new HashMap<>();
	protected final HashMap<ResourceKey<Biome>, SubBiomeRequestSet> subBiomeRequests = new HashMap<>();

	public void addPlacement(ResourceKey<Biome> biome, Climate.ParameterPoint point) {
		this.placementRequests.add(new PlacementRequest(point, biome));
	}

	public void addRemoval(ResourceKey<Biome> biome) {
		this.removalRequests.add(new RemovalRequest(biome));
	}

	public void addReplacement(ResourceKey<Biome> target, ResourceKey<Biome> biome, double rate) {
		this.replacementRequests.computeIfAbsent(target, key -> new ReplacementRequestSet()).requests.add(new ReplacementRequest(biome, rate));
	}

	public void addSubBiome(ResourceKey<Biome> target, ResourceKey<Biome> biome) {
		this.subBiomeRequests.computeIfAbsent(target, key -> new SubBiomeRequestSet()).requests.add(new SubBiomeRequest(biome));
	}

	public record PlacementRequest(Climate.ParameterPoint hypercube, ResourceKey<Biome> biome) {
	}

	public record RemovalRequest(ResourceKey<Biome> biome) {
	}

	public record ReplacementRequest(ResourceKey<Biome> biome, double rate) {
	}

	public static class ReplacementRequestSet {
		List<ReplacementRequest> requests = new ArrayList<>();
	}

	public record SubBiomeRequest(ResourceKey<Biome> biome) {
	}

	public static class SubBiomeRequestSet {
		List<SubBiomeRequest> requests = new ArrayList<>();
	}
}
