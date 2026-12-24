package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

public enum CompressionCodec {
	NONE(0),
	ZSTD(1),
	DEFLATE(2);

	private final int id;

	CompressionCodec(int id) {
		this.id = id;
	}

	public int id() {
		return this.id;
	}

	public static CompressionCodec fromId(int id) {
		for (CompressionCodec codec : values()) {
			if (codec.id == id) return codec;
		}
		throw new IllegalArgumentException("Unknown hydrology compression codec: " + id);
	}
}
