package io.github.lazybear8372.zoltraak.identifier;

import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_STATIC;

import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.ExternalCall;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class ApkCandidateExtractorTest {
	private static final String OBJECT = "Ljava/lang/Object;";
	private static final String RUNNABLE = "Ljava/lang/Runnable;";
	private static final String SYSTEM = "Ljava/lang/System;";
	private static final String APP = "Ldemo/App;";
	private static final String SUPPORT = "Landroid/support/v4/Support;";
	private static final String ARCH = "Landroid/arch/lifecycle/Arch;";
	private static final String OTHER_LIBRARY = "Lvendor/Other;";

	private ApkCandidateExtractorTest() {
	}

	public static void main(String[] args) throws IOException {
		Path directory = Files.createTempDirectory("candidate-boundary-");
		Path sdk = directory.resolve("android.jar");
		Path apk = directory.resolve("app.apk");
		try {
			writeSdk(sdk);
			writeApk(apk);
			var candidates = new ApkCandidateExtractor(sdk).extract(apk);
			var actualCalls = candidates.externalCalls().stream().map(ExternalCall::method).map(Object::toString)
				.collect(Collectors.toSet());
			check(actualCalls.equals(Set.of("Landroid/support/v4/Support;->open()V", "Landroid/arch/lifecycle/Arch;->observe()V",
				"Ljava/lang/System;->currentTimeMillis()J")), "Unexpected external calls: " + actualCalls);
			check(candidates.externalCalls().stream().allMatch(ExternalCall::declarationResolved),
				"A bundled API or SDK call did not resolve to its declaration.");
			for (var call : candidates.externalCalls()) {
				String caller = call.callers().getFirst().toString();
				check(caller.equals(call.method().owner().equals(ARCH) ? "Lvendor/Other;->forward()V" : "Ldemo/App;->run()V"),
					"Caller context was lost or associated with the wrong API: " + call);
			}
			var callbacks = candidates.callbacks().stream().map(callback -> callback.implementation().toString()).toList();
			check(callbacks.equals(List.of("Ldemo/App;->run()V")), "Unexpected callback implementations: " + callbacks);
		} finally {
			Files.deleteIfExists(apk);
			Files.deleteIfExists(sdk);
			Files.deleteIfExists(directory);
		}
		System.out.println("ApkCandidateExtractorTest passed");
	}

	private static void writeSdk(Path path) throws IOException {
		try (var archive = new ZipOutputStream(Files.newOutputStream(path))) {
			for (Class<?> type : List.of(Object.class, Runnable.class, System.class)) {
				String name = type.getName().replace('.', '/') + ".class";
				archive.putNextEntry(new ZipEntry(name));
				try (var input = type.getResourceAsStream("/" + name)) {
					input.transferTo(archive);
				}
				archive.closeEntry();
			}
		}
	}

	private static void writeApk(Path path) throws IOException {
		var support = new ImmutableClassDef(SUPPORT, ACC_PUBLIC, OBJECT, List.of(RUNNABLE), null, Set.of(), List.of(),
			List.of(method(SUPPORT, "open", ACC_PUBLIC | ACC_STATIC),
				method(SUPPORT, "run", ACC_PUBLIC, invoke(SYSTEM, "nanoTime", "J"), invoke(ARCH, "internal", "V"))));
		var arch = new ImmutableClassDef(ARCH, ACC_PUBLIC, OBJECT, List.of(RUNNABLE), null, Set.of(), List.of(),
			List.of(method(ARCH, "observe", ACC_PUBLIC | ACC_STATIC), method(ARCH, "internal", ACC_PUBLIC | ACC_STATIC),
				method(ARCH, "run", ACC_PUBLIC, invoke(SYSTEM, "gc", "V"))));
		var app = new ImmutableClassDef(APP, ACC_PUBLIC, SUPPORT, List.of(), null, Set.of(), List.of(),
			List.of(method(APP, "run", ACC_PUBLIC, invoke(SUPPORT, "open", "V"), invoke(OTHER_LIBRARY, "forward", "V"),
				invoke(SYSTEM, "currentTimeMillis", "J"))));
		var inheritingApp = new ImmutableClassDef("Ldemo/Inherited;", ACC_PUBLIC, SUPPORT, List.of(), null, Set.of(), List.of(), List.of());
		var other = new ImmutableClassDef(OTHER_LIBRARY, ACC_PUBLIC, OBJECT, List.of(), null, Set.of(), List.of(),
			List.of(method(OTHER_LIBRARY, "forward", ACC_PUBLIC | ACC_STATIC, invoke(ARCH, "observe", "V"))));
		var dex = new ImmutableDexFile(Opcodes.forApi(27), List.of(support, arch, app, inheritingApp, other));
		var buffer = new MemoryDataStore();
		DexPool.writeTo(buffer, dex);
		try (var archive = new ZipOutputStream(Files.newOutputStream(path))) {
			archive.putNextEntry(new ZipEntry("classes.dex"));
			archive.write(buffer.getData());
			archive.closeEntry();
		}
	}

	private static ImmutableMethod method(String owner, String name, int flags, Instruction... statements) {
		var instructions = new ArrayList<>(List.of(statements));
		instructions.add(new ImmutableInstruction10x(Opcode.RETURN_VOID));
		var body = new ImmutableMethodImplementation((flags & ACC_STATIC) == 0 ? 1 : 0, instructions, List.of(), List.of());
		return new ImmutableMethod(owner, name, List.of(), "V", flags, Set.of(), Set.of(), body);
	}

	private static Instruction invoke(String owner, String name, String returnType) {
		return new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0,
			new ImmutableMethodReference(owner, name, List.of(), returnType));
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
