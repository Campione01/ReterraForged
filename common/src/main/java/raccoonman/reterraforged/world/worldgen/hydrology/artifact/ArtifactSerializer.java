package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public interface ArtifactSerializer<T> {
	byte[] serialize(T value) throws IOException;

	T deserialize(byte[] payload) throws IOException;

	default void writeTo(T value, OutputStream output) throws IOException {
		output.write(this.serialize(value));
	}

	default T readFrom(InputStream input, int payloadLength) throws IOException {
		byte[] payload = input.readNBytes(payloadLength);
		if (payload.length != payloadLength) throw new EOFException("Artifact serializer payload is truncated");
		return this.deserialize(payload);
	}

	default int maximumPayloadBytes() {
		return Integer.MAX_VALUE;
	}
}
