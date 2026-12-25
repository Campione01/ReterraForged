package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;

/** Immutable world binding of a complete geodesic region. It holds no sampler, context, cancellation token or clock. */
public final class GeodesicOwnership {
	public static final int RULE_VERSION = 6;
	private static final long NEAREST_WORKSPACE_BYTES = 8L << 20;
	private final long seed;
	private final IslandDomainFingerprint presetFingerprint;
	private final GeodesicLandRegion region;
	private final List<HydrologyDomainDescriptor> owners;
	private final int[] sourceOwners;
	private final @Nullable HydrologyDomainDescriptor isolatedOwner;
	private final @Nullable FineLandComponents.ClosedIslet islet;
	private final CoarseLandObservations observations;
	private final ArtifactKey key;
	private final long bindingBytes;

	private GeodesicOwnership(long seed, IslandDomainFingerprint fingerprint, GeodesicLandRegion region,
		List<HydrologyDomainDescriptor> owners, int[] sourceOwners, @Nullable HydrologyDomainDescriptor isolatedOwner,
		@Nullable FineLandComponents.ClosedIslet islet, CoarseLandObservations observations, ArtifactKey key, long bindingBytes) {
		this.seed = seed; this.presetFingerprint = fingerprint; this.region = region; this.owners = owners; this.sourceOwners = sourceOwners;
		this.isolatedOwner = isolatedOwner; this.islet = islet; this.observations = observations; this.key = key; this.bindingBytes = bindingBytes;
	}

	public long seed() { return this.seed; }
	public IslandDomainFingerprint presetFingerprint() { return this.presetFingerprint; }
	public GeodesicLandRegion region() { return this.region; }
	public List<HydrologyDomainDescriptor> owners() { return this.owners; }
	public int ownerCount() { return this.owners.size(); }
	public HydrologyDomainDescriptor owner(int ordinal) { return this.owners.get(ordinal); }
	public int sourceOwnerOrdinal(int sourceIndex) { return this.sourceOwners[sourceIndex]; }
	public @Nullable HydrologyDomainDescriptor isolatedOwner() { return this.isolatedOwner; }
	public @Nullable FineLandComponents.ClosedIslet islet() { return this.islet; }
	public CoarseLandObservations coarseObservations() { return this.observations; }
	public ArtifactKey key() { return this.key; }
	public long retainedBytes() { return this.region.retainedBytes() + this.bindingBytes; }
	long bindingBytes() { return this.bindingBytes; }

	public @Nullable HydrologyDomainDescriptor ownerAtFine(int gridX, int gridZ) {
		int index = this.region.indexOfFine(gridX, gridZ);
		return index < 0 ? null : ownerAtNode(index);
	}
	public @Nullable HydrologyDomainDescriptor ownerAtNode(int fineNodeIndex) {
		Objects.checkIndex(fineNodeIndex, this.region.nodeCount());
		if (this.sourceOwners.length == 0) return this.isolatedOwner;
		return this.owners.get(this.sourceOwners[this.region.sourceOrdinalAtNode(fineNodeIndex)]);
	}

	/**
	 * Structural restore without world sampling. The already restored region supplies its validated label/distance certificate;
	 * descriptors must partition its sources exactly. Source-free D7 attachment is checked against the complete observations.
	 * The callback receives a conservative standalone ownership workspace, including supplied immutable inputs.
	 */
	public static GeodesicOwnership restore(long seed, IslandDomainFingerprint fingerprint, GeodesicLandRegion region,
		List<HydrologyDomainDescriptor> owners, IntUnaryOperator sourceOwnerOrdinal, @Nullable HydrologyDomainDescriptor isolatedOwner,
		CoarseLandObservations observations, LongConsumer requireBytes) {
		return make(seed, fingerprint, region, owners, sourceOwnerOrdinal, isolatedOwner, observations, null, true, () -> false, requireBytes);
	}

	static GeodesicOwnership completed(long seed, IslandDomainFingerprint fingerprint, GeodesicLandRegion region,
		List<HydrologyDomainDescriptor> owners, int[] sourceOwners, @Nullable HydrologyDomainDescriptor isolatedOwner,
		CoarseLandObservations observations, @Nullable FineLandComponents.CoarseMatch match, BooleanSupplier cancelled, LongConsumer requireBytes) {
		if (sourceOwners.length != region.coarseSourceCount()) throw malformed("wrong source table length");
		return make(seed, fingerprint, region, owners, i -> sourceOwners[i], isolatedOwner, observations, match, false, cancelled, requireBytes);
	}

