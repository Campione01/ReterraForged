package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendDecision;

/** Counts and elapsed times, independent of the persisted identity. */
public record IslandReport(String domainId, PreparationLattice lattice, int landNodes, int excludedNodes, int ownedNodes,
	int unitsPerNormalized, double seaLevel, HydrologyBackendDecision backend, ArtifactFingerprint inputContentHash,
	ArtifactFingerprint storedFormHash, long sampleMillis, long solveMillis, long writeMillis, long verifyMillis,
	long rasterBytes, long vectorsBytes, int growthSteps, long coverageMillis, long isletDiscoveryMillis,
	long resolveGeodesicMillis, long geodesicMillis) {
	public IslandReport(String domainId, PreparationLattice lattice, int landNodes, int excludedNodes, int ownedNodes,
		int unitsPerNormalized, double seaLevel, HydrologyBackendDecision backend, ArtifactFingerprint inputContentHash,
		ArtifactFingerprint storedFormHash, long sampleMillis, long solveMillis, long writeMillis, long verifyMillis,
		long rasterBytes, long vectorsBytes, int growthSteps, long coverageMillis, long isletDiscoveryMillis) {
		this(domainId, lattice, landNodes, excludedNodes, ownedNodes, unitsPerNormalized, seaLevel, backend, inputContentHash,
			storedFormHash, sampleMillis, solveMillis, writeMillis, verifyMillis, rasterBytes, vectorsBytes, growthSteps,
			coverageMillis, isletDiscoveryMillis, 0, 0);
	}
	public IslandReport(String domainId, PreparationLattice lattice, int landNodes, int excludedNodes, int ownedNodes,
		int unitsPerNormalized, double seaLevel, HydrologyBackendDecision backend, ArtifactFingerprint inputContentHash,
		ArtifactFingerprint storedFormHash, long sampleMillis, long solveMillis, long writeMillis, long verifyMillis,
		long rasterBytes, long vectorsBytes, int growthSteps) {
		this(domainId, lattice, landNodes, excludedNodes, ownedNodes, unitsPerNormalized, seaLevel, backend, inputContentHash,
			storedFormHash, sampleMillis, solveMillis, writeMillis, verifyMillis, rasterBytes, vectorsBytes, growthSteps, 0, 0);
	}
	public IslandReport(String domainId, PreparationLattice lattice, int landNodes, int excludedNodes, int ownedNodes,
		int unitsPerNormalized, double seaLevel, HydrologyBackendDecision backend, ArtifactFingerprint inputContentHash,
		ArtifactFingerprint storedFormHash, long sampleMillis, long solveMillis, long writeMillis, long verifyMillis,
		long rasterBytes, long vectorsBytes) {
		this(domainId, lattice, landNodes, excludedNodes, ownedNodes, unitsPerNormalized, seaLevel, backend, inputContentHash,
			storedFormHash, sampleMillis, solveMillis, writeMillis, verifyMillis, rasterBytes, vectorsBytes, 0, 0, 0);
	}
}
