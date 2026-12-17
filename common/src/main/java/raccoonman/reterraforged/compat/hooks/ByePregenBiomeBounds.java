package raccoonman.reterraforged.compat.hooks;

import static org.objectweb.asm.Opcodes.*;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;
import org.objectweb.asm.util.Printer;

/**
 * Verifies the two operations that can return an optimized surface biome:
 * forwarding the original position to vanilla, or returning an identity
 * certificate for that position's eight noise-biome corners.
 */
final class ByePregenBiomeBounds {
	static final String PACKAGE = "com/moepus/byepregen/worldgen/biome/";
	static final String WRAPPER = PACKAGE + "SurfaceBiomeManager";
	static final String PROFILED_WRAPPER = PACKAGE + "ProfiledSurfaceBiomeManager";
	private static final String PROFILED_LOOKUP = PROFILED_WRAPPER + "$ProfiledSurfaceBiomeLookup";
	private static final String LOOKUP = PACKAGE + "SurfaceBiomeLookup";
	private static final String BUILDER = PACKAGE + "SurfaceBiomeCertificateBuilder";
	private static final String CERTIFICATES = PACKAGE + "SurfaceBiomeCertificates";
	private static final String BIOME_MANAGER = "net/minecraft/world/level/biome/BiomeManager";
	private static final String HOLDER = "Lnet/minecraft/core/Holder;";
	private static final String BLOCK_BIOME = "(Lnet/minecraft/core/BlockPos;)" + HOLDER;
	private static final String NOISE_BIOME = "(III)" + HOLDER;

	private final Function<String, InputStream> resources;
	private final Map<String, ClassNode> classes = new HashMap<>();
	private String target;

	private ByePregenBiomeBounds(Function<String, InputStream> resources) {
		this.resources = resources;
	}

	static String failure(String manager, Function<String, InputStream> resources) {
		var proof = new ByePregenBiomeBounds(resources);
		proof.target = manager + "#getBiome" + BLOCK_BIOME;
		try {
			proof.verify(manager);
			return null;
		} catch (IOException | AnalyzerException | RuntimeException | LinkageError failure) {
			return proof.target + " (" + failure.getClass().getSimpleName() + ": " + failure.getMessage() + ")";
		}
	}

	private void verify(String name) throws IOException, AnalyzerException {
		var manager = read(name);
		require(BIOME_MANAGER.equals(manager.superName), "vanilla parent");
		require((manager.access & ACC_FINAL) != 0, "final wrapper");
		require(manager.methods.stream().noneMatch(method -> method.name.equals("getNoiseBiomeAtQuart")
				&& method.desc.equals(NOISE_BIOME)), "inherited quart lookup");

		var lookup = read(LOOKUP);
		require(lookup.interfaces.contains(BIOME_MANAGER + "$NoiseBiomeSource"), "noise source interface");
		onlyConstructor(lookup);
		verifyLookup(lookup);
		verifyBuilder(read(BUILDER));
		verifyCertificates(read(CERTIFICATES));

		onlyConstructor(manager);
		if (name.equals(WRAPPER)) {
			verifyWrapper(manager);
			verifyFactories(manager);
		} else {
			require(name.equals(PROFILED_WRAPPER), "known wrapper");
			verifyProfiledWrapper(manager);
			var profiled = read(PROFILED_LOOKUP);
			require(LOOKUP.equals(profiled.superName) && (profiled.access & ACC_FINAL) != 0, "final profiled lookup");
			require(profiled.methods.stream().noneMatch(method -> method.name.equals("containsQuart")
					&& method.desc.equals("(II)Z")), "inherited quart bounds predicate");
			verifyProfiledLookup(profiled, lookup);
		}
	}

