package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassScheduler.Job;

/** A start competes against actual grants, including suspended ones on other schedulers. Growth is the heap account's affair. */
final class AutomaticWorkspace {
	private static final long LIMIT = 3L << 30;
	static final Set<Job> ACTIVE = ConcurrentHashMap.newKeySet();

	private record Claim(Job owner, long bytes, double seconds, boolean suspended) {}

	static boolean allow(Job next, boolean displace) {
		if (next.state() != LandmassScheduler.State.QUEUED || !next.approaching() || ACTIVE.isEmpty()) return true;
		long room = LIMIT;
		boolean draining = false;
		var claims = new ArrayList<Claim>();
		for (Job owner : ACTIVE) {
			long bytes = owner.held();
			if (bytes == 0 || !owner.approaching()) continue;
			draining |= owner.cancelled();
			room -= bytes;
			claims.add(new Claim(owner, bytes, owner.finishing() ? -1 : owner.budget().seconds(),
				owner.state() == LandmassScheduler.State.SUSPENDED));
		}
		long forecast = next.budget().forecast;
		if (claims.isEmpty() || forecast <= room) return true;
		if (draining) return false;
		// A suspended owner may never resume. On equal arrival times it yields before a running owner.
		claims.sort(Comparator.comparingDouble(Claim::seconds).thenComparing(Claim::suspended).reversed());
		double arrival = next.budget().seconds();
		int count = 0;
		while (forecast > room && count < claims.size()) {
			var last = claims.get(count++);
			if (last.seconds < arrival || last.seconds == arrival && !last.suspended) return false;
			room += last.bytes;
		}
		if (!displace) return true;
		for (int i = 0; i < count; i++) claims.get(i).owner.displace("overlap");
		return false;
	}
}
