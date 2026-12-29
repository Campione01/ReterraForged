package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicNodeRows.nodeRows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CoarseLandObservations;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

@ExtendWith(TestDeadlines.class)
@Timeout(120 * TestDeadlines.WATCHDOG_MULTIPLIER)
class GeodesicOwnershipStoreTest {
	private static final long SEED = 0x6000_0000_0000_002aL;
	private static final IslandDomainFingerprint PRESET = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("geodesic terrain fixture").value());
	private static final ArtifactFingerprint WORLD = ArtifactFingerprint.hashUtf8("geodesic world rule 8");
	@TempDir Path temp;
	final AtomicInteger samples = new AtomicInteger();

	@Test
	void geometryWorkspaceUsesFrozenTablesAndTheVerifiedEncodedTail() throws Exception {
		var split = this.field(line(64, 96, 64), 64, 64, true);
		var isolated = this.field(line(1, 3, 1), 1, 1, false);
		var d = isolated.owner(0);
		long[] mask = d.coarseLandMask(), faces = {pack(8, 16)}, outlets = {pack(0, 16)};
		long hash = HydrologyDomainIntegrity.hash(SEED, PRESET.value(), d.algorithmVersion(), d.canonicalAnchorX(),
			d.canonicalAnchorZ(), d.landBounds(), d.samplingBounds(), d.coarseSpacing(), 16, 2, mask, faces, outlets);
		var coastal = new HydrologyDomainDescriptor(d.id(), SEED, PRESET, d.algorithmVersion(), d.canonicalAnchorX(),
			d.canonicalAnchorZ(), d.landBounds(), d.samplingBounds(), d.coarseSpacing(), 16, 2, mask, faces, outlets, hash);
		var island = GeodesicOwnership.restore(SEED, PRESET, isolated.region(), List.of(coastal), ignored -> 0, coastal,
			isolated.coarseObservations(), ignored -> {});

		// 33 fine nodes, each a run of its own, three sources, two owners, one observation word. The walk of the readback takes three ints a
		// node, eight a run and one for every 64 nodes.
		long streams = 128L + 1_048_608 + 2 * 65_568 + 48 + 131_072;
		assertEquals(streams + 1_024 + 33 * (12 + 32) + 4 + 3 * 8 + 48 + 48 + 3_104, GeodesicOwnershipStore.aprioriGeometryWorkspaceBytes(split));
		// Source-free ownership has a three-node mask, an extra lookup allowance and four copies of both coastal words.
		assertEquals(streams + (8L << 20) + 1_024 + 3 * (12 + 32) + 4 + 32 + 48 + 1_600, GeodesicOwnershipStore.actualGeometryWorkspaceBytes(isolated));
		assertEquals(64, GeodesicOwnershipStore.actualGeometryWorkspaceBytes(island)
			- GeodesicOwnershipStore.actualGeometryWorkspaceBytes(isolated));
		var artifacts = HydrologyArtifactStore.at(this.temp.resolve("geometry-sizes"), LandmassStore.LIMITS,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
		for (var value : List.of(split, island)) {
			long before = GeodesicOwnershipStore.aprioriGeometryWorkspaceBytes(value);
			assertEquals(GeodesicOwnershipStore.geometryWorkspaceBytes(value), before);
			assertEquals(before, GeodesicOwnershipStore.actualGeometryWorkspaceBytes(value));
			var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
			artifacts.write(value.key(), value, codec, CompressionCodec.DEFLATE);
			var header = ArtifactStreams.verify(artifacts.directory().resolve(value.key().fileName()), value.key(),
				HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
			long read = GeodesicOwnershipStore.actualGeometryWorkspaceBytes(value, header);
			assertEquals(before - 1_048_608 + 32 + ((header.encodedLength() + 15L) & ~15L), read);
			assertTrue(read < before);
			assertEquals(value.key(), artifacts.readRequired(value.key(), codec).key());
			assertThrows(IllegalArgumentException.class, () -> GeodesicOwnershipStore.actualGeometryWorkspaceBytes(isolated, header));
			var bad = new ArtifactStreams.Header(value.key(), header.codec(), header.uncompressedLength() + 1,
				header.encodedLength(), header.payloadHash(), header.checksum());
			assertThrows(IllegalArgumentException.class, () -> GeodesicOwnershipStore.actualGeometryWorkspaceBytes(value, bad));
		}
	}

	@Test
	void geometryAndDerivedFramesGrantBeforeCopiesAndKeepExactBytes() throws Exception {
		// One page, three sources, owner masks of length one and two.
		var value = this.field(line(64, 96, 64), 64, 64, true);
		var plain = this.reader("plain");
		var observed = this.reader("observed");
		try (var store = GeodesicOwnershipStore.checkpointed(plain, WORLD, SEED, PRESET, () -> Long.MAX_VALUE, () -> {})) {
			store.publish(value);
		}
		var grants = new ArrayList<Long>();
		try (var store = GeodesicOwnershipStore.checkpointed(observed, WORLD, SEED, PRESET, () -> Long.MAX_VALUE, grants::add)) {
			store.publish(value);
			assertEquals(1, store.stats().geometryLoads());
			assertEquals(0L, grants.getLast());
			assertTrue(grants.contains(GeodesicOwnershipStore.geometryWorkspaceBytes(value)));
			assertTrue(grants.contains(128L + 2_048 + 384 + 2 * 640 + 1_310_976 + 960 + 1_072),
				"copied page with one region and two owners, original masks, open labels, 33 runs and their row index");
			assertTrue(grants.contains(592L), "one 526-byte page frame, two runs of 9 and 7 bytes and the checksum included");
			assertTrue(grants.contains(672L), "first owner frame, serializer copies and live mask counts");
			assertTrue(grants.contains(688L), "second owner frame, serializer copies and live mask counts");
			var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
			var header = ArtifactStreams.verify(observed.directory().resolve(value.key().fileName()), value.key(),
				HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
			long required = codec.requiredReadHeapBytes(header, Arrays.copyOf(codec.serialize(value), 512));
			assertTrue(grants.contains(required));
			grants.clear();
			assertThrows(CancellationException.class, () -> store.load(value.key(), bytes -> {
				grants.add(bytes);
				if (bytes != 0) throw new CancellationException();
			}));
			assertEquals(List.of(required, 0L), grants);
			assertEquals(1, store.stats().geometryLoads(), "refused before typed decode");
		}
		assertEquals(tree(plain.directory()), tree(observed.directory()));
		for (var owner : value.owners()) {
			String id = owner.id().value();
			var fingerprint = ArtifactFingerprint.hashUtf8("reterraforged-geodesic-owner:1:" + GeodesicOwnership.RULE_VERSION
				+ ":" + WORLD.value() + ":" + id + ":" + Long.toUnsignedString(owner.contentHash()));
			byte[] payload = new DomainArtifactSerializer().serialize(owner);
			var legacy = new ByteArrayOutputStream();
			try (var out = new DataOutputStream(legacy)) {
				out.writeInt(0x47454F44); out.writeInt(1); out.writeInt(GeodesicOwnership.RULE_VERSION);
				out.write(WORLD.bytes()); out.writeLong(SEED); out.writeUTF(PRESET.value());
				out.write(fingerprint.bytes()); out.writeUTF(id); out.writeLong(owner.contentHash());
				out.writeInt(payload.length); out.write(payload);
				out.write(ArtifactFingerprint.hash(legacy.toByteArray()).bytes());
			}
			assertArrayEquals(legacy.toByteArray(), Files.readAllBytes(index(observed).resolve("owners").resolve(fingerprint.value() + ".owner")));
		}
	}

	@Test
	void wrappedMemoryRefusalNeverRebuildsAValidPageOrOwner() throws Exception {
		var artifacts = this.reader("wrapped-refusal");
		var value = this.field(line(64, 96, 64), 64, 64, false);
		try (var store = this.store(artifacts)) { store.publish(value); }
		var before = tree(artifacts.directory());
		// Masks, region palette, owner palette, runs and descriptor payload, in order.
		for (int reject : new int[] {1, 2, 3, 4, 5}) {
			var live = new AtomicLong();
			var includes = new AtomicInteger();
			var exhausted = new OutOfMemoryError("refused projection grant");
			try (var store = GeodesicOwnershipStore.checkpointed(artifacts, WORLD, SEED, PRESET, () -> Long.MAX_VALUE, bytes -> {
				if (live.getAndSet(bytes) > 0 && bytes > 0 && includes.incrementAndGet() == reject) {
					throw new IllegalArgumentException(exhausted);
				}
			})) {
				assertSame(exhausted, assertThrows(OutOfMemoryError.class, () -> store.findPoint(1024, 1024)));
				assertEquals(0, live.get());
				assertEquals(1, store.stats().pageReads());
				assertEquals(reject == 5 ? 1 : 0, store.stats().ownerReads());
				assertEquals(0, store.stats().pageRebuilds());
				assertEquals(0, store.stats().geometryLoads());
				assertEquals(before, tree(artifacts.directory()));
				assertPoint(value, store.findPoint(1024, 1024).orElseThrow(), 1024, 1024);
			}
		}
	}

	@Test
	void refusalPublicationDiscardsStagedFrameWhenReleaseFails() throws Exception {
		var artifacts = this.reader("release-failure");
		var patch = RefusedLand.Patch.of(RefusedLand.Grid.COARSE, CanonicalLandmassResolver.Limits.PRODUCTION, null, new long[] {0});
		var cancelled = new CancellationException("release refused");
		var grants = new ArrayList<Long>();
		try (var store = GeodesicOwnershipStore.checkpointed(artifacts, WORLD, SEED, PRESET, () -> Long.MAX_VALUE, bytes -> {
			grants.add(bytes);
			if (bytes == 0) throw cancelled;
		})) {
			assertSame(cancelled, assertThrows(CancellationException.class, () -> store.publishRefusal(patch)));
			assertEquals(2, grants.size());
			assertTrue(grants.getFirst() > 0);
			assertEquals(0L, grants.getLast());
			assertTrue(tree(index(artifacts)).isEmpty(), "neither a staged nor a committed patch may remain");
		}
		var refused = new IllegalStateException("initial grant refused");
		try (var store = GeodesicOwnershipStore.checkpointed(artifacts, WORLD, SEED, PRESET, () -> Long.MAX_VALUE, bytes -> {
			if (bytes == 0) throw cancelled;
			throw refused;
		})) {
			assertSame(refused, assertThrows(IllegalStateException.class, () -> store.publishRefusal(patch)));
			assertArrayEquals(new Throwable[] { cancelled }, refused.getSuppressed());
		}
	}

	@Test
	void codecRestoresTheFullCertificateAndRejectsAnotherWorldKeyRuleOrMask() throws Exception {
		var value = this.field(line(-16, 17, 0), -16, 0, true);
		var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
		byte[] bytes = codec.serialize(value);
		this.samples.set(0);
		GeodesicOwnership restored = codec.deserialize(bytes);
		assertEquals(value.key(), restored.key());
		assertEquals(value.region().nodeCount(), restored.region().nodeCount());
		for (int i = 0; i < value.region().nodeCount(); i++) {
			assertEquals(value.region().node(i), restored.region().node(i));
			assertEquals(value.region().sourceOrdinalAtNode(i), restored.region().sourceOrdinalAtNode(i));
			assertEquals(value.region().distanceStepsAtNode(i), restored.region().distanceStepsAtNode(i));
		}
		assertThrows(IOException.class, () -> new GeodesicOwnershipCodec(SEED + 1, PRESET).deserialize(bytes));
		assertThrows(IOException.class, () -> new GeodesicOwnershipCodec(SEED, new IslandDomainFingerprint("0".repeat(64))).deserialize(bytes));
		assertEquals(GeodesicOwnershipCodec.SEMANTIC_VERSION, value.key().semanticVersion());
		assertThrows(IOException.class, () -> new GeodesicOwnershipCodec(new ArtifactKey(ArtifactKind.DOMAIN, 7, ArtifactFingerprint.hashUtf8("other key")), SEED, PRESET).deserialize(bytes));
		for (int version : new int[] {GeodesicOwnershipCodec.SEMANTIC_VERSION - 1, GeodesicOwnershipCodec.SEMANTIC_VERSION + 1}) {
			byte[] otherRule = bytes.clone();
			ByteBuffer.wrap(otherRule).putInt(8, version);
			assertThrows(UnsupportedArtifactVersionException.class, () -> codec.deserialize(otherRule));
		}
		// The last run is the node at x = 17 alone: a step of one in x, none in z, one node.
		assertArrayEquals(new byte[] {1, 0, 1}, Arrays.copyOfRange(bytes, bytes.length - 3, bytes.length));
		for (int[] damage : new int[][] {{1, 0}, {1, 2}, {1, 0x81}, {2, 1}, {3, 0}, {3, 2}}) {
			byte[] otherMask = bytes.clone(); otherMask[otherMask.length - damage[0]] = (byte) damage[1];
			assertThrows(IOException.class, () -> codec.deserialize(otherMask), Arrays.toString(damage));
		}
		assertThrows(IOException.class, () -> codec.deserialize(Arrays.copyOf(bytes, bytes.length - 1)));
		assertThrows(IOException.class, () -> codec.deserialize(Arrays.copyOf(bytes, bytes.length + 1)));
		assertEquals(0, this.samples.get());
	}

	/** What 0.0.9 to 0.0.11 stored lists every node. It reads as before, and a file that is there is never written again. */
	@Test
	void theNodeRowsOfEarlierBuildsAreReadAndStayAsTheyAre() throws Exception {
		LongOpenHashSet cross = line(-272, 272, -16);
		for (int z = -272; z <= 272; z++) cross.add(pack(-16, z));
		for (var value : List.of(this.field(cross, -16, -16, true), this.field(line(2001, 2003, 1), 2001, 1, false))) {
			var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
			byte[] rows = nodeRows(value), runs = codec.serialize(value);
			var earlier = codec.deserialize(rows);
			assertEquals(value.key(), earlier.key());
			assertArrayEquals(runs, codec.serialize(earlier));
			assertArrayEquals(rows, nodeRows(codec.deserialize(runs)), "every source and distance comes back from the runs");
			// The last node of the first region is a source, distance 0, and that of the second has none, distance -1.
			byte[] wrongDistance = rows.clone(); ByteBuffer.wrap(wrongDistance).putInt(rows.length - Integer.BYTES, 1);
			assertThrows(IOException.class, () -> codec.deserialize(wrongDistance));

			// The key names the content, so catalog, owners and pages of a world of an earlier build are those of this one.
			var artifacts = this.reader(value.key().fingerprint().value());
			try (var store = this.store(artifacts)) { store.publish(value); }
			Path file = artifacts.directory().resolve(value.key().fileName());
			HydrologyArtifactStore.at(artifacts.directory(), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE,
				HydrologyArtifactStore.Mode.PREVIEW).write(value.key(), value, new GeodesicNodeRows(codec), CompressionCodec.DEFLATE);
			byte[] before = Files.readAllBytes(file);
			assertEquals(rows.length, ArtifactStreams.verify(file, value.key(), HydrologyArtifactCodecs.production(), LandmassStore.LIMITS).uncompressedLength());
			try (var store = GeodesicOwnershipStore.checkpointed(artifacts, WORLD, SEED, PRESET, () -> Long.MAX_VALUE,
				() -> { throw new AssertionError("nothing new is written"); })) {
				assertEquals(value.key(), store.publish(value));
				assertArrayEquals(runs, codec.serialize(store.load(value.key())));
			}
			assertArrayEquals(before, Files.readAllBytes(file));
		}
	}

	/**
	 * What 0.0.9 to 0.0.11 wrote lists every point of a page. It answers like the runs of this build and stays as it is, until new land falls on
	 * the page or it is damaged.
	 */
	@Test
	void thePointRowsOfEarlierBuildsAnswerLikeTheRunsAndStayAsTheyAre() throws Exception {
		// Land full of holes along a road without any: many points have a detour to their source, or another source than the nearest.
		var random = new java.util.Random(28);
		LongOpenHashSet ragged = line(-330, 40, -16);
		for (int z = -300; z <= 60; z++) for (int x = -330; x <= 40; x++) if (random.nextInt(100) < 72) ragged.add(pack(x, z));
		LongOpenHashSet island = line(2001, 2003, 1);
		island.addAll(ragged);
		var land = this.field(ragged, 0, -16, true);
		var sourceFree = this.field(island, 2001, 1, false);
		int away = 0, detours = 0;
		for (int i = 0; i < land.region().nodeCount(); i++) {
			long node = land.region().node(i), source = land.region().coarseSource(land.region().sourceOrdinalAtNode(i));
			int x = HydrologyDomainDescriptor.unpackX(node), z = HydrologyDomainDescriptor.unpackZ(node);
			int dx = Math.abs(x - 16 * HydrologyDomainDescriptor.unpackX(source)), dz = Math.abs(z - 16 * HydrologyDomainDescriptor.unpackZ(source));
			if (dx > 8 || dz > 8) away++;
			if (land.region().distanceStepsAtNode(i) > dx + dz) detours++;
		}
		assertTrue(away > 1000 && detours > 1000, away + " points away from the nearest source, " + detours + " with a detour");

		HydrologyArtifactStore artifacts = this.reader("point-rows");
		try (var store = this.store(artifacts)) { store.publish(land); store.publish(sourceFree); }
		assertPoints(artifacts, land, sourceFree);
		Path pages = index(artifacts).resolve("pages");
		Map<String, String> runs = tree(pages);
		long runBytes = bytes(pages);
		try (var files = Files.list(pages)) {
			for (Path page : files.toList()) Files.write(page, pointRows(page, Files.readAllBytes(page), land, sourceFree));
		}
		assertTrue(bytes(pages) > 4 * runBytes, bytes(pages) + " bytes of rows, " + runBytes + " of runs");
		Map<String, String> rows = tree(pages);
		assertPoints(artifacts, land, sourceFree);
		assertEquals(rows, tree(pages), "a page that is only read is not written");

		// The second region of the page brings the first one along.
		LongOpenHashSet more = line(100, 110, 100);
		more.addAll(ragged);
		var added = this.field(more, 100, 100, false);
		try (var store = this.store(artifacts)) { store.publish(added); }
		assertPoints(artifacts, land, sourceFree, added);
		assertEquals(rows.get("-2_-2.page"), tree(pages).get("-2_-2.page"), "a page the new land does not touch stays");
		flipLast(pages.resolve("-2_-2.page"));
		assertPoints(artifacts, land, sourceFree, added);
		assertEquals(runs.get("-2_-2.page"), tree(pages).get("-2_-2.page"), "a damaged page is built again as this build writes it");
	}

	private void assertPoints(HydrologyArtifactStore artifacts, GeodesicOwnership... regions) throws Exception {
		try (var store = this.store(artifacts)) {
			for (var value : regions) for (int i = 0; i < value.region().nodeCount(); i++) {
				int x = HydrologyDomainDescriptor.unpackX(value.region().node(i)) * 16, z = HydrologyDomainDescriptor.unpackZ(value.region().node(i)) * 16;
				assertPoint(value, store.findPoint(x, z).orElseThrow(), x, z);
			}
			var first = regions[0].region();
			for (int z = -300; z <= 60; z++) for (int x = -330; x <= 40; x++) {
				if (first.indexOfFine(x, z) < 0) assertTrue(store.findPoint(x * 16, z * 16).isEmpty(), x + " " + z);
			}
		}
	}

	private static long bytes(Path directory) throws IOException {
		long bytes = 0;
		try (var files = Files.list(directory)) { for (Path file : files.toList()) bytes += Files.size(file); }
		return bytes;
	}

	/** Form 1 of a page as the releases wrote it, frozen. Up to the points both forms are the same. */
	private static byte[] pointRows(Path name, byte[] runs, GeodesicOwnership... regions) throws Exception {
		String[] at = name.getFileName().toString().replace(".page", "").split("_");
		int minX = Integer.parseInt(at[0]) * 256, minZ = Integer.parseInt(at[1]) * 256;
		// Magic, two versions, world, seed and preset, then the coordinates of the page, its dependency and the coarse samples.
		int palette = 3 * 4 + 32 + 8 + 2 + PRESET.value().length() + 2 * 4 + 32 + 2 * 4 * 8;
		ByteBuffer head = ByteBuffer.wrap(runs).position(palette);
		List<ArtifactFingerprint> keys = new ArrayList<>();
		List<String> owners = new ArrayList<>();
		byte[] key = new byte[32];
		for (int left = head.getInt(); left > 0; left--) { head.get(key); keys.add(ArtifactFingerprint.ofBytes(key.clone())); }
		for (int left = head.getInt(); left > 0; left--) {
			head.position(head.position() + 32 + 32 + 8).get(key);
			owners.add(ArtifactFingerprint.ofBytes(key.clone()).value() + head.getInt());
		}
		var rows = new ByteArrayOutputStream();
		int count = 0;
		try (var out = new DataOutputStream(rows)) {
			for (int i = 0; i < 256 * 256; i++) for (var value : regions) {
				int node = value.region().indexOfFine(minX + i % 256, minZ + i / 256);
				if (node < 0) continue;
				int label = value.region().sourceOrdinalAtNode(node), owner = value.owners().indexOf(value.ownerAtNode(node));
				out.writeInt(i); out.writeInt(keys.indexOf(value.key().fingerprint())); out.writeInt(owners.indexOf(value.key().fingerprint().value() + owner));
				out.writeLong(label < 0 ? 0 : value.region().coarseSource(label)); out.writeInt(value.region().distanceStepsAtNode(node));
				count++;
			}
		}
		byte[] frame = ByteBuffer.allocate(head.position() + 4 + rows.size() + 32).put(runs, 0, head.position()).putInt(count).put(rows.toByteArray()).array();
		ByteBuffer.wrap(frame).putInt(4, 1);
		rehash(frame);
		return frame;
	}

	/** Runs that no build writes, under a checksum that fits. */
	@Test
	void aPageWithImpossibleRunsIsBuiltAgain() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("impossible-runs");
		try (var store = this.store(artifacts)) { store.publish(value); }
		Path page = index(artifacts).resolve("pages/0_0.page");
		byte[] intact = Files.readAllBytes(page);
		int run = intact.length - 32 - 7;
		assertArrayEquals(new byte[] {0, 33, 0, 1, 1, 0, 0}, Arrays.copyOfRange(intact, run, run + 7), "33 points of the first region and owner");
		// Points, region and owner out of range, a source without an owner, a distance of -1 at a source, a number that goes on into the checksum.
		for (int[] damage : new int[][] {{1, 0}, {2, 1}, {3, 2}, {3, 0}, {4, 2}, {6, 0x81}}) {
			byte[] damaged = intact.clone();
			damaged[run + damage[0]] = (byte) damage[1];
			rehash(damaged);
			Files.write(page, damaged);
			try (var store = this.store(artifacts)) {
				assertPoint(value, store.findPoint(16, 0).orElseThrow(), 16, 0);
				assertEquals(1, store.stats().pageRebuilds(), Arrays.toString(damage));
			}
			assertArrayEquals(intact, Files.readAllBytes(page), Arrays.toString(damage));
		}
	}

	/** The node rows of earlier builds are read in blocks, but a block takes only what the stream has. The earlier defect stays the first. */
	@Test
	void aBadRowInFrontOfADamagedStreamIsTheFirstFailure() throws Exception {
		LongOpenHashSet cross = line(-272, 272, -16);
		for (int z = -272; z <= 272; z++) cross.add(pack(-16, z));
		var value = this.field(cross, -16, -16, false);
		var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
		byte[] bytes = nodeRows(value);
		int nodes = value.region().nodeCount(), rows = bytes.length - 16 * nodes;
		assertTrue(nodes > 1024, "more than two blocks of 8 KiB");
		assertEquals(value.key(), codec.deserialize(bytes).key());
		for (int row : new int[] {0, 511, 512, 700, nodes - 1}) {
			byte[] bad = bytes.clone();
			ByteBuffer.wrap(bad).putInt(rows + 16 * row + 12, nodes);
			for (int end : new int[] {rows + 16 * row + 16, rows + 16 * row + 16 + 5}) {
				if (end > bad.length) continue;
				var damaged = assertThrows(IOException.class, () -> codec.readFrom(endingWithDamage(bad, end), bad.length));
				assertEquals("Geodesic geometry failed full validation: Invalid geodesic region: invalid source ordinal or distance",
					damaged.getMessage(), "row " + row);
			}
			int inside = rows + 16 * row + 9;
			assertEquals("damaged stream", assertThrows(IOException.class,
				() -> codec.readFrom(endingWithDamage(bytes, inside), bytes.length)).getMessage());
		}
	}

	/** Gives the bytes in front of the end, however long the request is, and then fails. */
	private static InputStream endingWithDamage(byte[] bytes, int end) {
		return new InputStream() {
			private int position;

			@Override public int read() throws IOException {
				if (this.position == end) throw new IOException("damaged stream");
				return Byte.toUnsignedInt(bytes[this.position++]);
			}

			@Override public int read(byte[] target, int offset, int length) throws IOException {
				if (length == 0) return 0;
				if (this.position == end) throw new IOException("damaged stream");
				int count = Math.min(length, end - this.position);
				System.arraycopy(bytes, this.position, target, offset, count);
				this.position += count;
				return count;
			}
		};
	}

	@Test
	void coldPointReadsUseOnlyTheIndexedPageAndOwnerAndHandleNegativePageEdges() throws Exception {
		LongOpenHashSet cross = line(-272, 272, -16);
		for (int z = -272; z <= 272; z++) cross.add(pack(-16, z));
		GeodesicOwnership value = this.field(cross, -16, -16, false);
		HydrologyArtifactStore artifacts = this.reader("negative-pages");
		try (var store = this.store(artifacts)) {
			assertFalse(Files.exists(index(artifacts)));
			assertEquals(0, store.stats().catalogReads());
			store.publish(value);
		}
		this.samples.set(0);
		try (var reopened = this.store(artifacts)) {
			assertEquals(0, reopened.stats().pageReads());
			for (int[] point : new int[][] { {-4096, -256}, {-256, -4096}, {-16, -256}, {-256, -16}, {4096, -256}, {-256, 4096} }) {
				assertPoint(value, reopened.findPoint(point[0], point[1]).orElseThrow(), point[0], point[1]);
			}
			assertEquals(0, reopened.stats().geometryLoads(), "normal indexed reads decoded the whole ownership field");
			assertEquals(1, reopened.coarseSample(0, -1));
			assertEquals(0, reopened.coarseSample(0, 0));
			for (int i = 100; i < 120; i++) {
				assertTrue(reopened.findPoint(i * 4096, 0).isEmpty());
				assertEquals(-1, reopened.coarseSample(i * 16, 0));
			}
			// Four of the six points share page (-1, -1). Two more coarse queries and twenty empty pages follow.
			assertEquals(25, reopened.stats().cachedPages());
			assertEquals(25, reopened.stats().pageReads());
			assertEquals(0, reopened.stats().geometryLoads(), "unknown ocean queries scanned full field files");
			assertThrows(IllegalArgumentException.class, () -> reopened.findPoint(1, 0));
			assertEquals(value.key(), reopened.findContaining(-16, -256).orElseThrow().key());
		}
		assertEquals(0, this.samples.get());
	}

	@Test
	void multipleRegionsSurviveAnotherScopedWriterAndConflictsPublishNothing() throws Exception {
		LongOpenHashSet all = line(0, 32, 0); all.addAll(line(256, 288, 32)); all.addAll(line(512, 544, 64));
		GeodesicOwnership a = this.field(all, 0, 0, false), b = this.field(all, 256, 32, false), c = this.field(all, 512, 64, false);
		HydrologyArtifactStore artifacts = this.reader("multiple");
		try (var first = this.store(artifacts); var second = this.store(artifacts)) {
			first.publish(a); second.publish(b); first.publish(c);
		}
		try (var reopened = this.store(artifacts)) {
			assertPoint(a, reopened.findPoint(0, 0).orElseThrow(), 0, 0);
			assertPoint(b, reopened.findPoint(4096, 512).orElseThrow(), 4096, 512);
			assertPoint(c, reopened.findPoint(8192, 1024).orElseThrow(), 8192, 1024);
			Map<String, String> before = tree(artifacts.directory());
			var overlapping = this.field(all, 0, 0, true);
			assertThrows(IOException.class, () -> reopened.publish(overlapping));
			assertEquals(before, tree(artifacts.directory()));
			var contradictory = this.field(new LongOpenHashSet(new long[] {pack(8, 1)}), 8, 1, false);
			assertThrows(IOException.class, () -> reopened.publish(contradictory));
			assertEquals(before, tree(artifacts.directory()));
		}
	}

	@Test
	void missingAndCorruptProjectionsRebuildWithoutTerrainOrHydrology() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		assertTrue(value.key().fileName().endsWith(".domain.rtfh"), "the geometry fixture uses the current artifact name");
		for (String damage : List.of("missing-page", "corrupt-page", "missing-owner", "corrupt-owner")) {
			HydrologyArtifactStore artifacts = this.reader(damage);
			try (var store = this.store(artifacts)) { store.publish(value); }
			Path target = index(artifacts).resolve("pages/0_0.page");
			if (damage.endsWith("owner")) try (var files = Files.list(index(artifacts).resolve("owners"))) { target = files.findFirst().orElseThrow(); }
			ArtifactFingerprint geometry = ArtifactFingerprint.hash(Files.readAllBytes(artifacts.directory().resolve(value.key().fileName())));
			if (damage.startsWith("missing")) Files.delete(target); else flipLast(target);
			this.samples.set(0);
			try (var reopened = this.store(artifacts)) {
				String recovery = "geometry recovery reads the .rtfh source for " + damage;
				var recovered = assertDoesNotThrow(() -> reopened.findPoint(16, 0), recovery);
				assertTrue(recovered.isPresent(), recovery);
				assertPoint(value, recovered.orElseThrow(), 16, 0);
			}
			assertTrue(Files.isRegularFile(target), damage);
			assertEquals(geometry, ArtifactFingerprint.hash(Files.readAllBytes(artifacts.directory().resolve(value.key().fileName()))));
			assertEquals(0, this.samples.get(), damage);
		}
	}

	/**
	 * Review 2, minor 8: after a crash during a publication a region's pages may be missing. The first reader that rebuilds one of
	 * them from the region's geometry writes the region's other missing pages with the same reading of the geometry, so the
	 * readers after it read page files instead of decoding the geometry again for each page. The pages are the ones a complete
	 * publication writes.
	 */
	@Test
	void theMissingPagesOfARegionAreRebuiltFromOneReadOfItsGeometry() throws Exception {
		GeodesicOwnership wide = this.field(line(0, 600, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("missing-pages");
		try (var store = this.store(artifacts)) { store.publish(wide); }
		Path pages = index(artifacts).resolve("pages");
		Map<String, String> written = tree(pages);
		assertTrue(written.size() >= 3, "the region lies on several pages: " + written.keySet());
		try (var files = Files.list(pages)) { for (Path page : files.toList()) Files.delete(page); }
		this.samples.set(0);
		try (var reopened = this.store(artifacts)) {
			assertPoint(wide, reopened.findPoint(16, 0).orElseThrow(), 16, 0);
			assertPoint(wide, reopened.findPoint(16 * 590, 0).orElseThrow(), 16 * 590, 0);
			assertEquals(1, reopened.stats().geometryLoads(), "a missing page was rebuilt from another read of the region's geometry");
		}
		assertEquals(written, tree(pages), "the pages rebuilt differ from the ones the publication wrote");
		assertEquals(0, this.samples.get());
	}

	/** Two readers of missing pages of one region: the one that waited for the other's rebuild reads the page that one wrote. */
	@Test
	void aReaderThatWaitedForAnotherReadersRebuildReadsThePageItWrote() throws Exception {
		GeodesicOwnership wide = this.field(line(0, 600, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("missing-pages-two-readers");
		try (var store = this.store(artifacts)) { store.publish(wide); }
		Path pages = index(artifacts).resolve("pages");
		try (var files = Files.list(pages)) { for (Path page : files.toList()) Files.delete(page); }
		var decoding = new java.util.concurrent.CountDownLatch(1);
		var decode = new java.util.concurrent.CountDownLatch(1);
		var first = new java.util.concurrent.atomic.AtomicReference<Thread>();
		// The first reader's read of the region's geometry waits until the second reader waits for the write lock.
		java.util.function.LongSupplier heap = () -> {
			if (Thread.currentThread() == first.get() && decoding.getCount() > 0) {
				decoding.countDown();
				try {
					assertTrue(TestDeadlines.await(decode, 60, TimeUnit.SECONDS), "test did not release the first reader");
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError("first reader was interrupted", interrupted);
				}
			}
			return 1L << 40;
		};
		var failures = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
		var answers = new java.util.concurrent.ConcurrentHashMap<Integer, GeodesicOwnershipStore.Point>();
		try (var reopened = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, heap)) {
			Thread a = new Thread(() -> {
				try { answers.put(16, reopened.findPoint(16, 0).orElseThrow()); } catch (Throwable thrown) { failures.add(thrown); }
			}, "first-reader");
			first.set(a);
			a.start();
			assertTrue(TestDeadlines.await(decoding, 60, TimeUnit.SECONDS), "the first reader rebuilds its page");
			Thread b = new Thread(() -> {
				try { answers.put(16 * 590, reopened.findPoint(16 * 590, 0).orElseThrow()); } catch (Throwable thrown) { failures.add(thrown); }
			}, "second-reader");
			b.start();
			awaitParkedIn(b, "ReentrantLock$Sync");
			decode.countDown();
			TestDeadlines.join(a, 60, TimeUnit.SECONDS);
			TestDeadlines.join(b, 60, TimeUnit.SECONDS);
			assertTrue(failures.isEmpty(), failures.toString());
			assertPoint(wide, answers.get(16), 16, 0);
			assertPoint(wide, answers.get(16 * 590), 16 * 590, 0);
			assertEquals(1, reopened.stats().geometryLoads(), "the reader that waited decoded the region again");
		} finally {
			decode.countDown();
		}
	}

	@Test
	void aMissingCorruptOrFutureCatalogIsRejectedWithoutWriting() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		for (String damage : List.of("missing", "checksum", "future")) {
			HydrologyArtifactStore artifacts = this.reader("catalog-" + damage);
			try (var store = this.store(artifacts)) { store.publish(value); }
			Path catalog = index(artifacts).resolve("catalog.bin");
			switch (damage) {
				case "missing" -> Files.delete(catalog);
				case "checksum" -> flipLast(catalog);
				case "future" -> {
					byte[] changed = Files.readAllBytes(catalog);
					ByteBuffer header = ByteBuffer.wrap(changed);
					header.putInt(Integer.BYTES, header.getInt(Integer.BYTES) + 1);
					rehash(changed);
					Files.write(catalog, changed);
				}
				default -> throw new AssertionError(damage);
			}
			Map<String, String> before = tree(artifacts.directory());
			try (var reopened = this.store(artifacts)) {
				assertThrows(IOException.class, () -> reopened.findPoint(0, 0), damage);
			}
			assertEquals(before, tree(artifacts.directory()), damage);
		}
	}

	@Test
	void aTruncatedPendingGeometryIsRejectedWithoutDeletingTheIntent() throws Exception {
		HydrologyArtifactStore artifacts = this.reader("truncated-pending");
		var first = this.field(line(0, 32, 0), 0, 0, false);
		var second = this.field(line(512, 544, 0), 512, 0, false);
		try (var store = this.store(artifacts)) {
			store.publish(first);
			store.probe(stage -> {
				if (stage == GeodesicOwnershipStore.Stage.GEOMETRY_VERIFIED) throw new CancellationException("test interruption");
			});
			assertThrows(CancellationException.class, () -> store.publish(second));
		}
		var geometry = artifacts.directory().resolve(second.key().fileName());
		byte[] encoded = Files.readAllBytes(geometry);
		Files.write(geometry, Arrays.copyOf(encoded, encoded.length - 1));
		assertTrue(Files.isRegularFile(index(artifacts).resolve("publication.pending")));
		Map<String, String> before = tree(artifacts.directory());
		try (var reopened = this.store(artifacts)) {
			assertThrows(IOException.class, () -> reopened.findPoint(0, 0));
			assertThrows(IOException.class, () -> reopened.publish(second));
		}
		assertEquals(before, tree(artifacts.directory()));
	}

	@Test
	void aWriterCanRetryItsExactUncommittedIntent() throws Exception {
		HydrologyArtifactStore artifacts = this.reader("resume-matching-intent");
		var value = this.field(line(0, 32, 0), 0, 0, false);
		try (var store = this.store(artifacts)) {
			store.probe(stage -> {
				if (stage == GeodesicOwnershipStore.Stage.GEOMETRY_VERIFIED) throw new CancellationException("test interruption");
			});
			assertThrows(CancellationException.class, () -> store.publish(value));
		}
		Map<String, String> before = tree(artifacts.directory());
		try (var reopened = this.store(artifacts)) {
			assertThrows(IOException.class, () -> reopened.findPoint(0, 0));
			var other = this.field(line(512, 544, 0), 512, 0, false);
			assertThrows(IOException.class, () -> reopened.publish(other));
			assertEquals(before, tree(artifacts.directory()));
			assertEquals(value.key(), reopened.publish(value));
		}
		assertFalse(Files.exists(index(artifacts).resolve("publication.pending")));
		try (var reopened = this.store(artifacts)) {
			assertPoint(value, reopened.findPoint(0, 0).orElseThrow(), 0, 0);
		}
	}

	@Test
	void importWritesTheSameFilesAsSerialPagePublicationIncludingSharedPages() throws Exception {
		var land = line(0, 800, 0);
		land.addAll(line(0, 32, 64));
		land.addAll(line(512, 544, 96));
		var regions = List.of(this.field(land, 0, 0, true), this.field(land, 0, 64, false), this.field(land, 512, 96, false));
		var serial = this.reader("serial");
		var imported = this.reader("import");
		try (var reference = GeodesicOwnershipStore.checkpointed(serial, WORLD, SEED, PRESET, () -> Long.MAX_VALUE, () -> {});
				var store = this.store(imported)) {
			for (var region : regions) {
				reference.publish(region);
				store.publish(region);
				assertEquals(tree(serial.directory()), tree(imported.directory()));
			}
		}
	}

	@ParameterizedTest
	@CsvSource({"PAGES_STAGED,0", "PAGES_FORCED,0", "PAGE_PUBLISHED,5", "RENAMES_FORCED,10"})
	void interruptedImportAnswersFromTheCommittedGeometry(GeodesicOwnershipStore.Stage stop, int expectedPages) throws Exception {
		var value = this.field(line(0, 800, 0), 0, 0, false);
		var artifacts = this.reader("stop-" + stop);
		Path pages = index(artifacts).resolve("pages");
		var renamed = new AtomicInteger();
		try (var store = this.store(artifacts)) {
			store.probe(stage -> {
				if (stage == GeodesicOwnershipStore.Stage.PAGE_PUBLISHED) renamed.incrementAndGet();
				if (stage == stop && renamed.get() == expectedPages) throw new CancellationException("interrupted import");
			});
			assertThrows(CancellationException.class, () -> store.publish(value));
		}
		assertTrue(Files.isRegularFile(index(artifacts).resolve("publication.pending")));
		assertEquals(expectedPages, tree(pages).size());
		// A process exit can leave even an incomplete temporary frame behind.
		var orphan = StoreFiles.stage(pages, "0_0.page", new byte[0], null, false);
		try (var cold = this.store(artifacts)) {
			if (expectedPages < 10) assertNull(cold.screenView().page(0, 0));
			for (int x = 0; x <= 800 * 16; x += 16) assertPoint(value, cold.findPoint(x, 0).orElseThrow(), x, 0);
			assertTrue(cold.findPoint(0, 16).isEmpty());
			assertEquals(value.key(), cold.publish(value));
			assertEquals(0L, Files.size(orphan));
		}
	}

	@Test
	void allStagedPagesAreForcedTogetherBeforeOrderedRenamesAndOneFinalForce() throws Exception {
		var value = this.field(line(0, 800, 0), 0, 0, false);
		var artifacts = this.reader("force-order");
		Path pages = index(artifacts).resolve("pages");
		var names = new ArrayList<String>();
		for (int z = -1; z <= 0; z++) for (int x = -1; x <= 3; x++) names.add(x + "_" + z + ".page");
		var forced = ConcurrentHashMap.<String>newKeySet();
		var workers = ConcurrentHashMap.<Thread>newKeySet();
		var together = new CountDownLatch(2);
		var active = new AtomicInteger();
		var peak = new AtomicInteger();
		var renamed = new AtomicInteger();
		var finalForces = new AtomicInteger();
		try (var store = this.store(artifacts)) {
			store.pageForce = (path, finalName) -> {
				if (finalName) {
					assertEquals(names.size(), renamed.get());
					assertEquals(pages.resolve(names.getLast()), path);
					assertTrue(Files.exists(index(artifacts).resolve("publication.pending")));
					StoreFiles.forcePage(path, true);
					finalForces.incrementAndGet();
					return;
				}
				assertFalse(Thread.currentThread().isVirtual());
				workers.add(Thread.currentThread());
				peak.accumulateAndGet(active.incrementAndGet(), Math::max);
				try {
					assertEquals(0, renamed.get());
					assertTrue(path.toString().endsWith(StoreFiles.TEMPORARY_SUFFIX));
					try (var entries = Files.list(pages)) {
						assertEquals(names.size(), entries.filter(p -> p.toString().endsWith(StoreFiles.TEMPORARY_SUFFIX)).count());
					}
					together.countDown();
					assertTrue(TestDeadlines.await(together, 10, TimeUnit.SECONDS));
					StoreFiles.forcePage(path, false);
					String name = path.getFileName().toString();
					assertTrue(forced.add(name.substring(0, name.indexOf(".page.") + 5)));
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				} finally {
					active.decrementAndGet();
				}
			};
			store.probe(stage -> {
				if (stage != GeodesicOwnershipStore.Stage.PAGE_PUBLISHED) return;
				assertEquals(0, active.get());
				assertEquals(java.util.Set.copyOf(names), forced);
				assertTrue(Files.isRegularFile(pages.resolve(names.get(renamed.getAndIncrement()))));
			});
			store.publish(value);
		}
		assertTrue(peak.get() >= 2 && peak.get() <= 8);
		assertTrue(workers.size() <= 8);
		assertEquals(1, finalForces.get());
		assertFalse(Files.exists(index(artifacts).resolve("publication.pending")));
		assertEquals(java.util.Set.copyOf(names), tree(pages).keySet());
	}

	@Test
	void aFailedForceDrainsAllPagesAndReportsTheFirstInPublicationOrder() throws Exception {
		var value = this.field(line(0, 800, 0), 0, 0, false);
		var artifacts = this.reader("force-failure");
		var first = new IOException("first page");
		var second = new CountDownLatch(1);
		var finished = new AtomicInteger();
		try (var store = this.store(artifacts)) {
			store.pageForce = (path, renamed) -> {
				try {
					assertFalse(renamed);
					String name = path.getFileName().toString();
					if (name.startsWith("-1_-1.page.")) {
						assertTrue(TestDeadlines.await(second, 10, TimeUnit.SECONDS));
						throw first;
					}
					if (name.startsWith("0_-1.page.")) {
						second.countDown();
						throw new IOException("second page");
					}
					StoreFiles.forcePage(path, false);
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				} finally {
					finished.incrementAndGet();
				}
			};
			assertSame(first, assertThrows(IOException.class, () -> store.publish(value)));
			assertEquals(10, finished.get());
			assertTrue(tree(index(artifacts).resolve("pages")).isEmpty());
			assertTrue(Files.isRegularFile(index(artifacts).resolve("publication.pending")));
			for (int x = 0; x <= 800 * 16; x += 16) assertPoint(value, store.findPoint(x, 0).orElseThrow(), x, 0);
		}
	}

	@Test
	void anInterruptedPublicationKeepsItsIntentAndExposesOnlyCommittedGeometry() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		for (var stage : GeodesicOwnershipStore.Stage.values()) {
			HydrologyArtifactStore artifacts = this.reader("interrupted-" + stage);
			try (var store = this.store(artifacts)) {
				store.probe(at -> { if (at == stage) throw new CancellationException("test interruption"); });
				assertThrows(CancellationException.class, () -> store.publish(value));
			}
			Path pending = index(artifacts).resolve("publication.pending");
			byte[] intent = Files.readAllBytes(pending);
			this.samples.set(0);
			try (var reopened = this.store(artifacts)) {
				if (stage.ordinal() < GeodesicOwnershipStore.Stage.CATALOG_PUBLISHED.ordinal()) {
					assertThrows(IOException.class, () -> reopened.findPoint(0, 0));
				} else {
					assertPoint(value, reopened.findPoint(0, 0).orElseThrow(), 0, 0);
				}
			}
			assertArrayEquals(intent, Files.readAllBytes(pending));
			assertEquals(0, this.samples.get());
		}
	}

	@Test
	void foreignAndFutureDerivedDataAreProtectedAndNeverBecomeUnowned() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		for (boolean future : new boolean[] { false, true }) {
			HydrologyArtifactStore artifacts = this.reader("protected-" + future);
			try (var store = this.store(artifacts)) { store.publish(value); }
			Path page = index(artifacts).resolve("pages/0_0.page");
			byte[] changed = Files.readAllBytes(page);
			if (future) ByteBuffer.wrap(changed).putInt(4, 3); else changed[12] ^= 1;
			rehash(changed); Files.write(page, changed);
			try (var reopened = this.store(artifacts)) { assertThrows(IOException.class, () -> reopened.findPoint(0, 0)); }
			assertArrayEquals(changed, Files.readAllBytes(page));
			try (var foreign = new GeodesicOwnershipStore(artifacts, ArtifactFingerprint.hashUtf8("another world"), SEED, PRESET)) {
				assertThrows(IOException.class, () -> foreign.findPoint(0, 0));
			}
		}
	}

	@Test
	void lowHeapRefusesBeforeFullDecodeAndDoesNotRetireACompletedPendingGeometry() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("low-heap");
		try (var store = this.store(artifacts)) {
			store.probe(at -> { if (at == GeodesicOwnershipStore.Stage.GEOMETRY_VERIFIED) Thread.currentThread().interrupt(); });
			try { assertThrows(CancellationException.class, () -> store.publish(value)); }
			finally { Thread.interrupted(); }
		}
		Map<String, String> before = tree(artifacts.directory());
		try (var limited = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, () -> 0L)) {
			var refusal = assertThrows(GeodesicOwnershipStore.MemoryRefusedException.class, () -> limited.load(value.key()));
			assertTrue(refusal.requiredBytes() > refusal.availableBytes());
			assertEquals(0L, refusal.availableBytes());
			assertEquals(0, limited.stats().geometryLoads());
			assertThrows(IOException.class, () -> limited.findPoint(0, 0));
			assertEquals(before, tree(artifacts.directory()));
		}
		try (var reopened = this.store(artifacts)) { assertThrows(IOException.class, () -> reopened.findPoint(0, 0)); }
	}

	@Test
	void sourceFreeLandKeepsItsIndependentOwnerAndIsDistinctFromAnUnknownPoint() throws Exception {
		GeodesicOwnership value = this.field(new LongOpenHashSet(new long[] {pack(1, 1), pack(2, 1)}), 1, 1, false);
		assertEquals(LandmassKind.FINE_ONLY, value.isolatedOwner().canonicalKind().orElseThrow());
		HydrologyArtifactStore artifacts = this.reader("source-free");
		try (var store = this.store(artifacts)) { store.publish(value); }
		try (var reopened = this.store(artifacts)) {
			var point = reopened.findPoint(16, 16).orElseThrow();
			assertPoint(value, point, 16, 16);
			assertNotNull(point.owner());
			assertNull(point.coarseSite());
			assertEquals(-1, point.distanceSteps());
			assertPoint(value, reopened.findPoint(32, 16).orElseThrow(), 32, 16);
			assertTrue(reopened.findPoint(16, 32).isEmpty());
			assertEquals(0, reopened.coarseSample(0, 0));
		}
	}

	/**
	 * Follow-up 6: free heap counts uncollected garbage, so a store used without a lock others wait on takes the shared admission
	 * collection once before it refuses a geometry read; a lasting shortage is still refused.
	 */
	@Test
	void aShortReadingTakesTheSharedCollectionOnceBeforeItRefuses() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("collected-heap");
		try (var store = this.store(artifacts)) { store.publish(value); }
		AtomicLong heap = new AtomicLong();
		var collector = new AdmissionCollector(System::nanoTime, () -> heap.set(1L << 30));
		try (var collecting = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, heap::get, collector)) {
			assertEquals(value.key(), collecting.load(value.key()).key());
			assertEquals(1, collector.collections());
		}
		heap.set(0);
		var lasting = new AdmissionCollector(System::nanoTime, () -> {});
		try (var refused = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, heap::get, lasting)) {
			assertThrows(GeodesicOwnershipStore.MemoryRefusedException.class, () -> refused.load(value.key()));
			assertEquals(1, lasting.collections());
		}
	}

	/**
	 * Review M1: a publication holds no lock a reader takes. It is held here at every stage in turn, and at each one another
	 * thread reads points of an earlier region, of the region being published and of unknown ground, a coarse sample, and the
	 * earlier region's complete geometry. Until the catalog is renamed the readers see the store as it was; from then on they see
	 * the new region, on pages the publication has not written yet too.
	 */
	@Test
	void readersAnswerAtEveryStageOfAPublication() throws Exception {
		LongOpenHashSet all = line(0, 288, 0);
		all.addAll(line(0, 288, 64));
		GeodesicOwnership earlier = this.field(all, 0, 0, false), published = this.field(all, 0, 64, false);
		HydrologyArtifactStore artifacts = this.reader("readers-during-publication");
		var reached = new java.util.concurrent.LinkedBlockingQueue<Object>();
		var proceed = new java.util.concurrent.LinkedBlockingQueue<Boolean>();
		Object done = new Object();
		var readers = java.util.concurrent.Executors.newFixedThreadPool(2);
		List<GeodesicOwnershipStore.Stage> stages = new ArrayList<>();
		try (var store = this.store(artifacts)) {
			store.publish(earlier);
			var heldPage = store.cachedPage(pack(0, 0));
			var before = heldPage.runs;
			int added = 64 * GeodesicOwnershipStore.SIDE + 1;
			store.probe(stage -> {
				reached.add(stage);
				try { proceed.take(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			});
			var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread writer = new Thread(() -> {
				try { store.publish(published); } catch (Throwable thrown) { failure.set(thrown); } finally { reached.add(done); }
			}, "publishing");
			writer.start();
			try {
				for (Object at = TestDeadlines.poll(reached, 60, TimeUnit.SECONDS); at != done; at = TestDeadlines.poll(reached, 60, TimeUnit.SECONDS)) {
					assertNotNull(at, "the publication reached its next stage");
					var stage = (GeodesicOwnershipStore.Stage) at;
					stages.add(stage);
					boolean committed = stage.compareTo(GeodesicOwnershipStore.Stage.CATALOG_PUBLISHED) >= 0;
					// At catalog publication both readers can merge the same unwritten pages.
					var across = readers.submit(() -> {
						for (int x : new int[] {16, 4080, 4096, 4112}) {
							assertPoint(earlier, store.findPoint(x, 0).orElseThrow(), x, 0);
							var point = store.findPoint(x, 64 * 16);
							if (committed) assertPoint(published, point.orElseThrow(), x, 64 * 16);
							else assertTrue(point.isEmpty());
							var runs = store.cachedPage(pack(x / GeodesicOwnershipStore.PAGE_BLOCKS, 0)).runs;
							int local = (x / 16) % GeodesicOwnershipStore.SIDE;
							assertTrue(runs.find(local) >= 0);
							assertEquals(committed, runs.find(added - 1 + local) >= 0);
						}
						assertEquals(-1, before.find(added), "the page held before publication was changed");
						return null;
					});
					var read = readers.submit(() -> {
						// First what needs no owner record: a region shown before its catalog entry would send the reader on to its owner.
						assertEquals(committed ? 1 : -1, store.coarseSample(0, 4), "the region was readable before its catalog entry (its coarse sample) at " + stage);
						assertEquals(1, store.coarseSample(0, 0));
						assertPoint(earlier, store.findPoint(16, 0).orElseThrow(), 16, 0);
						var point = store.findPoint(16, 64 * 16);
						if (committed) assertPoint(published, point.orElseThrow(), 16, 64 * 16);
						else assertTrue(point.isEmpty(), "the region was readable before its catalog entry: " + stage);
						assertTrue(store.findPoint(50 * 4096, 0).isEmpty());
						assertEquals(earlier.key(), store.load(earlier.key()).key());
						return null;
					});
					try {
						TestDeadlines.get(read, 60, TimeUnit.SECONDS);
						TestDeadlines.get(across, 60, TimeUnit.SECONDS);
					} catch (java.util.concurrent.ExecutionException failed) {
						if (failed.getCause() instanceof AssertionError assertion) throw assertion;
						throw failed;
					}
					proceed.add(Boolean.TRUE);
				}
			} finally {
				for (int i = 0; i < 16; i++) proceed.add(Boolean.TRUE);
				TestDeadlines.join(writer, 60, TimeUnit.SECONDS);
				readers.shutdownNow();
			}
			assertNull(failure.get());
			assertEquals(List.of(GeodesicOwnershipStore.Stage.INTENT_WRITTEN, GeodesicOwnershipStore.Stage.GEOMETRY_VERIFIED, GeodesicOwnershipStore.Stage.CATALOG_PUBLISHED),
				stages.subList(0, 3));
			assertEquals(List.of(GeodesicOwnershipStore.Stage.PAGES_STAGED, GeodesicOwnershipStore.Stage.PAGES_FORCED), stages.subList(3, 5));
			assertTrue(stages.size() >= 7 && stages.subList(5, stages.size() - 1).stream()
				.allMatch(stage -> stage == GeodesicOwnershipStore.Stage.PAGE_PUBLISHED), stages.toString());
			assertEquals(GeodesicOwnershipStore.Stage.RENAMES_FORCED, stages.getLast());
			assertPoint(published, store.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
			assertSame(before, heldPage.runs, "publication replaced the runs of a page still held by a reader");
		}
		this.samples.set(0);
		try (var reopened = this.store(artifacts)) {
			assertPoint(earlier, reopened.findPoint(16, 0).orElseThrow(), 16, 0);
			assertPoint(published, reopened.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
			assertEquals(0, reopened.stats().geometryLoads(), "every page was written: nothing is rebuilt from geometry");
		}
		assertEquals(0, this.samples.get());
	}

	/**
	 * Review 2, mutant N09: a publication that fails after its catalog rename leaves nothing of itself standing in for the files.
	 * The view is read again from them, the region is answered from what is on disk, and no projection of the failed publication
	 * stays in memory. (The canonical source's publisher tries a failed write again; that retry finds the region catalogued and
	 * writes nothing, so a projection kept now would stand in for the unwritten pages, holding the region, until the next region.)
	 */
	@Test
	void aPublicationThatFailsAfterItsCatalogRenameIsReadAgainFromTheFiles() throws Exception {
		LongOpenHashSet all = line(0, 32, 0);
		all.addAll(line(0, 32, 64));
		GeodesicOwnership earlier = this.field(all, 0, 0, false), published = this.field(all, 0, 64, false);
		HydrologyArtifactStore artifacts = this.reader("failed-after-rename");
		try (var store = this.store(artifacts)) {
			store.publish(earlier);
			store.probe(stage -> {
				if (stage == GeodesicOwnershipStore.Stage.PAGE_PUBLISHED) throw new IllegalStateException("the disk is full");
			});
			assertThrows(IllegalStateException.class, () -> store.publish(published));
			store.probe(stage -> { });
			assertFalse(store.publicationInFlight(), "the failed publication still stands in for the files");
			long catalogReads = store.stats().catalogReads();
			assertPoint(published, store.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
			assertEquals(catalogReads + 1, store.stats().catalogReads(), "the view was not read again from the files");
			assertPoint(earlier, store.findPoint(16, 0).orElseThrow(), 16, 0);
			assertEquals(published.key(), store.publish(published), "a retry finds the region catalogued");
			assertFalse(store.publicationInFlight());
		}
		try (var reopened = this.store(artifacts)) {
			assertPoint(earlier, reopened.findPoint(16, 0).orElseThrow(), 16, 0);
			assertPoint(published, reopened.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
		}
	}

	/**
	 * A reader that finds its page and its owner cached takes no lock: with many chunk threads on one store, a thread descheduled
	 * inside the store's monitor would otherwise hold up every other reader. The monitor is held here for as long as the readers run.
	 */
	@Test
	void aCachedPageAndOwnerAnswerWhileTheStoresMonitorIsHeld() throws Exception {
		GeodesicOwnership field = this.field(line(0, 32, 0), 0, 0, false);
		var readers = java.util.concurrent.Executors.newSingleThreadExecutor();
		try (var store = this.store(this.reader("lock-free-hits"))) {
			store.publish(field);
			assertPoint(field, store.findPoint(16, 0).orElseThrow(), 16, 0);
			assertEquals(1, store.coarseSample(0, 0));
			long pageReads = store.stats().pageReads(), ownerReads = store.stats().ownerReads();
			synchronized (store) {
				var read = readers.submit(() -> {
					for (int x = 0; x <= 32; x++) assertPoint(field, store.findPoint(x * 16, 0).orElseThrow(), x * 16, 0);
					assertEquals(1, store.coarseSample(0, 0));
					assertTrue(store.findPoint(16, 16 * 40).isEmpty());
					return null;
				});
				TestDeadlines.get(read, 60, TimeUnit.SECONDS);
			}
			assertEquals(pageReads, store.stats().pageReads(), "the readers found their page cached");
			assertEquals(ownerReads, store.stats().ownerReads());
		} finally {
			readers.shutdownNow();
		}
	}

	/**
	 * Readers read page and owner files outside every lock a publication holds for long, so a read and a rename of the same file
	 * can meet; on Windows the rename of a file that is open fails. They are kept apart: a reader's file read waits for a rename
	 * in flight, and a rename waits for the reads in flight. Shown by holding each side of the lock that does it.
	 */
	@Test
	void aFileReadAndARenameOfTheSameFileNeverMeet() throws Exception {
		LongOpenHashSet all = line(0, 32, 0);
		all.addAll(line(0, 32, 64));
		GeodesicOwnership first = this.field(all, 0, 0, false), second = this.field(all, 0, 64, false);
		HydrologyArtifactStore artifacts = this.reader("read-and-rename");
		try (var store = this.store(artifacts)) { store.publish(first); }
		try (var store = this.store(artifacts)) {
			// A rename is in flight (the write side is held): a reader that must read its page file waits for it.
			var answer = new java.util.concurrent.atomic.AtomicReference<java.util.Optional<GeodesicOwnershipStore.Point>>();
			var readFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread reader = new Thread(() -> {
				try { answer.set(store.findPoint(16, 0)); } catch (Throwable thrown) { readFailure.set(thrown); }
			}, "reader");
			store.files.writeLock().lock();
			try {
				reader.start();
				awaitParkedIn(reader, "ReentrantReadWriteLock$ReadLock");
				assertNull(answer.get(), "the reader read a file while a rename was in flight");
				assertNull(readFailure.get());
			} finally { store.files.writeLock().unlock(); }
			TestDeadlines.join(reader, 60, TimeUnit.SECONDS);
			assertNull(readFailure.get());
			assertPoint(first, answer.get().orElseThrow(), 16, 0);

			// A read is in flight (the read side is held): the publication's first rename waits for it.
			List<GeodesicOwnershipStore.Stage> stages = new java.util.concurrent.CopyOnWriteArrayList<>();
			store.probe(stages::add);
			var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread writer = new Thread(() -> {
				try { store.publish(second); } catch (Throwable thrown) { failure.set(thrown); }
			}, "writer");
			store.files.readLock().lock();
			try {
				writer.start();
				awaitParkedIn(writer, "ReentrantReadWriteLock$WriteLock");
				assertEquals(List.of(), stages, "a file was renamed while a read was in flight");
			} finally { store.files.readLock().unlock(); }
			TestDeadlines.join(writer, 60, TimeUnit.SECONDS);
			assertNull(failure.get());
			assertPoint(second, store.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
		}
	}

	/** Returns when the thread is parked inside the named lock class, or has ended: a state it stays in until the test acts. */
	private static void awaitParkedIn(Thread thread, String lockClass) throws InterruptedException {
		TestDeadlines.await(() -> {
			if (!thread.isAlive()) return true;
			var state = thread.getState();
			return (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING)
				&& Arrays.stream(thread.getStackTrace()).anyMatch(frame -> frame.getClassName().endsWith(lockClass));
		}, 60, TimeUnit.SECONDS, thread.getName() + " did not park in " + lockClass);
	}

	/** At the count limit, even a cheap page takes a slot. A hit must still protect the oldest page. */
	@Test
	void thePageCacheDropsThePageHitLongestAgo() throws Exception {
		int pageBlocks = GeodesicOwnershipStore.PAGE_BLOCKS;
		int capacity = 25, limit = 1024;
		LongOpenHashSet nodes = new LongOpenHashSet();
		for (int page = 0; page <= capacity; page++) nodes.add(pack(page * GeodesicOwnershipStore.SIDE, 0));
		HydrologyArtifactStore artifacts = this.reader("page-cache");
		List<GeodesicOwnership> fields = new ArrayList<>();
		try (var store = this.store(artifacts)) {
			for (int page = 0; page <= capacity; page++) {
				var field = this.field(nodes, page * GeodesicOwnershipStore.SIDE, 0, false);
				fields.add(field);
				store.publish(field);
			}
		}
		try (var store = this.store(artifacts)) {
			for (int page = 0; page < capacity; page++) assertPoint(fields.get(page), store.findPoint(page * pageBlocks, 0).orElseThrow(), page * pageBlocks, 0);
			assertEquals(capacity, store.stats().pageReads());
			assertEquals(capacity, store.stats().cachedPages());
			assertEquals(0, store.coarseSample(-1, 0));
			assertEquals(capacity + 1, store.stats().cachedPages());
			for (int i = capacity + 1; i < limit; i++) assertTrue(store.findPoint(i * pageBlocks, 0).isEmpty());
			assertEquals(limit, store.stats().cachedPages());
			assertEquals(limit, store.stats().pageReads());
			// Page 0 is hit again, so the next point page must displace page 1.
			assertPoint(fields.get(0), store.findPoint(0, 0).orElseThrow(), 0, 0);
			int x = capacity * pageBlocks;
			assertPoint(fields.get(capacity), store.findPoint(x, 0).orElseThrow(), x, 0);
			assertEquals(limit + 1, store.stats().pageReads());
			assertEquals(limit, store.stats().cachedPages());
			assertPoint(fields.get(0), store.findPoint(0, 0).orElseThrow(), 0, 0);
			assertEquals(limit + 1, store.stats().pageReads(), "the refreshed page was dropped");
			assertPoint(fields.get(1), store.findPoint(pageBlocks, 0).orElseThrow(), pageBlocks, 0);
			assertEquals(limit + 2, store.stats().pageReads(), "the page hit longest ago stayed");
			assertEquals(limit, store.stats().cachedPages());
		}
	}

	@Test
	void fragmentedRunsReachTheByteLimitBeforeThePageLimit() throws Exception {
		var open = new GeodesicPageRuns.Open(GeodesicPageRuns.EMPTY);
		for (int i = 0; i < open.region.length; i++) open.region[i] = i & 1;
		var first = this.field(line(1, 3, 1), 1, 1, false);
		var second = this.field(line(1, 3, 3), 1, 3, false);
		long bytes = 128L + 2_048 + 2 * 384 + 32 + 65_536 * 7 * 4 + 1_072;
		int capacity = 18; // 32 MiB divided by 1,839,056 bytes per page.
		try (var store = this.store(this.reader("fragmented"))) {
			for (int i = 0; i <= capacity; i++) {
				var page = new GeodesicOwnershipStore.Page(WORLD);
				page.regionOrdinal(first.key());
				page.regionOrdinal(second.key());
				page.runs = open.pack(pack(i, 0));
				assertEquals(bytes, page.cacheBytes());
				synchronized (store) { store.cachePage(pack(i, 0), page); }
				assertEquals(Math.min(i + 1, capacity), store.stats().cachedPages());
			}
		}
	}

	private HydrologyArtifactStore reader(String name) throws Exception {
		return HydrologyArtifactStore.at(Files.createDirectories(this.temp.resolve(name)), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.WORLD);
	}
	// A geometry read is admitted against the free heap of the moment, garbage included, and the shared collection may not run
	// then: in a test JVM after heavy tests that refused a publication's 8 MB verification read. The tests that are about heap
	// give their store a supply of their own; for the others, what the heap happens to hold is not what they read for.
	private GeodesicOwnershipStore store(HydrologyArtifactStore artifacts) { return new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, () -> Long.MAX_VALUE); }
	/** Review B m2: the codec admits regions up to the fine-region ceiling (decision 15), beyond the coarse identity limit. */
	@Test
	void theCodecBoundIsTheFineRegionCeiling() throws Exception {
		var value = this.field(line(-16, 17, 0), -16, 0, true);
		var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
		int ceiling = CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes();
		int raw = GeodesicOwnershipCodec.MAXIMUM_BYTES;
		byte[] rows = nodeRows(value);
		// In the historical form the rows alone would fill the entire frame at the new ceiling.
		int rowCapacity = value.region().nodeCount() + (raw - rows.length) / (Long.BYTES + 2 * Integer.BYTES);
		for (byte[] bytes : List.of(codec.serialize(value), rows)) {
			for (int nodes : new int[] {CanonicalLandmassResolver.Limits.PRODUCTION.maxClassifiedNodes() + 1, rowCapacity, ceiling, ceiling + 1}) {
				byte[] prefix = Arrays.copyOf(bytes, Math.min(512, bytes.length));
				// Magic, versions, seed, preset, key and bounds precede the node count.
				ByteBuffer.wrap(prefix).putInt(4 + 4 + 4 + 8 + 2 + PRESET.value().length() + ArtifactFingerprint.BYTE_LENGTH + 16, nodes);
				var header = new ArtifactStreams.Header(value.key(), CompressionCodec.NONE, raw, raw, ArtifactFingerprint.hashUtf8("fixture"), 0);
				if (nodes <= (bytes == rows ? rowCapacity : ceiling)) assertTrue(codec.requiredReadHeapBytes(header, prefix) > 12L * nodes, nodes + " nodes");
				else assertThrows(IOException.class, () -> codec.requiredReadHeapBytes(header, prefix), nodes + " nodes");
			}
		}
	}

	/**
	 * Review B m6: the owner-record bound follows the fine-region ceiling. The record size formula is checked against a
	 * written record, then applied to a fine-only descriptor at the ceiling, which the old 64 MiB bound refused.
	 */
	@Test
	void theOwnerRecordBoundFitsAFineOnlyDescriptorAtTheCeiling() throws Exception {
		GeodesicOwnership value = this.field(line(-16, 17, 0), -16, 0, false);
		HydrologyArtifactStore artifacts = this.reader("owner-bound");
		try (var store = this.store(artifacts)) {
			store.publish(value);
		}
		List<Path> records;
		try (var listed = Files.list(index(artifacts).resolve("owners"))) {
			records = listed.toList();
		}
		assertEquals(1, records.size());
		assertEquals(GeodesicOwnershipStore.ownerRecordBytes(value.owner(0).coarseLandMask().length), Files.size(records.getFirst()));
		int ceiling = CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes();
		assertTrue(GeodesicOwnershipStore.ownerRecordBytes(ceiling) <= GeodesicOwnershipStore.MAX_OWNER_BYTES,
			"a fine-only descriptor at the ceiling fits the owner-record bound");
	}

	private static Path index(HydrologyArtifactStore artifacts) { return artifacts.directory().resolve(GeodesicOwnershipStore.INDEX_DIRECTORY); }
	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static LongOpenHashSet line(int from, int to, int z) {
		LongOpenHashSet points = new LongOpenHashSet(); for (int x = from; x <= to; x++) points.add(pack(x, z)); return points;
	}
	private GeodesicOwnership field(LongOpenHashSet allLand, int seedX, int seedZ, boolean split) {
		TerrainSurfaceSampler sampler = (x, z, sample) -> {
			this.samples.incrementAndGet();
			int land = x % 16 == 0 && z % 16 == 0 && allLand.contains(pack(x / 16, z / 16)) ? 1 : 0;
			sample.set(land, land, .25F, .5F, 0, 0);
		};
		GeodesicLandRegion region = new GeodesicLandRegions(sampler, () -> false).regionAt(seedX * 16, seedZ * 16).orElseThrow();
		CoarseLandObservations observations = CoarseLandObservations.capture(region.bounds(), sampler, () -> false, ignored -> {});
		List<HydrologyDomainDescriptor> owners = new ArrayList<>();
		HydrologyDomainDescriptor isolated = null;
		if (region.coarseSourceCount() > 0) {
			long[] sources = new long[region.coarseSourceCount()]; for (int i = 0; i < sources.length; i++) sources[i] = region.coarseSource(i);
			if (split && sources.length > 1) { owners.add(descriptor(LandmassKind.COARSE, Arrays.copyOf(sources, 1))); owners.add(descriptor(LandmassKind.COARSE, Arrays.copyOfRange(sources, 1, sources.length))); }
			else owners.add(descriptor(LandmassKind.COARSE, sources));
		} else {
			long[] nodes = new long[region.nodeCount()];
			for (int i = 0; i < nodes.length; i++) nodes[i] = region.node(i);
			isolated = descriptor(LandmassKind.FINE_ONLY, nodes);
			owners.add(isolated);
		}
		return GeodesicOwnership.restore(SEED, PRESET, region, owners, source -> split && source > 0 ? 1 : 0, isolated, observations, ignored -> {});
	}
	private static HydrologyDomainDescriptor descriptor(LandmassKind kind, long[] nodes) {
		Arrays.sort(nodes);
		long anchor = nodes[0];
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long node : nodes) {
			if (NearestCoarseLand.compareSigned(node, anchor) < 0) anchor = node;
			int x = HydrologyDomainDescriptor.unpackX(node) * kind.spacing(), z = HydrologyDomainDescriptor.unpackZ(node) * kind.spacing();
			minX = Math.min(minX, x); minZ = Math.min(minZ, z); maxX = Math.max(maxX, x); maxZ = Math.max(maxZ, z);
		}
		int x = HydrologyDomainDescriptor.unpackX(anchor) * kind.spacing(), z = HydrologyDomainDescriptor.unpackZ(anchor) * kind.spacing();
		HydrologyBounds exact = new HydrologyBounds(minX, minZ, maxX, maxZ), land = kind == LandmassKind.COARSE ? exact.expand(kind.spacing()) : exact;
		HydrologyBounds sample = land.expand(2 * kind.spacing()); long[] empty = new long[0];
		long hash = HydrologyDomainIntegrity.hash(SEED, PRESET.value(), kind.identityVersion(), x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(SEED, PRESET, x, z, kind.identityVersion()), SEED, PRESET, kind.identityVersion(),
			x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty, hash);
	}
	private static void assertPoint(GeodesicOwnership expected, GeodesicOwnershipStore.Point actual, int blockX, int blockZ) {
		assertEquals(expected.key(), actual.key());
		int index = expected.region().indexOfFine(blockX / 16, blockZ / 16), label = expected.region().sourceOrdinalAtNode(index);
		assertEquals(expected.region().distanceStepsAtNode(index), actual.distanceSteps());
		if (label < 0) assertNull(actual.coarseSite()); else assertEquals(Long.valueOf(expected.region().coarseSource(label)), actual.coarseSite());
		var owner = expected.ownerAtNode(index);
		if (owner == null) assertNull(actual.owner()); else { assertNotNull(actual.owner()); assertEquals(owner.id(), actual.owner().id()); assertEquals(owner.contentHash(), actual.owner().contentHash()); }
	}
	private static Map<String, String> tree(Path root) throws Exception {
		Map<String, String> files = new TreeMap<>();
		try (var paths = Files.walk(root)) { for (Path path : paths.filter(Files::isRegularFile).toList()) files.put(root.relativize(path).toString(), ArtifactFingerprint.hash(Files.readAllBytes(path)).value()); }
		return files;
	}
	private static void flipLast(Path path) throws Exception { byte[] bytes = Files.readAllBytes(path); bytes[bytes.length - 1] ^= 1; Files.write(path, bytes); }
	private static void rehash(byte[] bytes) throws Exception {
		MessageDigest hash = MessageDigest.getInstance("SHA-256"); hash.update(bytes, 0, bytes.length - 32); System.arraycopy(hash.digest(), 0, bytes, bytes.length - 32, 32);
	}
}