	private void verifyWrapper(ClassNode manager) throws IOException {
		// Vanilla and the wrapper must share the same noise source instance.
		shape(manager, "<init>", "(JL" + PACKAGE + "SurfaceBiomeLookup;)V", ACC_PRIVATE, """
			aload:0 aload:3 lload:1 invokespecial:BiomeManager.<init>:(LBiomeManager$NoiseBiomeSource;J)V aload:0
			aload:3 putfield:Wrapper.lookup:LLookup; return
			""");

		// A non-null certificate supplies the holder. A miss calls vanilla for the original position.
		shape(manager, "getBiome", "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;", ACC_PUBLIC, """
			aload:0 getfield:Wrapper.lookup:LLookup; aload:1 invokevirtual:Lookup.uniformBiome:(LBlockPos;)LHolder;
			astore:2 aload:2 ifnull:vanilla aload:2 goto:returnHolder
			@vanilla aload:0 aload:1 invokespecial:BiomeManager.getBiome:(LBlockPos;)LHolder;
			@returnHolder areturn
			""");
	}

	private void verifyProfiledWrapper(ClassNode manager) throws IOException {
		shape(manager, "<init>", "(JL" + PACKAGE + "ProfiledSurfaceBiomeManager$ProfiledSurfaceBiomeLookup;)V", ACC_PRIVATE, """
			aload:0 aload:3 lload:1 invokespecial:BiomeManager.<init>:(LBiomeManager$NoiseBiomeSource;J)V aload:0
			aload:3 putfield:ProfiledWrapper.profiledLookup:LProfiledLookup; return
			""");

		// Only scalar profiling counters may be changed around the normal selection.
		shape(manager, "getBiome", "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;", ACC_PUBLIC, """
			aload:0 getfield:ProfiledWrapper.profiledLookup:LProfiledLookup; aload:1
			invokevirtual:ProfiledLookup.uniformBiome:(LBlockPos;)LHolder; astore:2 aload:0
			getfield:ProfiledWrapper.profiledLookup:LProfiledLookup; aload:1
			invokevirtual:ProfiledLookup.isInterior:(LBlockPos;)Z ifeq:afterInteriorCount
			@afterInteriorCount aload:2 ifnull:vanilla aload:2 areturn
			@vanilla aload:0 aload:1 invokespecial:BiomeManager.getBiome:(LBlockPos;)LHolder; areturn
			""");
	}

	private void verifyProfiledLookup(ClassNode profiled, ClassNode lookup) throws IOException {
		shape(profiled, "getNoiseBiome", "(III)Lnet/minecraft/core/Holder;", ACC_PUBLIC, """
			aload:0 iload:1 iload:3 invokevirtual:ProfiledLookup.containsQuart:(II)Z ifeq:outer goto:parent
			@outer
			@parent aload:0 iload:1 iload:2 iload:3 invokespecial:Lookup.getNoiseBiome:(III)LHolder; areturn
			""");

		shape(lookup, "isInterior", "(Lnet/minecraft/core/BlockPos;)Z", ACC_FINAL, """
			aload:1 invokevirtual:BlockPos.getX:()I aload:0 getfield:Lookup.minBlockX:I isub
			invokestatic:Lookup.insideInterior:(I)Z ifeq:outside aload:1 invokevirtual:BlockPos.getZ:()I aload:0
			getfield:Lookup.minBlockZ:I isub invokestatic:Lookup.insideInterior:(I)Z ifeq:outside const:1
			goto:returnBoolean
			@outside const:0
			@returnBoolean ireturn
			""");

		// The quart profiling predicate reads only coordinates and the four-quart bound.
		shape(lookup, "containsQuart", "(II)Z", 0, """
			iload:1 aload:0 getfield:Lookup.minQuartX:I isub invokestatic:Lookup.insideChunk:(I)Z ifeq:outside iload:2
			aload:0 getfield:Lookup.minQuartZ:I isub invokestatic:Lookup.insideChunk:(I)Z ifeq:outside const:1
			goto:returnBoolean
			@outside const:0
			@returnBoolean ireturn
			""");
	}

