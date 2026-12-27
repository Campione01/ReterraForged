package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;

/** Writes form 1 of the land geometry, a row for every node, as the releases 0.0.9 to 0.0.11 wrote it. Frozen. */
public final class GeodesicNodeRows implements ArtifactSerializer<GeodesicOwnership> {
	private final GeodesicOwnershipCodec reader;

	/** @param reader the codec of this build, by which a store reads back what this one wrote */
	public GeodesicNodeRows(GeodesicOwnershipCodec reader) {
		this.reader = reader;
	}

	@Override
	public byte[] serialize(GeodesicOwnership value) throws IOException {
		return nodeRows(value);
	}

	@Override
	public GeodesicOwnership deserialize(byte[] payload) throws IOException {
		return this.reader.deserialize(payload);
	}

	static byte[] nodeRows(GeodesicOwnership value) throws IOException {
		var region = value.region();
		var seen = value.coarseObservations();
		var bytes = new ByteArrayOutputStream();
		try (var out = new DataOutputStream(bytes)) {
			for (int head : new int[] {0x47454F46, 1, 7}) out.writeInt(head);
			out.writeLong(value.seed()); out.writeUTF(value.presetFingerprint().value()); out.write(value.key().fingerprint().bytes());
			var bounds = region.bounds();
			for (int count : new int[] {bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ(), region.nodeCount(), region.coarseSourceCount(),
				value.ownerCount(), value.isolatedOwner() == null ? -1 : 0, seen.minX(), seen.minZ(), seen.width(), seen.height(), seen.wordCount()}) out.writeInt(count);
			for (int i = 0; i < seen.wordCount(); i++) out.writeLong(seen.word(i));
			for (var owner : value.owners()) {
				byte[] descriptor = new DomainArtifactSerializer().serialize(owner);
				out.writeInt(descriptor.length); out.write(descriptor);
			}
			for (int i = 0; i < region.coarseSourceCount(); i++) { out.writeLong(region.coarseSource(i)); out.writeInt(value.sourceOwnerOrdinal(i)); }
			for (int i = 0; i < region.nodeCount(); i++) {
				out.writeLong(region.node(i)); out.writeInt(region.sourceOrdinalAtNode(i)); out.writeInt(region.distanceStepsAtNode(i));
			}
		}
		return bytes.toByteArray();
	}
}
