package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.Deflater;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Writes the vectors as the producers 21 to 27 did, with the block rows among the other facts. Reads them as this build does. */
public final class OlderVectors implements ArtifactSerializer<AdaptiveSegments.Value> {
	static final OlderVectors CODEC = new OlderVectors();

	private OlderVectors() {
	}

	/** Stores the vectors of a form under these keys. */
	public static void write(HydrologyArtifactStore store, StoredFormFiles.Written keys, String domainId, StoredForm form) throws IOException {
		store.write(keys.vectors(), new AdaptiveSegments.Value(StoredFormFiles.chunkedArrays(domainId, keys.raster().fingerprint(), form), form.adaptiveFacts()),
			CODEC, CompressionCodec.DEFLATE);
	}

	@Override
	public byte[] serialize(AdaptiveSegments.Value value) throws IOException {
		var bytes = new ByteArrayOutputStream();
		this.writeTo(value, bytes);
		return bytes.toByteArray();
	}

	@Override
	public void writeTo(AdaptiveSegments.Value value, OutputStream stream) throws IOException {
		var out = new DataOutputStream(stream);
		byte[] facts = value.facts().isEmpty() ? new byte[0] : value.facts().encode();
		int pages = Math.ceilDiv(facts.length, AdaptiveSegments.PAGE);
		new VectorsArtifactSerializer().writeArrays(value.vectors(), out, pages == 0 ? 0 : 1 + pages);
		if (pages == 0) return;
		out.writeUTF(AdaptiveSegments.SIZE);
		out.writeByte(VectorsArtifactSerializer.Type.LONG.id);
		out.writeInt(1);
		out.writeLong(facts.length);
		byte[] packed = new byte[AdaptiveSegments.MAX_ENCODED];
		for (int page = 0; page < pages; page++) {
			int from = page * AdaptiveSegments.PAGE, length = 0;
			var codec = new Deflater(Deflater.BEST_SPEED);
			try {
				codec.setInput(facts, from, Math.min(AdaptiveSegments.PAGE, facts.length - from));
				codec.finish();
				while (!codec.finished()) length += codec.deflate(packed, length, packed.length - length);
			} finally {
				codec.end();
			}
			AdaptiveSegments.writeFrame(out, page, packed, 0, length);
		}
	}

	@Override
	public AdaptiveSegments.Value deserialize(byte[] payload) throws IOException {
		return AdaptiveSegments.CURRENT.deserialize(payload);
	}

	@Override
	public AdaptiveSegments.Value readFrom(InputStream input, int payloadLength) throws IOException {
		return AdaptiveSegments.CURRENT.readFrom(input, payloadLength);
	}
}