	private static GeodesicOwnership make(long seed, IslandDomainFingerprint fingerprint, GeodesicLandRegion region,
		List<HydrologyDomainDescriptor> supplied, IntUnaryOperator sourceAt, @Nullable HydrologyDomainDescriptor isolated,
		CoarseLandObservations observations, @Nullable FineLandComponents.CoarseMatch knownMatch, boolean restored,
		BooleanSupplier cancelled, LongConsumer requireBytes) {
		Objects.requireNonNull(fingerprint); Objects.requireNonNull(region); Objects.requireNonNull(supplied);
		Objects.requireNonNull(sourceAt); Objects.requireNonNull(observations); Objects.requireNonNull(requireBytes);
		observations.requireCoverage(region.bounds());
		int sources = region.coarseSourceCount();
		if (sources == 0 ? supplied.size() > 1 : supplied.isEmpty() || supplied.size() > sources || isolated != null) throw malformed("invalid owner count or isolated owner");
		long maskBound = sources > 0 ? sources : isolated != null && isolated.canonicalKind().orElse(null) == LandmassKind.COARSE
			? CanonicalLandmassResolver.Limits.PRODUCTION.maxClassifiedNodes() : region.nodeCount();
		long workspace = region.retainedBytes() + observations.retainedBytes() + 65_792L + 4L * sources + 512L * supplied.size() + 16L * maskBound;
		requireBytes.accept(workspace + (sources == 0 ? NEAREST_WORKSPACE_BYTES : 0));
		var owners = List.copyOf(supplied);
		int[] sourceOwners = new int[sources];
		for (int i = 0; i < sources; i++) {
			if ((i & 1023) == 0) check(cancelled);
			int ordinal = sourceOwners[i] = sourceAt.applyAsInt(i);
			if (ordinal < 0 || ordinal >= owners.size()) throw malformed("invalid source-owner ordinal");
			long source = region.coarseSource(i);
			if (observations.sample(x(source), z(source)) != 1) throw malformed("source is not observed coarse LAND");
		}
		var masks = new ArrayList<long[]>(owners.size());
		long bindingBytes = 256L + 4L * sources + observations.retainedBytes();
		int sourceNodes = 0;
		for (int owner = 0; owner < owners.size(); owner++) {
			check(cancelled);
			HydrologyDomainDescriptor descriptor = owners.get(owner);
			long[] mask = requireDescriptor(seed, fingerprint, descriptor);
			masks.add(mask);
			bindingBytes += 512L + 8L * mask.length;
			if (owner > 0 && compareAnchors(owners.get(owner - 1), descriptor) >= 0) throw malformed("owner order is not signed canonical order");
			if (sources > 0) {
				if (descriptor.canonicalKind().orElseThrow() != LandmassKind.COARSE) throw malformed("a sourced region has a fine-only owner");
				for (long node : mask) {
					int source = sourceIndex(region, node);
					if (source < 0 || sourceOwners[source] != owner) throw malformed("owner mask does not partition the region sources");
				}
				sourceNodes = Math.addExact(sourceNodes, mask.length);
			}
		}
		if (sources > 0 && sourceNodes != sources) throw malformed("source partition is incomplete");
		FineLandComponents.ClosedIslet islet = null;
		HydrologyDomainDescriptor isolatedOwner = null;
		if (sources == 0) {
			var match = restored ? nearestIsletSource(region, observations, cancelled) : knownMatch;
			islet = FineLandComponents.ClosedIslet.fromRegion(region, match);
			if (islet.disposition() == FineLandComponents.Disposition.UNOWNED) {
				if (isolated != null || !owners.isEmpty()) throw malformed("unowned islet names an owner");
			} else {
				if (isolated == null || owners.size() != 1 || !isolated.id().equals(owners.getFirst().id())
					|| isolated.contentHash() != owners.getFirst().contentHash()) throw malformed("isolated owner is not the singleton owner");
				isolatedOwner = owners.getFirst();
				if (match != null) {
					if (isolatedOwner.canonicalKind().orElseThrow() != LandmassKind.COARSE
						|| !isolatedOwner.containsCoarseLand(x(match.site()) * CoarseLandObservations.SPACING, z(match.site()) * CoarseLandObservations.SPACING)) {
						throw malformed("attached owner does not contain the component-nearest coarse site");
					}
				} else {
					if (isolatedOwner.canonicalKind().orElseThrow() != LandmassKind.FINE_ONLY || masks.getFirst().length != region.nodeCount()) {
						throw malformed("fine-only owner does not cover the complete region");
					}
					for (int i = 0; i < region.nodeCount(); i++) if (masks.getFirst()[i] != region.node(i)) throw malformed("fine-only owner mask differs");
				}
			}
		}
		check(cancelled);
		ArtifactKey key = key(seed, fingerprint, region, owners, masks, sourceOwners, isolatedOwner, islet, observations, cancelled);
		return new GeodesicOwnership(seed, fingerprint, region, owners, sourceOwners, isolatedOwner, islet, observations, key, bindingBytes);
	}

