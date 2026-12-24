package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Coordinator-only, opt-in bench events. The run joins uses to physical renders, so a
 * copied replay mask keeps the producing page's id and carries no second render cost. */
final class ExactDemand implements AutoCloseable {
	private static final String PART = "publication-trace";
	private static final int BUFFER = 8192;
	private static final long BYTES = 256 + Lease.array(BUFFER);
	private final Lease lease;
	private final String view;
	private final PublicationCounters counters;
	private final int side;
	private byte[] bytes;
	private int used, serial;

	ExactDemand(Lease lease, String view, Size size, PublicationCounters counters) {
		this.lease = lease;
		this.view = view;
		this.counters = counters;
		this.side = size.size();
		lease.reserveRequired(PART, BYTES);
		this.bytes = new byte[BUFFER];
		lease.allocated(PART, BYTES);
		System.err.println("RTF_DEMAND_VIEW " + view + " " + this.side + " " + size.total());
	}

	int render(int tx, int tz, long nanos) {
		this.record("render", ++this.serial, tx, tz, nanos);
		return this.serial;
	}

	void cached(int id, int x, int z, boolean numeric, long start) {
		this.record(numeric ? "height" : "finite", id, x, z, PublicationCounters.cpu() - start);
	}

	// A render is charged by render(). A proof without a physical image has id zero.
	void predicate(int id, int x, int z, boolean valid, long start) {
		this.record(valid ? "finite" : "missing", id, x, z, id == 0 ? PublicationCounters.cpu() - start : 0);
	}

	void scalar(int x, int z, boolean loaded, boolean valid, long start) {
		long nanos = PublicationCounters.cpu() - start;
		if (loaded) {
			this.record("scalar", ++this.serial, Math.floorDiv(x, this.side), Math.floorDiv(z, this.side), nanos);
		}
		this.record(valid ? loaded ? "first" : "hit" : "missing", 0, x, z, loaded ? 0 : nanos);
	}

	private void record(String event, int id, int x, int z, long nanos) {
		String line = "RTF_DEMAND " + this.view + " " + this.counters.name() + " " + event + " " + id + " "
			+ x + " " + z + " " + nanos + "\n";
		if (this.used + line.length() > BUFFER) this.flush();
		for (int i = 0; i < line.length(); i++) this.bytes[this.used++] = (byte) line.charAt(i);
	}

	private void flush() {
		System.err.write(this.bytes, 0, this.used);
		this.used = 0;
	}

	@Override public void close() {
		this.flush();
		this.bytes = null;
		this.lease.retire(PART, BYTES);
	}
}
