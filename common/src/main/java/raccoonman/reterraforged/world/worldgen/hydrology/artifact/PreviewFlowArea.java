package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationLattice;

/** Optional READY-preview copy of the solve's runoff-weighted upstream area, in block². */
public final class PreviewFlowArea {
	private static final int VERSION = 1;
	private static final int HEADER_BYTES = 5 * Integer.BYTES;
	private static final int MAX_NODES = 24 << 20;
	private final int originX, originZ, spacing, width, height;
	private final float[] area;

	/** Takes the completed solver array after routing has stopped mutating it. */
	public PreviewFlowArea(PreparationLattice lattice, float[] area) {
		this(lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height(), area);
	}

	private PreviewFlowArea(int originX, int originZ, int spacing, int width, int height, float[] area) {
		if (spacing <= 0 || nodes(width, height) != area.length) throw new IllegalArgumentException("Invalid preview flow lattice");
		this.originX = originX;
		this.originZ = originZ;
		this.spacing = spacing;
		this.width = width;
		this.height = height;
		this.area = area;
	}

	public float at(int x, int z) {
		long u = Math.floorDiv((long) x - this.originX + this.spacing / 2, this.spacing);
		long v = Math.floorDiv((long) z - this.originZ + this.spacing / 2, this.spacing);
		if (u < 0 || v < 0 || u >= this.width || v >= this.height) return Float.NaN;
		float value = this.area[(int) (v * this.width + u)];
		return Float.isFinite(value) && value >= 0 ? value : Float.NaN;
	}

	public static ArtifactKey key(ArtifactKey raster) {
		return new ArtifactKey(ArtifactKind.FLOW_CORE, VERSION,
			HydrologyArtifactFingerprints.layer("ready-preview-runoff-area", VERSION, raster.fingerprint().value()));
	}

	public static @Nullable PreviewFlowArea read(HydrologyArtifactStore store, ArtifactKey raster) {
		return store.read(key(raster), CODEC).orElse(null);
	}

	private static int nodes(int width, int height) {
		long cells = (long) width * height;
		if (width < 1 || height < 1 || cells > MAX_NODES) throw new IllegalArgumentException("Invalid preview flow size");
		return (int) cells;
	}

	private static final ArtifactSerializer<PreviewFlowArea> CODEC = new ArtifactSerializer<>() {
		@Override public int maximumPayloadBytes() { return HEADER_BYTES + Float.BYTES * MAX_NODES; }

		@Override public byte[] serialize(PreviewFlowArea value) throws IOException {
			var bytes = new ByteArrayOutputStream();
			this.writeTo(value, bytes);
			return bytes.toByteArray();
		}

		@Override public PreviewFlowArea deserialize(byte[] data) throws IOException {
			return this.readFrom(new ByteArrayInputStream(data), data.length);
		}

		@Override public void writeTo(PreviewFlowArea value, OutputStream stream) throws IOException {
			var out = new DataOutputStream(stream);
			out.writeInt(value.originX);
			out.writeInt(value.originZ);
			out.writeInt(value.spacing);
			out.writeInt(value.width);
			out.writeInt(value.height);
			for (float area : value.area) out.writeFloat(area);
		}

		@Override public PreviewFlowArea readFrom(InputStream stream, int bytes) throws IOException {
			if (bytes < HEADER_BYTES) throw new IOException("Truncated preview flow header");
			var in = new DataInputStream(stream);
			int x = in.readInt(), z = in.readInt(), spacing = in.readInt(), width = in.readInt(), height = in.readInt();
			try {
				int nodes = nodes(width, height);
				if (spacing <= 0 || bytes != HEADER_BYTES + Float.BYTES * nodes) throw new IOException("Invalid preview flow length");
				float[] area = new float[nodes];
				for (int i = 0; i < nodes; i++) area[i] = in.readFloat();
				return new PreviewFlowArea(x, z, spacing, width, height, area);
			} catch (IllegalArgumentException malformed) {
				throw new IOException("Invalid preview flow lattice", malformed);
			}
		}
	};

	static ArtifactSerializer<PreviewFlowArea> codec() { return CODEC; }
}