	static FineLandComponents.CoarseMatch nearestIsletSource(GeodesicLandRegion region, CoarseLandObservations observations, BooleanSupplier cancelled) {
		if (observations.landCount() == 0) return null;
		TerrainSurfaceSampler observed = (bx, bz, sample) -> {
			int value = observations.sample(bx / CoarseLandObservations.SPACING, bz / CoarseLandObservations.SPACING);
			if (value < 0) throw malformed("nearest-source query left complete observations");
			sample.set(value, value, .25F, .5F, 0, 0);
		};
		var nearest = new NearestCoarseLand(CoarseLandObservations.SPACING, observed, cancelled);
		FineLandComponents.CoarseMatch best = null;
		for (int i = 0; i < region.nodeCount(); i++) {
			if ((i & 1023) == 0) check(cancelled);
			long node = region.node(i);
			int bx = x(node) * GeodesicLandRegion.FINE_SPACING, bz = z(node) * GeodesicLandRegion.FINE_SPACING;
			var candidate = nearest.nearestWithin(bx, bz, FineLandComponents.ATTACHMENT_RADIUS);
			if (candidate.isEmpty()) continue;
			long source = candidate.getAsLong(), dx = (long) x(source) * CoarseLandObservations.SPACING - bx, dz = (long) z(source) * CoarseLandObservations.SPACING - bz;
			long square = dx * dx + dz * dz;
			if (FineLandComponents.nearer(source, square, best)) best = new FineLandComponents.CoarseMatch(source, square);
		}
		return best;
	}

	static int sourceIndex(GeodesicLandRegion region, long source) {
		int low = 0, high = region.coarseSourceCount() - 1;
		while (low <= high) {
			int mid = (low + high) >>> 1, compared = NearestCoarseLand.compareSigned(region.coarseSource(mid), source);
			if (compared == 0) return mid;
			if (compared < 0) low = mid + 1; else high = mid - 1;
		}
		return -1;
	}

	static long[] requireDescriptor(long seed, IslandDomainFingerprint fingerprint, HydrologyDomainDescriptor d) {
		Objects.requireNonNull(d);
		LandmassKind kind = d.canonicalKind().orElseThrow(() -> malformed("unsupported descriptor kind"));
		if (d.seed() != seed || !d.presetFingerprint().equals(fingerprint) || d.refinementSpacing() != 16 || d.oceanGuardCells() != 2
			|| !d.id().equals(HydrologyDomainId.create(seed, fingerprint, d.canonicalAnchorX(), d.canonicalAnchorZ(), d.algorithmVersion()))) throw malformed("descriptor world or identity mismatch");
		long[] mask = d.coarseLandMask(), coast = d.coastline(), outlets = d.outletBoundary();
		if (mask.length == 0 || mask.length > (kind == LandmassKind.FINE_ONLY ? CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes()
			: CanonicalLandmassResolver.Limits.PRODUCTION.maxClassifiedNodes()) || coast.length != 0 || outlets.length != 0) throw malformed("invalid canonical mask");
		long canonical = mask[0];
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (int i = 0; i < mask.length; i++) {
			long node = mask[i], bx = (long) x(node) * kind.spacing(), bz = (long) z(node) * kind.spacing();
			if (i > 0 && mask[i - 1] >= node || bx < Integer.MIN_VALUE || bx > Integer.MAX_VALUE || bz < Integer.MIN_VALUE || bz > Integer.MAX_VALUE) throw malformed("invalid descriptor node order or coordinate");
			if (NearestCoarseLand.compareSigned(node, canonical) < 0) canonical = node;
			minX = Math.min(minX, (int) bx); minZ = Math.min(minZ, (int) bz); maxX = Math.max(maxX, (int) bx); maxZ = Math.max(maxZ, (int) bz);
		}
		if ((long) x(canonical) * kind.spacing() != d.canonicalAnchorX() || (long) z(canonical) * kind.spacing() != d.canonicalAnchorZ()) throw malformed("descriptor anchor is not signed minimum");
		var exact = new HydrologyBounds(minX, minZ, maxX, maxZ);
		int extent = CanonicalLandmassResolver.Limits.PRODUCTION.maxExtentBlocks();
		if ((long) maxX - minX > extent || (long) maxZ - minZ > extent) throw malformed("descriptor exceeds fixed world extent");
		try {
			var land = kind == LandmassKind.COARSE ? exact.expand(kind.spacing()) : exact;
			if (!land.equals(d.landBounds()) || !land.expand(2 * kind.spacing()).equals(d.samplingBounds())
				|| d.contentHash() != HydrologyDomainIntegrity.hash(seed, fingerprint.value(), d.algorithmVersion(), d.canonicalAnchorX(), d.canonicalAnchorZ(),
					d.landBounds(), d.samplingBounds(), d.coarseSpacing(), d.refinementSpacing(), d.oceanGuardCells(), mask, coast, outlets)) throw malformed("descriptor bounds or content hash mismatch");
		} catch (ArithmeticException unrepresentable) { throw malformed("unrepresentable descriptor bounds"); }
		return mask;
	}

