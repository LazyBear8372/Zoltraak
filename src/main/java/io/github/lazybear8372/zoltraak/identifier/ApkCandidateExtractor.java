package io.github.lazybear8372.zoltraak.identifier;

import static java.lang.classfile.ClassFile.ACC_ABSTRACT;
import static java.lang.classfile.ClassFile.ACC_FINAL;
import static java.lang.classfile.ClassFile.ACC_PROTECTED;
import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_STATIC;

import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.util.DexUtil;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.Callback;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.ExternalCall;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.MethodSignature;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

public final class ApkCandidateExtractor {
	private static final Comparator<MethodSignature> SIGNATURE_ORDER = Comparator.comparing(MethodSignature::toString);
	private final Map<String, ClassInfo> apiClasses;

	public ApkCandidateExtractor(Path androidJar) throws IOException {
		apiClasses = readApiClasses(androidJar);
	}

	public ApkCandidates extract(Path apk) throws IOException {
		try {
			return extractCandidates(readApkClasses(apk));
		} catch (RuntimeException failure) {
			throw new IOException("Could not read DEX from " + apk, failure);
		}
	}

	private ApkCandidates extractCandidates(Map<String, ClassDef> classes) {
		Map<String, ClassInfo> apkClasses = new HashMap<>();
		Map<MethodSignature, Set<MethodSignature>> calls = new HashMap<>();
		for (ClassDef type : classes.values()) {
			boolean includeCallSites = !isBundledAndroidLibrary(type.getType());
			Map<MethodId, Integer> methods = new HashMap<>();
			for (Method method : type.getMethods()) {
				methods.put(MethodId.of(signatureOf(method)), method.getAccessFlags());
				if (includeCallSites) {
					collectCalls(method, calls);
				}
			}
			apkClasses.put(type.getType(), new ClassInfo(type.getSuperclass(), type.getInterfaces(), methods));
		}

		TypeHierarchy hierarchy = new TypeHierarchy(apkClasses, apiClasses);
		Map<ExternalCall, Set<MethodSignature>> resolved = new HashMap<>();
		calls.forEach((target, callers) -> hierarchy.externalCall(target)
			.ifPresent(call -> resolved.computeIfAbsent(call, ignored -> new HashSet<>()).addAll(callers)));
		List<ExternalCall> externalCalls = resolved.entrySet().stream()
			.map(entry -> new ExternalCall(entry.getKey().method(), entry.getKey().declarationResolved(),
				entry.getValue().stream().sorted(SIGNATURE_ORDER).toList()))
			.sorted(Comparator.comparing(ExternalCall::method, SIGNATURE_ORDER))
			.toList();
		return new ApkCandidates(externalCalls, findCallbacks(hierarchy, apkClasses));
	}

	private List<Callback> findCallbacks(TypeHierarchy hierarchy, Map<String, ClassInfo> apkClasses) {
		Map<MethodSignature, Set<MethodSignature>> matches = new HashMap<>();
		for (String type : apkClasses.keySet()) {
			if (isBundledAndroidLibrary(type)) {
				continue;
			}
			for (String ancestor : hierarchy.lineage(type)) {
				if (apkClasses.containsKey(ancestor) || ancestor.equals("Ljava/lang/Object;")) {
					continue;
				}
				for (var declaration : apiClasses.get(ancestor).methods().entrySet()) {
					MethodId method = declaration.getKey();
					int flags = declaration.getValue();
					if (method.name().startsWith("<") || !isVisibleInstanceMethod(flags) || (flags & ACC_FINAL) != 0) {
						continue;
					}
					String owner = hierarchy.declaringOwner(type, method).orElseThrow();
					if (isBundledAndroidLibrary(owner)) {
						continue;
					}
					ClassInfo implementation = apkClasses.get(owner);
					Integer implementationFlags = implementation == null ? null : implementation.methods().get(method);
					if (implementationFlags != null && isVisibleInstanceMethod(implementationFlags)
						&& (implementationFlags & ACC_ABSTRACT) == 0) {
						matches.computeIfAbsent(method.declaredBy(owner), key -> new HashSet<>())
							.add(method.declaredBy(ancestor));
					}
				}
			}
		}
		return matches.entrySet().stream()
			.sorted(Map.Entry.comparingByKey(SIGNATURE_ORDER))
			.map(match -> new Callback(match.getKey(), match.getValue().stream().sorted(SIGNATURE_ORDER).toList()))
			.toList();
	}

	private static Map<String, ClassDef> readApkClasses(Path apk) throws IOException {
		Map<String, ClassDef> classes = new HashMap<>();
		try (ZipFile archive = new ZipFile(apk.toFile())) {
			for (var entry : archive.stream().filter(item -> !item.isDirectory() && item.getName().endsWith(".dex")).toList()) {
				try (var input = archive.getInputStream(entry)) {
					readDexClasses(input.readAllBytes(), classes);
				} catch (RuntimeException failure) {
					throw new IOException("Invalid DEX entry " + entry.getName() + " in " + apk + ": " + failure.getMessage(),
						failure);
				}
			}
		}
		if (classes.isEmpty()) {
			throw new IOException("No DEX classes found in " + apk);
		}
		return classes;
	}

	private static void readDexClasses(byte[] data, Map<String, ClassDef> classes) {
		int offset = 0;
		do {
			DexUtil.verifyDexHeader(data, offset);
			var dex = new DexFileSection(data, offset);
			int size = dex.getFileSize();
			if (size <= 0 || size > data.length - offset) {
				throw new IllegalArgumentException("Invalid DEX file size");
			}
			for (ClassDef type : dex.getClasses()) {
				if (classes.putIfAbsent(type.getType(), type) != null) {
					throw new IllegalArgumentException("Duplicate DEX class " + type.getType());
				}
			}
			offset += size;
		} while (offset < data.length);
	}

