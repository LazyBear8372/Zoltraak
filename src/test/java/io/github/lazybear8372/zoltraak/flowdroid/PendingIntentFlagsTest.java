package io.github.lazybear8372.zoltraak.flowdroid;

import static java.lang.classfile.ClassFile.ACC_FINAL;
import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_STATIC;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewPrompt;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.Endpoint;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.PathStep;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.SdkFlags;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Slice;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Status;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import soot.IntType;
import soot.RefType;
import soot.Scene;
import soot.SootClass;
import soot.Value;
import soot.jimple.IntConstant;
import soot.jimple.Jimple;
import soot.jimple.NullConstant;
import soot.jimple.Stmt;

public final class PendingIntentFlagsTest {
	private static final int UPDATE = 134217728;
	private static final int IMMUTABLE = 67108864;
	private static final String OWNER = "android.app.PendingIntent";

	private PendingIntentFlagsTest() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length == 1) {
			verifyUpdateFlag(new PendingIntentFlags(Path.of(args[0])));
			System.out.println("SDK lookup: 134217728 -> FLAG_UPDATE_CURRENT");
			return;
		}
		Path sdk = Files.createTempFile("pending-intent-flags-", ".jar");
		try {
			try (var jar = new JarOutputStream(Files.newOutputStream(sdk))) {
				writeClass(jar, OWNER, Map.of("FLAG_UPDATE_CURRENT", UPDATE, "FLAG_IMMUTABLE", IMMUTABLE));
				writeClass(jar, "android.content.Intent", Map.of("FILL_IN_ACTION", 1, "FLAG_GRANT_READ_URI_PERMISSION", 1));
			}
			var resolver = new PendingIntentFlags(sdk);
			verifyUpdateFlag(resolver);
			int unknown = 1 << 22;
			var combined = resolver.resolve(invoke(OWNER, "getBroadcast", IntConstant.v(UPDATE | IMMUTABLE | unknown | 1)));
			check(combined.names().equals(List.of("FLAG_IMMUTABLE", "FLAG_UPDATE_CURRENT", "Intent.FILL_IN_ACTION"))
				&& combined.unresolvedBits() == unknown, "Combined flags or unmatched bits were decoded incorrectly.");
			check(resolver.resolve(invoke(OWNER, "getService", Jimple.v().newLocal("flags", IntType.v()))) == null,
				"A nonconstant flag was decoded.");
			check(resolver.resolve(invoke("test.Other", "getService", IntConstant.v(UPDATE))) == null,
				"A call to a different class was decoded.");
			check(resolver.resolve(invoke(OWNER, "getService", IntConstant.v(0))).names().isEmpty(),
				"The request code was mistaken for flags.");
		} finally {
			Files.deleteIfExists(sdk);
		}
		System.out.println("PendingIntentFlagsTest passed");
	}

	private static void verifyUpdateFlag(PendingIntentFlags resolver) throws Exception {
		var statement = invoke(OWNER, "getService", IntConstant.v(UPDATE));
		var flags = resolver.resolve(statement);
		check(new SdkFlags(3, UPDATE, List.of("FLAG_UPDATE_CURRENT"), 0).equals(flags), "Wrong SDK name for 134217728.");
		var step = new PathStep("<test.App: void method()>", statement.toString(), flags);
		var endpoint = new Endpoint(statement.getInvokeExpr().getMethodRef().getSignature(), step);
		var slice = new Slice(step.methodSignature(), Status.NOT_FOUND, null, List.of(step));
		var messages = ReviewPrompt.flowMessages(new Flow(endpoint, endpoint, List.of(slice)));
		var json = new ObjectMapper();
		check(json.readTree(messages.getFirst()).at("/slice/steps/0/sdkFlags/names/0").asText().equals("FLAG_UPDATE_CURRENT")
			&& json.readTree(messages.getLast()).at("/source/statement/sdkFlags/value").asInt() == UPDATE,
			"The shared Verifier and Auditor messages lost SDK flags.");
		check(json.readValue("{\"methodSignature\":\"test\",\"jimple\":\"return\"}", PathStep.class).sdkFlags() == null,
			"Reading historical taint steps failed.");
	}

	private static Stmt invoke(String owner, String method, Value flags) {
		var reference = Scene.v().makeMethodRef(new SootClass(owner), method,
			List.of(RefType.v("android.content.Context"), IntType.v(), RefType.v("android.content.Intent"), IntType.v()),
			RefType.v(OWNER), true);
		return Jimple.v().newInvokeStmt(Jimple.v().newStaticInvokeExpr(reference,
			NullConstant.v(), IntConstant.v(UPDATE), NullConstant.v(), flags));
	}

	private static void writeClass(JarOutputStream jar, String name, Map<String, Integer> constants) throws IOException {
		byte[] bytes = ClassFile.of().build(ClassDesc.of(name), builder -> constants.forEach((field, value) ->
			builder.withField(field, ConstantDescs.CD_int, definition -> definition
				.withFlags(ACC_PUBLIC | ACC_STATIC | ACC_FINAL).with(ConstantValueAttribute.of(value)))));
		jar.putNextEntry(new JarEntry(name.replace('.', '/') + ".class"));
		jar.write(bytes);
		jar.closeEntry();
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