	private void verifyLookup(ClassNode lookup) throws IOException {
		// Block and quart origins come from one chunk. Certificates use the same array and height as lookups.
		shape(lookup, "<init>", "(L" + PACKAGE + "SurfaceBiomeLookup$LookupInput;)V", 0, """
			aload:0 invokespecial:Object.<init>:()V aload:1 invokevirtual:LookupInput.center:()LChunkPos; astore:2
			aload:0 aload:1 invokevirtual:LookupInput.delegate:()LBiomeManager$NoiseBiomeSource;
			putfield:Lookup.delegate:LBiomeManager$NoiseBiomeSource; aload:0 aload:2
			invokevirtual:ChunkPos.getMinBlockX:()I putfield:Lookup.minBlockX:I aload:0 aload:2
			invokevirtual:ChunkPos.getMinBlockZ:()I putfield:Lookup.minBlockZ:I aload:0 aload:2 getfield:ChunkPos.x:I
			invokestatic:QuartPos.fromSection:(I)I putfield:Lookup.minQuartX:I aload:0 aload:1
			invokevirtual:LookupInput.heightAccessor:()LLevelHeightAccessor;
			invokeinterface:LevelHeightAccessor.getMinBuildHeight:()I invokestatic:QuartPos.fromBlock:(I)I
			putfield:Lookup.minQuartY:I aload:0 aload:2 getfield:ChunkPos.z:I invokestatic:QuartPos.fromSection:(I)I
			putfield:Lookup.minQuartZ:I aload:0 aload:1
			invokevirtual:LookupInput.heightAccessor:()LLevelHeightAccessor;
			invokestatic:Lookup.requireQuartHeight:(LLevelHeightAccessor;)I putfield:Lookup.quartHeight:I aload:0
			aload:0 aload:1 invokevirtual:LookupInput.reader:()LFlatReader;
			invokevirtual:Lookup.flatten:(LFlatReader;)[LHolder; putfield:Lookup.flatBiomes:[LHolder; aload:0 aload:0
			getfield:Lookup.flatBiomes:[LHolder; aload:0 getfield:Lookup.quartHeight:I
			invokestatic:Builder.build:([LHolder;I)LCertificates; putfield:Lookup.certificates:LCertificates; return
			""");

		// In-chunk noise lookups read the same table with a clamped local Y. Other quarts use the delegate.
		shape(lookup, "getNoiseBiome", "(III)Lnet/minecraft/core/Holder;", ACC_PUBLIC, """
			iload:1 aload:0 getfield:Lookup.minQuartX:I isub istore:4 iload:3 aload:0 getfield:Lookup.minQuartZ:I isub
			istore:5 iload:4 invokestatic:Lookup.insideChunk:(I)Z ifeq:delegate iload:5
			invokestatic:Lookup.insideChunk:(I)Z ifne:cached
			@delegate aload:0 getfield:Lookup.delegate:LBiomeManager$NoiseBiomeSource; iload:1 iload:2 iload:3
			invokeinterface:BiomeManager$NoiseBiomeSource.getNoiseBiome:(III)LHolder; areturn
			@cached iload:2 aload:0 getfield:Lookup.minQuartY:I isub i2l const:0 aload:0 getfield:Lookup.quartHeight:I
			const:1 isub invokestatic:Math.clamp:(JII)I istore:6 aload:0 getfield:Lookup.flatBiomes:[LHolder; aload:0
			iload:4 iload:6 iload:5 invokevirtual:Lookup.flatIndex:(III)I aaload areturn
			""");

		// Select ((coordinate - 2) >> 2) on each axis. The -1 sentinel falls back to vanilla.
		shape(lookup, "uniformBiome", "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;", ACC_FINAL, """
			aload:1 invokevirtual:BlockPos.getX:()I aload:0 getfield:Lookup.minBlockX:I isub istore:2 aload:1
			invokevirtual:BlockPos.getZ:()I aload:0 getfield:Lookup.minBlockZ:I isub istore:3 iload:2
			invokestatic:Lookup.insideInterior:(I)Z ifeq:outside iload:3 invokestatic:Lookup.insideInterior:(I)Z
			ifne:interior
			@outside aconst_null areturn
			@interior iload:2 const:2 isub const:2 ishr istore:4 iload:3 const:2 isub const:2 ishr istore:5 aload:1
			invokevirtual:BlockPos.getY:()I const:2 isub const:2 ishr istore:6 iload:6 aload:0
			getfield:Lookup.minQuartY:I isub const:1 iadd i2l const:0 aload:0 getfield:Lookup.quartHeight:I
			invokestatic:Math.clamp:(JII)I istore:7 aload:0 getfield:Lookup.certificates:LCertificates; iload:4 iload:7
			iload:5 invokevirtual:Certificates.at:(III)I istore:8 iload:8 const:-1 if_icmpne:certified aconst_null
			goto:returnHolder
			@certified aload:0 getfield:Lookup.flatBiomes:[LHolder; iload:8 aaload
			@returnHolder areturn
			""");

		// The largest flat index (16 × 1024 - 1) must fit in the certificate's signed short.
		shape(lookup, "requireQuartHeight", "(Lnet/minecraft/world/level/LevelHeightAccessor;)I", ACC_PRIVATE | ACC_STATIC, """
			aload:0 invokestatic:Lookup.quartHeight:(LLevelHeightAccessor;)I istore:1 iload:1 ifle:unsupported iload:1
			const:1024 if_icmple:supported
			@unsupported new:IllegalArgumentException dup aload:0 invokeinterface:LevelHeightAccessor.getHeight:()I
			invokedynamic invokespecial:IllegalArgumentException.<init>:(LString;)V athrow
			@supported iload:1 ireturn
			""");

		// Row layout shared by the noise lookup and the certificate builder.
		shape(lookup, "flatIndex", "(III)I", ACC_PRIVATE, """
			iload:1 const:4 imul iload:3 iadd aload:0 getfield:Lookup.quartHeight:I imul iload:2 iadd ireturn
			""");

		// The direct cache contains exactly four quarts on each horizontal axis.
		shape(lookup, "insideChunk", "(I)Z", ACC_PRIVATE | ACC_STATIC, """
			iload:0 iflt:outside iload:0 const:4 if_icmpge:outside const:1 goto:returnBoolean
			@outside const:0
			@returnBoolean ireturn
			""");

		// Both fuzzy corners are inside the cache for local blocks 2–13.
		shape(lookup, "insideInterior", "(I)Z", ACC_PRIVATE | ACC_STATIC, """
			iload:0 const:2 if_icmplt:outside iload:0 const:13 if_icmpgt:outside const:1 goto:returnBoolean
			@outside const:0
			@returnBoolean ireturn
			""");

		// The flat table belongs to this lookup and stores one holder per resolved cache cell.
		shape(lookup, "flatten", "(L" + PACKAGE + "SurfaceBiomeLookup$FlatBiomeReader;)[Lnet/minecraft/core/Holder;", ACC_PRIVATE, """
			const:16 aload:0 getfield:Lookup.quartHeight:I imul anewarray:Holder astore:2 const:0 istore:3
			@xLoop iload:3 const:4 if_icmpge:done const:0 istore:4
			@zLoop iload:4 const:4 if_icmpge:nextX const:0 istore:5
			@yLoop iload:5 aload:0 getfield:Lookup.quartHeight:I if_icmpge:nextZ aload:2 aload:0 iload:3 iload:5
			iload:4 invokevirtual:Lookup.flatIndex:(III)I aload:1 aload:0 getfield:Lookup.minQuartX:I iload:3 iadd
			aload:0 getfield:Lookup.minQuartY:I iload:5 iadd aload:0 getfield:Lookup.minQuartZ:I iload:4 iadd
			invokeinterface:FlatReader.get:(III)LHolder; aastore iinc:5:1 goto:yLoop
			@nextZ iinc:4:1 goto:zLoop
			@nextX iinc:3:1 goto:xLoop
			@done aload:2 areturn
			""");
	}