	private static Map<String, ClassInfo> readApiClasses(Path androidJar) throws IOException {
		Map<String, ClassInfo> classes = new HashMap<>();
		ClassFile parser = ClassFile.of();
		try (JarFile jar = new JarFile(androidJar.toFile())) {
			var entries = jar.entries();
			while (entries.hasMoreElements()) {
				var entry = entries.nextElement();
				String name = entry.getName();
				if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.equals("module-info.class")) {
					continue;
				}
				try (var input = jar.getInputStream(entry)) {
					var type = parser.parse(input.readAllBytes());
					Map<MethodId, Integer> methods = new HashMap<>();
					for (var method : type.methods()) {
						var key = new MethodId(method.methodName().stringValue(), method.methodType().stringValue());
						methods.put(key, method.flags().flagsMask());
					}
					classes.putIfAbsent(descriptorOf(type.thisClass()), new ClassInfo(
						type.superclass().map(ApkCandidateExtractor::descriptorOf).orElse(null),
						type.interfaces().stream().map(ApkCandidateExtractor::descriptorOf).toList(),
						methods
					));
				}
			}
		} catch (IllegalArgumentException failure) {
			throw new IOException("Invalid class in Android SDK JAR " + androidJar, failure);
		}
		return Map.copyOf(classes);
	}

	private static void collectCalls(Method method, Map<MethodSignature, Set<MethodSignature>> calls) {
		var implementation = method.getImplementation();
		if (implementation == null) {
			return;
		}
		for (var instruction : implementation.getInstructions()) {
			if (instruction.getOpcode().name().startsWith("INVOKE_")
				&& instruction instanceof ReferenceInstruction reference
				&& reference.getReference() instanceof MethodReference target) {
				calls.computeIfAbsent(signatureOf(target), ignored -> new HashSet<>()).add(signatureOf(method));
			}
		}
	}

	private static MethodSignature signatureOf(MethodReference method) {
		String descriptor = "(" + String.join("", method.getParameterTypes()) + ")" + method.getReturnType();
		return new MethodSignature(method.getDefiningClass(), method.getName(), descriptor);
	}

	private static String descriptorOf(ClassEntry entry) {
		return "L" + entry.asInternalName() + ";";
	}

	private static boolean isVisibleInstanceMethod(int flags) {
		return (flags & (ACC_PUBLIC | ACC_PROTECTED)) != 0 && (flags & ACC_STATIC) == 0;
	}

	private static boolean isBundledAndroidLibrary(String owner) {
		return owner.startsWith("Landroid/support/") || owner.startsWith("Landroid/arch/");
	}

	private record MethodId(String name, String descriptor) {
		private static MethodId of(MethodSignature signature) {
			return new MethodId(signature.name(), signature.descriptor());
		}

		private MethodSignature declaredBy(String owner) {
			return new MethodSignature(owner, name, descriptor);
		}
	}

	private record ClassInfo(String superclass, List<String> interfaces, Map<MethodId, Integer> methods) {
	}

	private static final class DexFileSection extends DexBackedDexFile {
		private DexFileSection(byte[] data, int headerOffset) {
			// DEX containers share offsets relative to the physical file.
			super(null, data, 0, false, headerOffset);
		}
	}

	private static final class TypeHierarchy {
		private final Map<String, ClassInfo> apkClasses;
		private final Map<String, ClassInfo> apiClasses;
		private final Map<String, List<String>> lineages = new HashMap<>();

		private TypeHierarchy(Map<String, ClassInfo> apkClasses, Map<String, ClassInfo> apiClasses) {
			this.apkClasses = apkClasses;
			this.apiClasses = apiClasses;
		}

		private Optional<ExternalCall> externalCall(MethodSignature call) {
			MethodId method = MethodId.of(call);
			var declaration = declaringOwner(call.owner(), method);
			if (declaration.isEmpty()) {
				return Optional.of(new ExternalCall(call, false));
			}
			String owner = declaration.get();
			if (apkClasses.containsKey(owner) && !isBundledAndroidLibrary(owner)) {
				return Optional.empty();
			}
			return Optional.of(new ExternalCall(method.declaredBy(owner), true));
		}

		private Optional<String> declaringOwner(String type, MethodId method) {
			// Constructors are declared by the referenced class and cannot be inherited.
			List<String> owners = method.name().startsWith("<") ? List.of(type) : lineage(type);
			for (String owner : owners) {
				ClassInfo info = classInfo(owner);
				if (info != null && info.methods().containsKey(method)) {
					return Optional.of(owner);
				}
			}
			return Optional.empty();
		}

		private List<String> lineage(String owner) {
			return lineages.computeIfAbsent(owner, this::readLineage);
		}

		private List<String> readLineage(String owner) {
			List<String> lineage = new ArrayList<>();
			Set<String> visited = new HashSet<>();
			var pending = new ArrayDeque<String>();
			pending.add(owner);
			while (!pending.isEmpty()) {
				String next = pending.removeFirst();
				ClassInfo info = classInfo(next);
				if (info == null || !visited.add(next)) {
					continue;
				}
				lineage.add(next);
				if (info.superclass() != null) {
					pending.addFirst(info.superclass());
				}
				pending.addAll(info.interfaces());
			}
			return List.copyOf(lineage);
		}

		private ClassInfo classInfo(String owner) {
			return apkClasses.getOrDefault(owner, apiClasses.get(owner));
		}
	}
}
