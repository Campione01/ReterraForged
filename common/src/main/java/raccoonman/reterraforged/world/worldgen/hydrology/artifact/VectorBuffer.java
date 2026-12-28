package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Type;

/** Pack named arrays directly into the envelope's existing buffer, keeping each primitive in one compression input block. */
final class VectorBuffer extends BufferedOutputStream {
	private static final VarHandle SHORTS = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
	private static final VarHandle INTS = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
	private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

	VectorBuffer(OutputStream output, int size) {
		super(output, size);
		if (size < Long.BYTES) throw new IllegalArgumentException("Vector buffer cannot hold a long");
	}

	static DataOutputStream dataOutput(OutputStream stream) {
		return stream instanceof VectorBuffer buffer ? new Data(buffer) : new DataOutputStream(stream);
	}

	static final class Data extends DataOutputStream {
		private Data(VectorBuffer buffer) {
			super(buffer);
		}

		void writeArray(Type type, Object values, int length) throws IOException {
			var buffer = (VectorBuffer) this.out;
			for (int from = 0; from < length;) {
				int elements = buffer.append(type, values, from, length - from);
				// The caller checked the whole array against the payload limit. Count only accepted pieces on failure.
				this.written += elements * type.elementBytes;
				from += elements;
			}
		}
	}

	private int append(Type type, Object values, int from, int remaining) throws IOException {
		int width = type.elementBytes;
		if (this.buf.length - this.count < width) {
			this.out.write(this.buf, 0, this.count);
			this.count = 0;
		}
		int elements = Math.min(remaining, (this.buf.length - this.count) / width);
		int start = this.count;
		byte[] bytes = this.buf;
		switch (type) {
			case INT -> {
				int[] a = (int[]) values;
				for (int i = 0; i < elements; i++) INTS.set(bytes, start + i * Integer.BYTES, a[from + i]);
			}
			case FLOAT -> {
				float[] a = (float[]) values;
				for (int i = 0; i < elements; i++) INTS.set(bytes, start + i * Float.BYTES, Float.floatToRawIntBits(a[from + i]));
			}
			case DOUBLE -> {
				double[] a = (double[]) values;
				for (int i = 0; i < elements; i++) LONGS.set(bytes, start + i * Double.BYTES, Double.doubleToRawLongBits(a[from + i]));
			}
			case SHORT -> {
				short[] a = (short[]) values;
				for (int i = 0; i < elements; i++) SHORTS.set(bytes, start + i * Short.BYTES, a[from + i]);
			}
			case LONG -> {
				long[] a = (long[]) values;
				for (int i = 0; i < elements; i++) LONGS.set(bytes, start + i * Long.BYTES, a[from + i]);
			}
			case BYTE -> throw new IllegalArgumentException("Byte vectors write directly");
		}
		this.count += elements * width;
		return elements;
	}
}