	private void verifyBuilder(ClassNode builder) throws IOException {
		// The builder borrows the original table and records the same height.
		shape(builder, "<init>", "([Lnet/minecraft/core/Holder;I)V", ACC_PRIVATE, """
			aload:0 invokespecial:Object.<init>:()V aload:0 aload:1 putfield:Builder.flatBiomes:[LHolder; aload:0
			iload:2 putfield:Builder.quartHeight:I return
			""");

		// Build a certificate table from the original array and height.
		shape(builder, "build", "([Lnet/minecraft/core/Holder;I)L" + PACKAGE + "SurfaceBiomeCertificates;", ACC_STATIC, """
			new:Builder dup aload:0 iload:1 invokespecial:Builder.<init>:([LHolder;I)V
			invokevirtual:Builder.build:()LCertificates; areturn
			""");

		// Initialize every certificate column. No entry can remain a default zero.
		shape(builder, "build", "()L" + PACKAGE + "SurfaceBiomeCertificates;", ACC_PRIVATE, """
			aload:0 getfield:Builder.quartHeight:I const:1 iadd istore:1 const:9 iload:1 imul newarray:9 astore:2
			const:0 istore:3 const:0 istore:4
			@xLoop iload:4 const:3 if_icmpge:finish const:0 istore:5
			@zLoop iload:5 const:3 if_icmpge:nextX iload:3 aload:0 aload:2 iload:4 iload:5
			invokevirtual:Builder.buildColumn:([SII)I iadd istore:3 iinc:5:1 goto:zLoop
			@nextX iinc:4:1 goto:xLoop
			@finish new:Certificates dup aload:2 iload:1 iload:3 invokespecial:Certificates.<init>:([SII)V areturn
			""");

		// Write the first holder's index only when the same cube passes the identity proof.
		shape(builder, "buildColumn", "([SII)I", ACC_PRIVATE, """
			const:0 istore:4 const:0 istore:5
			@yLoop iload:5 aload:0 getfield:Builder.quartHeight:I if_icmpgt:finish iload:5 const:1 isub i2l const:0
			aload:0 getfield:Builder.quartHeight:I const:1 isub invokestatic:Math.clamp:(JII)I istore:6 aload:0 iload:2
			iload:6 iload:3 invokevirtual:Builder.flatIndex:(III)I istore:7 aload:0
			getfield:Builder.flatBiomes:[LHolder; iload:7 aaload astore:8 aload:0 iload:2 iload:5 iload:3
			invokevirtual:Builder.certificateIndex:(III)I istore:9 aload:0 aload:8 iload:2 iload:3 iload:5
			invokevirtual:Builder.allCornersMatch:(LHolder;III)Z ifeq:mixed aload:1 iload:9 iload:7 i2s sastore
			iinc:4:1 goto:nextY
			@mixed aload:1 iload:9 const:-1 sastore
			@nextY iinc:5:1 goto:yLoop
			@finish iload:4 ireturn
			""");

		// Cover 2 × 2 horizontal corners at both independently clamped Y levels. Compare holder identities.
		shape(builder, "allCornersMatch", "(Lnet/minecraft/core/Holder;III)Z", ACC_PRIVATE, """
			iload:4 const:1 isub i2l const:0 aload:0 getfield:Builder.quartHeight:I const:1 isub
			invokestatic:Math.clamp:(JII)I istore:5 iload:4 i2l const:0 aload:0 getfield:Builder.quartHeight:I const:1
			isub invokestatic:Math.clamp:(JII)I istore:6 iload:2 istore:7
			@xLoop iload:7 iload:2 const:1 iadd if_icmpgt:identical iload:3 istore:8
			@zLoop iload:8 iload:3 const:1 iadd if_icmpgt:nextX aload:1 aload:0 iload:7 iload:5 iload:8
			invokevirtual:Builder.biomeAt:(III)LHolder; if_acmpne:different aload:1 aload:0 iload:7 iload:6 iload:8
			invokevirtual:Builder.biomeAt:(III)LHolder; if_acmpeq:nextZ
			@different const:0 ireturn
			@nextZ iinc:8:1 goto:zLoop
			@nextX iinc:7:1 goto:xLoop
			@identical const:1 ireturn
			""");

		// Read the holder from the shared flat array and row layout.
		shape(builder, "biomeAt", "(III)Lnet/minecraft/core/Holder;", ACC_PRIVATE, """
			aload:0 getfield:Builder.flatBiomes:[LHolder; aload:0 iload:1 iload:2 iload:3
			invokevirtual:Builder.flatIndex:(III)I aaload areturn
			""");

		// Use exactly the same row layout as getNoiseBiome.
		shape(builder, "flatIndex", "(III)I", ACC_PRIVATE, """
			iload:1 const:4 imul iload:3 iadd aload:0 getfield:Builder.quartHeight:I imul iload:2 iadd ireturn
			""");

		// Index the same three-by-three column layout and extra Y layer as the reader.
		shape(builder, "certificateIndex", "(III)I", ACC_PRIVATE, """
			iload:1 const:3 imul iload:3 iadd aload:0 getfield:Builder.quartHeight:I const:1 iadd imul iload:2 iadd
			ireturn
			""");
	}

