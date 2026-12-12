package io.github.lazybear8372.zoltraak.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lazybear8372.zoltraak.JsonReports;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.JavaMethod;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Status;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class JadxMethodIndex {
	private static final Pattern SOOT_SIGNATURE = Pattern.compile("<([^:]+):\\s+(\\S+)\\s+([^\\s(]+)\\(([^)]*)\\)>");
	private final Map<String, List<ClassRef>> classes = new HashMap<>();
	private final Map<Path, JsonNode> classFiles = new ConcurrentHashMap<>();

	JadxMethodIndex(Path sources) throws IOException {
		Path sourceRoot = sources.toAbsolutePath().normalize();
		var mapping = JsonReports.read(sourceRoot.resolve("mapping.json"), JsonNode.class).path("classes");
		if (!mapping.isArray()) {
			throw new IOException("Invalid JADX mapping at " + sourceRoot.resolve("mapping.json"));
		}
		for (JsonNode entry : mapping) {
			Path file = sourceRoot.resolve(entry.path("json").asText()).normalize();
			if (!file.startsWith(sourceRoot)) {
				throw new IOException("JADX class file is outside its output directory: " + file);
			}
			Set<String> signatures = new HashSet<>();
			for (JsonNode method : entry.path("methods")) {
				signatures.add(method.path("signature").asText());
			}
			classes.computeIfAbsent(entry.path("name").asText(), name -> new ArrayList<>())
				.add(new ClassRef(entry.path("alias").asText(), file, signatures));
		}
	}

	Match find(String signature) throws IOException {
		if (signature == null || signature.isBlank()) {
			return new Match(Status.MISSING_SIGNATURE, null, null);
		}
		var qualified = SOOT_SIGNATURE.matcher(signature.strip());
		if (!qualified.matches()) {
			return new Match(Status.INVALID_SIGNATURE, null, null);
		}
		String id = methodId(qualified.group(3), qualified.group(4), qualified.group(2));
		return find(qualified.group(1), id);
	}

	Match find(String originalClassName, String id) throws IOException {
		var candidates = classes.getOrDefault(originalClassName, List.of()).stream()
			.filter(candidate -> candidate.signatures().contains(id))
			.toList();
		if (candidates.isEmpty()) {
			return new Match(Status.NOT_FOUND, null, null);
		}
		if (candidates.size() > 1) {
			return new Match(Status.AMBIGUOUS, null, null);
		}
		var target = candidates.getFirst();
		JsonNode file = classFiles.get(target.file());
		if (file == null) {
			if (!Files.isRegularFile(target.file())) {
				return new Match(Status.NO_JAVA_CODE, null, null);
			}
			file = JsonReports.read(target.file(), JsonNode.class);
			classFiles.putIfAbsent(target.file(), file);
		}
		var methods = new ArrayList<JsonNode>();
		collectMethods(file, target.alias(), id, methods);
		if (methods.size() > 1) {
			return new Match(Status.AMBIGUOUS, null, null);
		}
		String code = methods.isEmpty() ? null : renderJava(methods.getFirst());
		return code == null ? new Match(Status.NO_JAVA_CODE, null, null)
			: new Match(Status.MAPPED, new JavaMethod(target.alias(), originalClassName, id), code);
	}

	private static void collectMethods(JsonNode node, String alias, String id, List<JsonNode> methods) {
		if (alias.equals(node.path("alias").asText(node.path("name").asText()))) {
			for (JsonNode method : node.path("methods")) {
				if (id.equals(method.path("signature").asText())) {
					methods.add(method);
				}
			}
		}
		for (JsonNode inner : node.path("inner-classes")) {
			collectMethods(inner, alias, id, methods);
		}
	}

	private static String renderJava(JsonNode method) {
		int flags = method.path("access-flags").asInt();
		String declaration = method.path("declaration").asText().strip();
		if (Modifier.isAbstract(flags) || Modifier.isNative(flags) || declaration.isEmpty()) {
			return null;
		}
		var code = new StringBuilder(declaration).append(" {");
		var lines = method.path("lines");
		// JADX's instruction writer starts with an empty line before the first instruction.
		int first = lines.path(0).path("code").asText().isEmpty() ? 1 : 0;
		for (int index = first; index < lines.size(); index++) {
			String line = lines.path(index).path("code").asText();
			if (line.stripLeading().startsWith("throw new UnsupportedOperationException(\"Method not decompiled:")) {
				return null;
			}
			code.append('\n');
			if (!line.isEmpty()) {
				code.append("    ").append(line);
			}
		}
		return code.append("\n}").toString();
	}

	private static String methodId(String name, String parameters, String result) {
		var id = new StringBuilder(name).append('(');
		if (!parameters.isBlank()) {
			for (String type : parameters.split(",")) {
				id.append(descriptor(type.strip()));
			}
		}
		return id.append(')').append(descriptor(result)).toString();
	}

	private static String descriptor(String type) {
		var prefix = new StringBuilder();
		while (type.endsWith("[]")) {
			prefix.append('[');
			type = type.substring(0, type.length() - 2);
		}
		return prefix.append(switch (type) {
			case "boolean" -> "Z";
			case "byte" -> "B";
			case "char" -> "C";
			case "short" -> "S";
			case "int" -> "I";
			case "long" -> "J";
			case "float" -> "F";
			case "double" -> "D";
			case "void" -> "V";
			default -> "L" + type.replace('.', '/') + ";";
		}).toString();
	}

	record Match(Status status, JavaMethod method, String code) {
	}

	private record ClassRef(String alias, Path file, Set<String> signatures) {
	}
}