	GeodesicOwnership withRegion(GeodesicLandRegion shared) {
		if (shared == this.region) return this;
		var sharedIslet = this.islet == null ? null : FineLandComponents.ClosedIslet.fromRegion(shared, this.islet.nearestMatch().orElse(null));
		return new GeodesicOwnership(this.seed, this.presetFingerprint, shared, this.owners, this.sourceOwners, this.isolatedOwner, sharedIslet,
			this.observations, this.key, this.bindingBytes);
	}

	private static ArtifactKey key(long seed, IslandDomainFingerprint fingerprint, GeodesicLandRegion region, List<HydrologyDomainDescriptor> owners,
		List<long[]> masks, int[] sourceOwners, @Nullable HydrologyDomainDescriptor isolated, @Nullable FineLandComponents.ClosedIslet islet,
		CoarseLandObservations observations, BooleanSupplier cancelled) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			try (var out = new DataOutputStream(new BufferedOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest), 64 * 1024))) {
				out.writeInt(RULE_VERSION); out.writeLong(seed); out.writeUTF(fingerprint.value());
				out.writeInt(region.nodeCount()); out.writeInt(region.coarseSourceCount());
				for (int i = 0; i < region.coarseSourceCount(); i++) { out.writeLong(region.coarseSource(i)); out.writeInt(sourceOwners[i]); }
				for (int i = 0; i < region.nodeCount(); i++) {
					if ((i & 1023) == 0) check(cancelled);
					out.writeLong(region.node(i)); out.writeInt(region.sourceOrdinalAtNode(i)); out.writeInt(region.distanceStepsAtNode(i));
				}
				out.writeInt(owners.size());
				for (int i = 0; i < owners.size(); i++) {
					var d = owners.get(i);
					out.writeUTF(d.id().value()); out.writeLong(d.seed()); out.writeUTF(d.presetFingerprint().value()); out.writeInt(d.algorithmVersion());
					out.writeInt(d.canonicalAnchorX()); out.writeInt(d.canonicalAnchorZ()); writeBounds(out, d.landBounds()); writeBounds(out, d.samplingBounds());
					out.writeInt(d.coarseSpacing()); out.writeInt(d.refinementSpacing()); out.writeInt(d.oceanGuardCells());
					out.writeInt(masks.get(i).length); for (long node : masks.get(i)) out.writeLong(node);
					out.writeInt(0); out.writeInt(0); out.writeLong(d.contentHash());
				}
				out.writeBoolean(isolated != null); if (isolated != null) out.writeUTF(isolated.id().value());
				var nearest = islet == null ? null : islet.nearestMatch().orElse(null);
				out.writeBoolean(nearest != null); if (nearest != null) { out.writeLong(nearest.site()); out.writeLong(nearest.distanceSquared()); }
				out.writeInt(observations.minX()); out.writeInt(observations.minZ()); out.writeInt(observations.width()); out.writeInt(observations.height());
				out.writeInt(observations.wordCount()); for (int i = 0; i < observations.wordCount(); i++) out.writeLong(observations.word(i));
			}
			return new ArtifactKey(ArtifactKind.DOMAIN, RULE_VERSION, ArtifactFingerprint.ofBytes(digest.digest()));
		} catch (IOException | NoSuchAlgorithmException impossible) { throw new IllegalStateException("Cannot hash geodesic ownership", impossible); }
	}
	private static void writeBounds(DataOutputStream out, HydrologyBounds b) throws IOException { out.writeInt(b.minX()); out.writeInt(b.minZ()); out.writeInt(b.maxX()); out.writeInt(b.maxZ()); }
	private static int compareAnchors(HydrologyDomainDescriptor a, HydrologyDomainDescriptor b) {
		int x = Integer.compare(a.canonicalAnchorX(), b.canonicalAnchorX()); return x != 0 ? x : Integer.compare(a.canonicalAnchorZ(), b.canonicalAnchorZ());
	}
	private static int x(long node) { return HydrologyDomainDescriptor.unpackX(node); }
	private static int z(long node) { return HydrologyDomainDescriptor.unpackZ(node); }
	private static void check(BooleanSupplier cancelled) { if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Geodesic ownership cancelled"); }
	private static IllegalArgumentException malformed(String detail) { return new IllegalArgumentException("Invalid geodesic ownership: " + detail); }
}