	private void verifyCertificates(ClassNode certificates) throws IOException {
		// The record retains the produced array and its indexing height.
		shape(certificates, "<init>", "([SII)V", 0, """
			aload:0 invokespecial:Record.<init>:()V aload:0 aload:1 putfield:Certificates.values:[S aload:0 iload:2
			putfield:Certificates.certificateHeight:I aload:0 iload:3 putfield:Certificates.uniformCount:I return
			""");

		// Fetch the signed index from the producer's column and Y layer.
		shape(certificates, "at", "(III)I", 0, """
			iload:1 const:3 imul iload:3 iadd aload:0 getfield:Certificates.certificateHeight:I imul iload:2 iadd
			istore:4 aload:0 getfield:Certificates.values:[S iload:4 saload ireturn
			""");
	}

	// LookupInput and the reader may evolve independently. Prove the stored normal
	// source is the checked concrete class at each use of the wrapper constructor.
	private void verifyFactories(ClassNode wrapper) throws IOException, AnalyzerException {
		var owners = new ArrayList<ClassNode>();
		owners.add(wrapper);
		if (wrapper.nestMembers != null) {
			for (String member : wrapper.nestMembers) {
				owners.add(read(member));
			}
		}
		boolean seen = false;
		for (var owner : owners) {
			for (var method : owner.methods) {
				var instructions = method.instructions.toArray();
				for (int i = 0; i < instructions.length; i++) {
					if (!(instructions[i] instanceof MethodInsnNode call)
							|| !call.owner.equals(WRAPPER) || !call.name.equals("<init>")) {
						continue;
					}
					String constructorCaller = owner.name + "#" + method.name + method.desc;
					target = constructorCaller;
					var frame = new Analyzer<>(new Origins()).analyze(owner.name, method)[i];
					if (frame == null) {
						continue;
					}
					var source = frame.getStack(frame.getStackSize() - 1).insns;
					require(!source.isEmpty(), "wrapper noise source origin");
					for (var origin : source) {
						target = constructorCaller;
						if (origin instanceof TypeInsnNode allocation && allocation.getOpcode() == NEW
								&& allocation.desc.equals(LOOKUP)) {
							continue;
						}
						require(origin instanceof MethodInsnNode factory && factory.getOpcode() == INVOKESTATIC
								&& factory.owner.equals(LOOKUP) && factory.desc.endsWith(")L" + LOOKUP + ";"),
								"wrapper noise source factory");
						var factory = (MethodInsnNode) origin;
						verifyFactory(read(LOOKUP), factory.name, factory.desc);
					}
					seen = true;
				}
			}
		}
		require(seen, "wrapper constructor call");
	}

