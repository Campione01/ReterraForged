package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;

class RillPlanArtifactTest {
	private static final String DOMAIN = "0123456789abcdef0123456789abcdef";
	private static final ArtifactFingerprint PARENT = ArtifactFingerprint.hashUtf8("parent store");
	private static final Column FIRST = new Column(-7, -9, -12, -7);
	private static final Column SECOND = new Column(-7, 4, 100, 101);
	private static final Column THIRD = new Column(8, 0, 51, 52);
	private static final int COUNT_OFFSET = 72;
	private static final int FIRST_COLUMN_OFFSET = 76;

	@Test
	void codecCountsCoverReadbackAndMaterializedFrames() throws Exception {
		var tagged = new Column(1, 0, 88, 90, RillPlan.Role.PLUNGE);
		for (var plan : List.of(RillPlan.EMPTY, RillPlan.of(List.of(FIRST)), RillPlan.of(List.of(FIRST, tagged)))) {
			int count = plan.columns().size();
			boolean roles = plan.hasSpecialRoles();
			var grants = new ArrayList<Long>();
			var codec = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, plan), DOMAIN, PARENT, grants::add);
			long fixed = 864L; // Wrappers and the retained key digest, outside the array observer.
			byte[] payload = codec.serialize(plan);
			assertEquals(payload.length, RillPlanArtifact.actualPayloadBytes(count, roles));
			assertEquals(fixed + grants.getFirst(), RillPlanArtifact.actualMaterializedBytes(count, roles, false));
			grants.clear();
			byte[] frame = codec.frame(plan, ArtifactLimits.TEST);
			assertEquals(ArtifactStreams.HEADER_BYTES + payload.length, frame.length);
			assertEquals(fixed + grants.getFirst(), RillPlanArtifact.actualMaterializedBytes(count, roles, true));
			grants.clear();
			assertEquals(plan, codec.deserialize(payload));
			long restored = grants.stream().mapToLong(Long::longValue).max().orElseThrow() + (count == 0 ? 0 : 112);
			assertEquals(fixed + restored, RillPlanArtifact.actualCodecBytes(count, roles));
			assertEquals(fixed + restored, RillPlanArtifact.actualReadBytes(count, roles));
		}
		assertEquals(10_880_076L, RillPlanArtifact.aprioriPayloadBytes());
		assertEquals(7_746_736L, RillPlanArtifact.aprioriCodecBytes());
		assertEquals(12_649_648L, RillPlanArtifact.aprioriReadBytes());
		assertEquals(RillPlanArtifact.actualMaterializedBytes(1 << 20, true, true), RillPlanArtifact.aprioriMaterializedBytes(true));
		assertThrows(IllegalArgumentException.class, () -> RillPlanArtifact.actualCodecBytes(640_001, false));
		assertThrows(IllegalArgumentException.class, () -> RillPlanArtifact.actualReadBytes((1 << 20) + 1, false));
		assertThrows(IllegalArgumentException.class, () -> RillPlanArtifact.actualPayloadBytes(0, true));
	}

	@Test
	void columnsAreImmutableAndCanonicalAcrossInputOrders() throws Exception {
		var mutable = new ArrayList<>(List.of(THIRD, FIRST, SECOND));
		RillPlan plan = RillPlan.of(mutable);
		mutable.clear();
		assertEquals(List.of(FIRST, SECOND, THIRD), plan.columns());
		assertEquals(FIRST, plan.at(-7, -9));
		assertNull(plan.at(-7, 0));
		assertThrows(UnsupportedOperationException.class, plan.columns()::clear);
		assertThrows(IllegalArgumentException.class, () -> RillPlan.of(List.of(FIRST, new Column(FIRST.x(), FIRST.z(), 0, 1))));
		assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 50, 56));
		assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 2031, 2032));
		assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE));

		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
		assertEquals("153fe288b8d3a02792a22eae8c5fd0a8db8f1ce940e086f5ab15af66074b375f", key.fingerprint().value());
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		byte[] payload = codec.serialize(plan);
		assertArrayEquals(payload, codec.serialize(RillPlan.of(List.of(SECOND, THIRD, FIRST))));
		assertEquals(plan, codec.deserialize(payload));
	}

	@Test
	void streamedColumnsMatchOriginalPayloadAndNoneEnvelopeAcrossPageBoundary(@TempDir Path directory) throws Exception {
		int count = 4097;
		var columns = new ArrayList<Column>(count);
		var original = ByteBuffer.allocate(FIRST_COLUMN_OFFSET + count * 17);
		original.putInt(0x52494C4C).putInt(RillPlanArtifact.PAYLOAD_VERSION)
			.put(DOMAIN.getBytes(StandardCharsets.US_ASCII)).put(PARENT.bytes()).putInt(count);
		for (int index = 0; index < count; index++) {
			int code = Math.max(0, index - (count - 3));
			var role = code == 0 ? RillPlan.Role.CREEK : code == 1 ? RillPlan.Role.PLUNGE : RillPlan.Role.TARN_CREEK;
			var column = new Column(index - 2048, -index, -12, -7, role);
			columns.add(column);
			original.putInt(column.x()).putInt(column.z()).putInt(column.bedY()).putInt(column.waterY()).put((byte) code);
		}
		var plan = RillPlan.of(columns);
		var key = RillPlanArtifact.key(ArtifactFingerprint.hash(original.array()));
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		var expected = ArtifactEnvelope.encode(key, original.array(), new NoneArtifactCompression(), ArtifactLimits.TEST);
		assertArrayEquals(original.array(), codec.serialize(plan));
		assertArrayEquals(expected, codec.frame(plan, ArtifactLimits.TEST));

		var writes = new ArrayList<Integer>();
		var stream = new ByteArrayOutputStream() {
			@Override public void write(byte[] bytes, int offset, int length) {
				writes.add(length);
				super.write(bytes, offset, length);
			}
		};
		codec.writeTo(plan, stream);
		assertEquals(List.of(65526, 4199), writes);
		assertArrayEquals(original.array(), stream.toByteArray());
		var input = new ByteArrayInputStream(Arrays.copyOf(original.array(), original.capacity() + 1));
		assertEquals(plan, codec.readFrom(input, original.capacity()));
		assertEquals(1, input.available(), "leave the caller's following byte untouched");

		var grants = new ArrayList<Long>();
		assertEquals(49248L, plan.bytes());
		long codecBytes = 65696L + 49248L + 112L + 864L;
		long peak = codecBytes + StoredFormFiles.actualEnvelopeBytes(original.capacity(), original.capacity());
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW, (temporary, target) -> {
				assertEquals(List.of(peak), grants, "keep the restored columns charged through canonical re-encoding");
				Files.move(temporary, target);
			});
		assertThrows(CancellationException.class, () -> RillPlanArtifact.write(store, DOMAIN, PARENT, plan, bytes -> {
			grants.add(bytes);
			if (bytes > 0) throw new CancellationException();
		}));
		assertEquals(List.of(peak, 0L), grants);
		assertFalse(Files.exists(store.directory().resolve(key.fileName())));
		grants.clear();
		assertEquals(key, RillPlanArtifact.write(store, DOMAIN, PARENT, plan, grants::add));
		assertEquals(List.of(peak, 0L), grants);
		assertArrayEquals(expected, Files.readAllBytes(store.directory().resolve(key.fileName())));
		assertEquals(plan, RillPlanArtifact.read(store, key, DOMAIN, PARENT));
	}

	@Test
	void readbackRejectsEqualLengthVersionChangeBeforeAllocatingColumns() throws Exception {
		var plan = RillPlan.readOrdered(1488, true, i -> new Column(i, 0, 12, 13, RillPlan.Role.PLUNGE));
		var key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
		var grants = new ArrayList<Long>();
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT, grants::add, plan);
		var original = new RillPlanArtifact(key, DOMAIN, PARENT);
		var header = ArtifactStreams.parseHeader(original.frame(plan, ArtifactLimits.TEST), key, ArtifactLimits.TEST);
		byte[] payload = original.serialize(plan);
		assertEquals(25372, payload.length);
		assertEquals(FIRST_COLUMN_OFFSET + 1581 * 16, payload.length);
		assertEquals(44432L, RillPlanArtifact.actualCodecBytes(1488, true));
		assertEquals(44592L, 25536L + RillPlan.bytes(1581));
		ByteBuffer.wrap(payload).putInt(Integer.BYTES, 2).putInt(COUNT_OFFSET, 1581);
		byte[] frame = ArtifactEnvelope.encode(key, payload, new NoneArtifactCompression(), ArtifactLimits.TEST);
		var failure = assertThrows(RequiredArtifactException.class, () -> ArtifactStreams.requireReadback(
			new ByteArrayInputStream(frame), header, HydrologyArtifactCodecs.production(), ArtifactLimits.TEST, codec));
		assertEquals("Rill artifact payload does not match its reference", failure.getMessage());
		assertEquals(List.of(25536L, 0L), grants, "only the page and identity fields may be allocated");
	}

	@Test
	void packedColumnsRetainSignedCoordinatesAndAllLegalHeightAndRoleExtremes() throws Exception {
		var first = new Column(Integer.MIN_VALUE, Integer.MAX_VALUE, -2032, -2031);
		var second = new Column(-1, Integer.MIN_VALUE, 2026, 2031, RillPlan.Role.TARN_CREEK);
		var third = new Column(-1, -1, -2032, -2027, RillPlan.Role.PLUNGE);
		var fourth = new Column(-1, 0, 2030, 2031, RillPlan.Role.TARN_CREEK);
		var last = new Column(Integer.MAX_VALUE, Integer.MIN_VALUE, -5, 0);
		var sorted = List.of(first, second, third, fourth, last);
		var plan = RillPlan.of(List.of(fourth, last, first, third, second));
		assertEquals(sorted, plan.columns());
		assertEquals(144L, plan.bytes());
		assertEquals(0L, RillPlan.EMPTY.bytes());
		assertEquals(7_680_064L, RillPlan.bytes(640_000));
		assertEquals(12_582_976L, RillPlan.bytes(RillPlanArtifact.MAXIMUM_COLUMNS));
		assertEquals(31 * sorted.hashCode() + Boolean.hashCode(true), plan.hashCode());
		for (Column column : sorted) assertEquals(column, plan.at(column.x(), column.z()));
		var codec = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, plan), DOMAIN, PARENT);
		assertEquals(sorted, codec.deserialize(codec.serialize(plan)).columns());
		assertThrows(IllegalArgumentException.class, () -> RillPlan.readOrdered(2, true, i -> sorted.get(1 - i)));
	}

	@Test
	void taggedTarnRolesAndCanonicalWidthsSurviveCompanionReload() throws Exception {
		var plunge = new Column(1, 0, 88, 90, RillPlan.Role.PLUNGE);
		var creek = new Column(2, 0, 89, 90, RillPlan.Role.TARN_CREEK);
		var plan = RillPlan.of(List.of(FIRST, plunge, creek));
		var codec = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, plan), DOMAIN, PARENT);
		byte[] bytes = codec.serialize(plan);
		assertEquals(3, ByteBuffer.wrap(bytes).getInt(4));
		assertEquals(FIRST_COLUMN_OFFSET + 3 * 17, bytes.length);
		assertArrayEquals(new byte[]{0, 1, 2}, new byte[]{bytes[92], bytes[109], bytes[126]}, "persist the three published role bytes");
		assertEquals(plan, codec.deserialize(bytes), "restore the exact tarn and plunge roles on reload");
		assertArrayEquals(bytes, codec.serialize(codec.deserialize(bytes)));
		assertThrows(IllegalArgumentException.class, () -> RillPlan.legacyDecoration(List.of(creek)));
		byte[] invalid = bytes.clone();
		invalid[109] = 3;
		assertThrows(RequiredArtifactException.class, () -> readRehashed(invalid), "unknown role byte");
		invalid[109] = invalid[126] = 0;
		assertThrows(RequiredArtifactException.class, () -> readRehashed(invalid), "plain creek plans retain version 2");
		byte[] wrongWidth = Arrays.copyOf(bytes, FIRST_COLUMN_OFFSET + 3 * 16);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(wrongWidth), "version 3 requires a role per column");
	}

	@Test
	void anOldDecorationPlanRetainsItsBytesWithoutAuthoringRiverColumns() throws Exception {
		var legacy = RillPlan.legacyDecoration(List.of(FIRST, SECOND, THIRD));
		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, legacy);
		assertEquals("ebef74283ef9e5adb4647d95b21d31da408934b4777bb7c20dbc82cd2bcd86ae", key.fingerprint().value());
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		byte[] payload = codec.serialize(legacy);
		var reopened = codec.deserialize(payload);
		assertFalse(reopened.isRiverColumnPlan(), "a decoration plan's columns must not become authoritatively wet on reload");
		assertEquals(List.of(FIRST, SECOND, THIRD), reopened.columns());
		assertArrayEquals(payload, codec.serialize(reopened));
	}

	@Test
	void rejectsCrossParentAndRehashedNoncanonicalPayloads() throws Exception {
		RillPlan plan = RillPlan.of(List.of(FIRST, SECOND));
		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		byte[] original = codec.serialize(plan);
		assertThrows(RequiredArtifactException.class, () -> new RillPlanArtifact(key, "0".repeat(32), PARENT).deserialize(original));
		assertThrows(RequiredArtifactException.class,
			() -> new RillPlanArtifact(key, DOMAIN, ArtifactFingerprint.hashUtf8("different stored form")).deserialize(original));

		byte[] duplicated = original.clone();
		System.arraycopy(duplicated, FIRST_COLUMN_OFFSET, duplicated, FIRST_COLUMN_OFFSET + 16, 16);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(duplicated));
		byte[] badCount = original.clone();
		ByteBuffer.wrap(badCount).putInt(COUNT_OFFSET, RillPlanArtifact.MAXIMUM_COLUMNS + 1);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(badCount));
		byte[] unboundedY = original.clone();
		ByteBuffer.wrap(unboundedY).putInt(FIRST_COLUMN_OFFSET + 8, 200_000).putInt(FIRST_COLUMN_OFFSET + 12, 200_001);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(unboundedY));
		assertThrows(RequiredArtifactException.class, () -> readRehashed(Arrays.copyOf(original, original.length + 1)));
		byte[] future = original.clone();
		ByteBuffer.wrap(future).putInt(Integer.BYTES, RillPlanArtifact.PAYLOAD_VERSION + 1);
		assertThrows(UnsupportedArtifactVersionException.class, () -> readRehashed(future));
	}

	@Test
	void referencedEmptyIsAuthoritativeAndEnvelopeRehashCannotReplaceIt(@TempDir Path directory) throws Exception {
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, RillPlan.EMPTY);
		assertThrows(RequiredArtifactException.class, () -> RillPlanArtifact.read(store, key, DOMAIN, PARENT));
		assertEquals(key, RillPlanArtifact.write(store, DOMAIN, PARENT, RillPlan.EMPTY));
		assertSame(RillPlan.EMPTY, RillPlanArtifact.read(store, key, DOMAIN, PARENT));

		RillPlan forged = RillPlan.of(List.of(FIRST));
		ArtifactKey different = RillPlanArtifact.key(DOMAIN, PARENT, forged);
		assertNotEquals(key, different);
		byte[] forgedPayload = new RillPlanArtifact(different, DOMAIN, PARENT).serialize(forged);
		byte[] rewrittenEnvelope = ArtifactEnvelope.encode(key, forgedPayload, new NoneArtifactCompression(), ArtifactLimits.TEST);
		Files.write(store.directory().resolve(key.fileName()), rewrittenEnvelope);
		assertThrows(RequiredArtifactException.class, () -> RillPlanArtifact.read(store, key, DOMAIN, PARENT),
			"self-consistent checksums do not replace the manifest's payload identity");
	}

	private static RillPlan readRehashed(byte[] payload) throws Exception {
		return new RillPlanArtifact(RillPlanArtifact.key(ArtifactFingerprint.hash(payload)), DOMAIN, PARENT).deserialize(payload);
	}
}
