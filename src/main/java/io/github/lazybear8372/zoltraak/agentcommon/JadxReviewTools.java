package io.github.lazybear8372.zoltraak.agentcommon;

import static io.github.lazybear8372.zoltraak.agentcommon.AndroidFlagLookup.FLAG_TOOL;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lazybear8372.zoltraak.ApkManifest;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewTools.Result;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewTools.Tool;
import io.github.lazybear8372.zoltraak.mapping.JadxOutput;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Status;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class JadxReviewTools implements ReviewTools.Lookup {
	private static final String METHOD_TOOL = "get_java_method";
	private static final String MANIFEST_TOOL = "get_android_manifest";
	private final JadxOutput output;
	private final AndroidFlagLookup flags;
	private final List<Tool> definitions;

	public JadxReviewTools(JadxOutput output) {
		this(output, null);
	}

	public JadxReviewTools(JadxOutput output, Path androidJar) {
		this.output = output;
		flags = androidJar == null ? null : new AndroidFlagLookup(androidJar);
		var schema = Map.<String, Object>of("type", "object", "properties", Map.of(
			"originalClassName", Map.of("type", "string", "minLength", 1,
				"description", "The originalClassName from the Java method slice"),
			"signature", Map.of("type", "string", "minLength", 1,
				"description", "The method name and DEX descriptor from the Java method slice")),
			"required", List.of("originalClassName", "signature"), "additionalProperties", false);
		var available = new ArrayList<Tool>();
		available.add(new Tool(METHOD_TOOL, "Read a single decompiled Java method from this APK.", schema));
		available.add(new Tool(MANIFEST_TOOL,
			"Read this APK's AndroidManifest.xml, including SDK targets, permissions, and component declarations.",
			Map.of("type", "object", "properties", Map.of(), "required", List.of(), "additionalProperties", false)));
		if (flags != null) {
			available.add(AndroidFlagLookup.definition());
		}
		definitions = List.copyOf(available);
	}

	@Override
	public List<Tool> definitions() {
		return definitions;
	}

	@Override
	public Result lookup(String name, JsonNode arguments) {
		if (definitions.stream().noneMatch(tool -> tool.name().equals(name))) {
			return new Result("Unknown review tool.", true);
		}
		if (MANIFEST_TOOL.equals(name)) {
			return readManifest(arguments);
		}
		if (arguments == null || !arguments.isObject()) {
			return new Result("Supply the lookup arguments as a JSON object.", true);
		}
		if (FLAG_TOOL.equals(name)) {
			return readFlags(arguments);
		}
		String className = arguments.path("originalClassName").textValue();
		String signature = arguments.path("signature").textValue();
		if (className == null || className.isBlank() || signature == null || signature.isBlank() || arguments.size() != 2) {
			return new Result("Supply originalClassName and signature as non-empty strings.", true);
		}
		try {
			var method = output.findJavaMethod(className, signature);
			return method.status() == Status.MAPPED ? new Result(method.code(), false)
				: new Result("Java method unavailable (" + method.status() + ").", true);
		} catch (IOException failure) {
			return new Result("Could not read the decompiled class.", true);
		}
	}

	private Result readManifest(JsonNode arguments) {
		if (arguments != null && !arguments.isNull() && !(arguments.isObject() && arguments.isEmpty())) {
			return new Result(MANIFEST_TOOL + " takes no arguments.", true);
		}
		try {
			return new Result(ApkManifest.readXml(output.apk()), false);
		} catch (IOException failure) {
			return new Result("Could not read AndroidManifest.xml from this APK.", true);
		}
	}

	private Result readFlags(JsonNode arguments) {
		String className = arguments.path("className").textValue();
		String value = arguments.path("value").textValue();
		if (className == null || value == null || arguments.size() != 2) {
			return new Result("Supply className and value as strings.", true);
		}
		try {
			return new Result(flags.lookup(Map.of("className", className, "value", value)), false);
		} catch (IllegalArgumentException failure) {
			return new Result(failure.getMessage(), true);
		} catch (IOException failure) {
			return new Result("Could not read constants from the selected android.jar.", true);
		}
	}
}