	private void verifyFactory(ClassNode lookup, String name, String desc) throws AnalyzerException {
		target = lookup.name + "#" + name + desc;
		var method = method(lookup, name, desc, ACC_STATIC);
		var frames = new Analyzer<>(new Origins()).analyze(lookup.name, method);
		var instructions = method.instructions.toArray();
		boolean seen = false;
		for (int i = 0; i < instructions.length; i++) {
			if (instructions[i].getOpcode() != ARETURN || frames[i] == null) {
				continue;
			}
			var frame = frames[i];
			var origins = frame.getStack(frame.getStackSize() - 1).insns;
			require(!origins.isEmpty() && origins.stream().allMatch(origin ->
					origin instanceof TypeInsnNode allocation && allocation.getOpcode() == NEW
							&& allocation.desc.equals(LOOKUP)), "concrete noise source result");
			seen = true;
		}
		require(seen, "returning lookup factory");
	}

	private static final class Origins extends SourceInterpreter {
		private static final AbstractInsnNode UNKNOWN = new InsnNode(NOP);

		@Override
		public SourceValue merge(SourceValue left, SourceValue right) {
			// SourceInterpreter otherwise drops an empty origin set when it joins
			// an unproved parameter with an allocation on the other branch.
			if (left.insns.isEmpty() == right.insns.isEmpty()) {
				return super.merge(left, right);
			}
			var origins = new HashSet<>(left.insns);
			origins.addAll(right.insns);
			origins.add(UNKNOWN);
			return new SourceValue(Math.min(left.getSize(), right.getSize()), origins);
		}

