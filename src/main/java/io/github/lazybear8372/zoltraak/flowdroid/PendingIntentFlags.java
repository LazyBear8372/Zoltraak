package io.github.lazybear8372.zoltraak.flowdroid;

import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.SdkFlags;
import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.IntegerEntry;
import java.lang.reflect.AccessFlag;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import soot.IntType;
import soot.jimple.IntConstant;
import soot.jimple.Stmt;

final class PendingIntentFlags {
	private static final String OWNER = "android.app.PendingIntent";
	private static final Set<String> FACTORIES = Set.of("getActivity", "getActivities", "getBroadcast",
		"getForegroundService", "getService");
	private static final int FLAGS_INDEX = 3;
	private final Map<String, Integer> constants = new TreeMap<>();

	PendingIntentFlags(Path androidJar) throws IOException {
		try (var jar = new JarFile(androidJar.toFile())) {
			readConstants(jar, "android/app/PendingIntent.class", "FLAG_", "");
			readConstants(jar, "android/content/Intent.class", "FILL_IN_", "Intent.");
		} catch (IllegalArgumentException failure) {
			throw new IOException("Invalid flag definition in Android SDK JAR " + androidJar, failure);
		}
	}

	SdkFlags resolve(Stmt statement) {
		if (!statement.containsInvokeExpr()) {
			return null;
		}
		var call = statement.getInvokeExpr();
		var method = call.getMethodRef();
		if (!OWNER.equals(method.getDeclaringClass().getName()) || !FACTORIES.contains(method.getName())
			|| call.getArgCount() <= FLAGS_INDEX || !IntType.v().equals(method.getParameterType(FLAGS_INDEX))
			|| !(call.getArg(FLAGS_INDEX) instanceof IntConstant flags)) {
			return null;
		}
		int unresolvedBits = flags.value;
		var names = new ArrayList<String>();
		for (var entry : constants.entrySet()) {
			int bit = entry.getValue();
			if ((flags.value & bit) != 0) {
				names.add(entry.getKey());
				unresolvedBits &= ~bit;
			}
		}
		return new SdkFlags(FLAGS_INDEX, flags.value, List.copyOf(names), unresolvedBits);
	}

	private void readConstants(JarFile jar, String path, String fieldPrefix, String displayPrefix) throws IOException {
		var entry = jar.getJarEntry(path);
		if (entry == null) {
			return;
		}
		try (var input = jar.getInputStream(entry)) {
			var type = ClassFile.of().parse(input.readAllBytes());
			for (var field : type.fields()) {
				String name = field.fieldName().stringValue();
				var flags = field.flags();
				if (!name.startsWith(fieldPrefix) || !field.fieldType().equalsString("I")
					|| !flags.has(AccessFlag.PUBLIC) || !flags.has(AccessFlag.STATIC) || !flags.has(AccessFlag.FINAL)) {
					continue;
				}
				var value = field.findAttribute(Attributes.constantValue());
				if (value.isPresent() && value.get().constant() instanceof IntegerEntry integer
					&& Integer.bitCount(integer.intValue()) == 1) {
					constants.put(displayPrefix + name, integer.intValue());
				}
			}
		}
	}
}
