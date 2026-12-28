package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import java.util.HashSet;
import java.util.function.Consumer;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Boundary;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Proposal;

/** Owned by the local player. No independent timer or queued displacement. */
public final class ClientEdge {
	public interface Receiver {
		void reterraforged$boundary(Boundary boundary, Consumer<Proposal> reply);
		boolean reterraforged$vehicleTravel(Entity root, Vec3 delta);
		void reterraforged$vehicleCorrection(Entity root);
		void reterraforged$dismount();
	}

	private Boundary boundary;
	private Consumer<Proposal> reply;
	private long sequence;
	private long proposed;
	private Vec3 momentum;
	private float yaw;
	private float fall;

	public void accept(Entity root, Boundary next, Consumer<Proposal> sender) {
		if (next.sequence() <= this.sequence) return;
		this.sequence = next.sequence();
		if (!next.matches(root.level().dimension().location(), root.getId())) {
			reset();
			return;
		}
		if (next.kind() == Kind.CLEAR) {
			if (this.momentum != null) {
				root.setDeltaMovement(resume(root));
				root.fallDistance = this.fall;
			}
			reset();
		} else {
			// A late hold can precede the vanilla correction which clears the client's velocity.
			if (next.kind() == Kind.HOLD && this.momentum == null) remember(root);
			this.boundary = next;
			this.reply = sender;
		}
	}

	public void reset() {
		this.boundary = null;
		this.reply = null;
		this.momentum = null;
	}

	static boolean crosses(Boundary boundary, ResourceLocation world, int root, net.minecraft.world.phys.AABB box, Vec3 delta) {
		if (!boundary.matches(world, root) || boundary.kind() == Kind.CLEAR) return false;
		var hits = new HashSet<ChunkPos>();
		EdgeSweep.collect(box, delta.x, delta.z, boundary.chunk()::equals, hits);
		return !hits.isEmpty();
	}

	public boolean stop(Entity root, Vec3 delta) {
		if (this.boundary == null) return false;
		var world = root.level().dimension().location();
		if (!root.isAlive() || !this.boundary.matches(world, root.getId())) {
			reset();
			return false;
		}
		var hits = new HashSet<ChunkPos>();
		DrivenVehicle.collect(root, delta.x, delta.z, root.getYRot(), this.boundary.chunk()::equals, hits);
		if (root.isVehicle() && !hits.isEmpty()) {
			var turn = new HashSet<ChunkPos>();
			DrivenVehicle.collect(root, 0, 0, root.getYRot(), this.boundary.chunk()::equals, turn);
			if (!turn.isEmpty()) {
				root.setYRot(root.yRotO);
				if (root instanceof DrivenVehicle.Steering boat) boat.reterraforged$cancelTurn();
			}
		}
		if (this.momentum != null && EdgeSweep.pushing(root.getBoundingBox(), this.boundary.chunk(), delta.x, delta.z)) return true;
		if (hits.isEmpty()) {
			if (this.momentum != null) {
				var current = root.getDeltaMovement();
				root.setDeltaMovement(current.x, resume(root).y, current.z);
			}
			this.momentum = null;
			return false;
		}
		if (this.momentum == null) {
			remember(root);
			if (this.boundary.kind() == Kind.AHEAD && this.proposed != this.sequence) {
				this.proposed = this.sequence;
				this.reply.accept(new Proposal(root.getId(), this.sequence));
			}
		}
		root.horizontalCollision = false;
		return true;
	}

	private void remember(Entity root) {
		this.momentum = root.getDeltaMovement();
		this.yaw = root.getYRot();
		this.fall = root.fallDistance;
	}

	private Vec3 resume(Entity root) {
		var saved = this.momentum;
		double up = root.getDeltaMovement().y;
		// Keep an upward impulse without adding thrust on each held tick.
		double y = up > 0 ? Math.max(up, saved.y) : saved.y;
		if (Math.abs(Mth.wrapDegrees(root.getYRot() - this.yaw)) >= 90) return new Vec3(0, y, 0);
		return y == saved.y ? saved : new Vec3(saved.x, y, saved.z);
	}

	public void corrected(Entity root) {
		if (this.boundary != null && this.momentum != null && this.boundary.matches(root.level().dimension().location(), root.getId())) {
			DrivenVehicle.settle(root);
		}
	}

	/** Keep applying look and input. A turn away starts from rest and drops the saved forward velocity. */
	public void finish(Entity root) {
		if (this.boundary == null) return;
		if (!this.boundary.matches(root.level().dimension().location(), root.getId()) || !root.isAlive()) {
			reset();
		} else if (this.momentum != null) {
			this.momentum = resume(root);
			root.setDeltaMovement(Vec3.ZERO);
			root.fallDistance = this.fall;
		}
	}
}