		private Origins() {
			super(ASM9);
		}

		@Override
		public SourceValue copyOperation(AbstractInsnNode instruction, SourceValue value) {
			return value;
		}

		@Override
		public SourceValue unaryOperation(AbstractInsnNode instruction, SourceValue value) {
			return instruction.getOpcode() == CHECKCAST ? value : super.unaryOperation(instruction, value);
		}
	}

	private ClassNode read(String name) throws IOException {
		var known = classes.get(name);
		if (known != null) {
			return known;
		}
		target = name;
		try (var input = resources.apply("/" + name + ".class")) {
			require(input != null, "class resource missing");
			var node = new ClassNode(ASM9);
			new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
			require(name.equals(node.name), "class resource identity");
			classes.put(name, node);
			return node;
		}
	}

	private void onlyConstructor(ClassNode owner) {
		target = owner.name + "#<init>";
		require(owner.methods.stream().filter(method -> method.name.equals("<init>")).count() == 1,
				"constructor must establish the verified fields");
	}

	private static MethodNode method(ClassNode owner, String name, String desc, int access) {
		int staticFlag = access & ACC_STATIC;
		return owner.methods.stream().filter(method -> method.name.equals(name) && method.desc.equals(desc)
				&& (method.access & access) == access && (method.access & ACC_STATIC) == staticFlag
				&& (method.access & (ACC_ABSTRACT | ACC_NATIVE)) == 0)
				.findFirst().orElseThrow(() -> new IllegalStateException("required method/access missing"));
	}

	/**
	 * Match only the collaborating operations in the proof. Operand and branch
	 * roles are explicit. Debug info, local names, constant encoding widths,
	 * instruction offsets, unrelated members and profiling counter names can vary.
	 */
	private void shape(ClassNode owner, String name, String desc, int access, String expected) throws IOException {
		target = owner.name + "#" + name + desc;
		var method = method(owner, name, desc, access);
		require(method.tryCatchBlocks.isEmpty(), "lookup control flow has an exception handler");

		var labels = new HashMap<LabelNode, Integer>();
		var actual = new ArrayList<AbstractInsnNode>();
		for (var instruction = method.instructions.getFirst(); instruction != null; instruction = instruction.getNext()) {
			if (instruction instanceof LabelNode label) {
				labels.put(label, actual.size());
			} else if (instruction.getOpcode() >= 0 && instruction.getOpcode() != NOP) {
				if (profileCounter(owner, instruction)) {
					for (int i = 0; i < 5; i++) {
						instruction = instruction.getNext();
					}
				} else {
					actual.add(instruction);
				}
			}
		}
		var expectedLabels = new HashMap<String, Integer>();
		var expectedInstructions = new ArrayList<String>();
		for (String token : expected.strip().split("\\s+")) {
			if (token.startsWith("@")) {
				expectedLabels.put(token.substring(1), expectedInstructions.size());
			} else {
				expectedInstructions.add(token);
			}
		}
		require(expectedInstructions.size() == actual.size(), "bounds instruction sequence changed");
		for (int i = 0; i < actual.size(); i++) {
			var instruction = actual.get(i);
			String token = expectedInstructions.get(i);
			if (instruction instanceof JumpInsnNode jump) {
				int colon = token.indexOf(':');
				require(colon >= 0 && token.substring(0, colon).equals(opcode(jump))
						&& labels.get(jump.label).equals(expectedLabels.get(token.substring(colon + 1))),
						"bounds branch changed near " + token);
			} else {
				require(token.equals(describe(instruction)), "bounds operand changed near " + token);
				if (instruction instanceof FieldInsnNode field && field.owner.startsWith(PACKAGE)) {
					checkFinalField(field);
				}
			}
		}
	}

	private void checkFinalField(FieldInsnNode field) throws IOException {
		var owner = read(field.owner);
		require(owner.fields.stream().anyMatch(candidate -> candidate.name.equals(field.name)
				&& candidate.desc.equals(field.desc) && (candidate.access & (ACC_FINAL | ACC_STATIC)) == ACC_FINAL),
				"non-final or absent state " + field.name);
	}

	private static boolean profileCounter(ClassNode owner, AbstractInsnNode instruction) {
		if (!owner.name.equals(PROFILED_WRAPPER) && !owner.name.equals(PROFILED_LOOKUP)) {
			return false;
		}
		var duplicate = instruction.getNext();
		if (!(instruction instanceof VarInsnNode load) || load.getOpcode() != ALOAD || load.var != 0
				|| duplicate == null || duplicate.getOpcode() != DUP
				|| !(duplicate.getNext() instanceof FieldInsnNode get) || get.getOpcode() != GETFIELD
				|| !get.owner.equals(owner.name) || !get.desc.equals("J")) {
			return false;
		}
		var delta = get.getNext();
		var add = delta == null ? null : delta.getNext();
		return add != null && (delta.getOpcode() == LCONST_1 || delta.getOpcode() == LCONST_0
				|| delta instanceof LdcInsnNode literal && literal.cst instanceof Long)
				&& add.getOpcode() == LADD && add.getNext() instanceof FieldInsnNode put
				&& put.getOpcode() == PUTFIELD && put.owner.equals(get.owner)
				&& put.name.equals(get.name) && put.desc.equals(get.desc)
				&& owner.fields.stream().anyMatch(field -> field.name.equals(get.name) && field.desc.equals("J")
						&& (field.access & (ACC_PRIVATE | ACC_FINAL | ACC_STATIC)) == ACC_PRIVATE);
	}

	private static String opcode(AbstractInsnNode instruction) {
		return Printer.OPCODES[instruction.getOpcode()].toLowerCase(Locale.ROOT);
	}

	private static String describe(AbstractInsnNode instruction) {
		int op = instruction.getOpcode();
		if (op >= ICONST_M1 && op <= ICONST_5) {
			return "const:" + (op - ICONST_0);
		}
		if (op == LCONST_0 || op == LCONST_1) {
			return "const:" + (op - LCONST_0) + "L";
		}
		String opcode = opcode(instruction);
		return switch (instruction) {
			case IntInsnNode integer -> (op == BIPUSH || op == SIPUSH ? "const" : opcode) + ":" + integer.operand;
			case LdcInsnNode ldc -> "const:" + ldc.cst + (ldc.cst instanceof Long ? "L" : "");
			case VarInsnNode variable -> opcode + ":" + variable.var;
			case IincInsnNode increment -> opcode + ":" + increment.var + ":" + increment.incr;
			case FieldInsnNode field -> opcode + ":" + abbreviated(field.owner + "." + field.name + ":" + field.desc);
			case MethodInsnNode method -> opcode + ":" + abbreviated(method.owner + "." + method.name + ":" + method.desc);
			case TypeInsnNode type -> opcode + ":" + abbreviated(type.desc);
			default -> opcode;
		};
	}

	private static String abbreviated(String value) {
		return value.replace(PACKAGE, "")
				.replace("net/minecraft/world/level/biome/", "")
				.replace("net/minecraft/world/level/", "")
				.replace("net/minecraft/core/", "")
				.replace("java/lang/", "")
				.replace("ProfiledSurfaceBiomeManager$ProfiledSurfaceBiomeLookup", "ProfiledLookup")
				.replace("ProfiledSurfaceBiomeManager", "ProfiledWrapper")
				.replace("SurfaceBiomeManager", "Wrapper")
				.replace("SurfaceBiomeLookup$LookupInput", "LookupInput")
				.replace("SurfaceBiomeLookup$FlatBiomeReader", "FlatReader")
				.replace("SurfaceBiomeLookup", "Lookup")
				.replace("SurfaceBiomeCertificateBuilder", "Builder")
				.replace("SurfaceBiomeCertificates", "Certificates");
	}

	private static void require(boolean condition, String reason) {
		if (!condition) {
			throw new IllegalStateException(reason);
		}
	}
}
