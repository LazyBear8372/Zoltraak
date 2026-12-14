package io.github.lazybear8372.zoltraak.agentcommon;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.agentcommon.JadxReviewTools.MethodLookup;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.util.List;
import java.util.Map;

final class ReviewTools {
	private static final String DEVICE_TOOL = "get_android_device_environment";
	private static final ObjectMapper JSON = new ObjectMapper();

	private final MethodLookup jadx;
	private final AndroidDevices devices;
	private final List<Tool> definitions;

	ReviewTools(MethodLookup jadx, AndroidDevices devices) {
		this.jadx = jadx;
		this.devices = devices;
		definitions = devices.enabled() ? List.of(jadx.definition(), deviceTool(devices.ids())) : List.of(jadx.definition());
	}

	private static Tool deviceTool(List<String> ids) {
		var schema = Map.<String, Object>of("type", "object",
			"properties", Map.of("deviceId", Map.of("type", "string", "enum", ids)),
			"required", List.of("deviceId"), "additionalProperties", false);
		return Tool.builder(DEVICE_TOOL, schema)
			.description("Read Android version, API level, and supported ABIs from a connected physical device.")
			.build();
	}

	List<Tool> definitions() {
		return definitions;
	}

	Result call(String name, String arguments) {
		try {
			return call(name, arguments == null ? null : JSON.readTree(arguments));
		} catch (JsonProcessingException failure) {
			return new Result("Supply the lookup arguments as a JSON object.", true);
		}
	}

	Result call(String name, JsonNode arguments) {
		if (!devices.enabled() || !DEVICE_TOOL.equals(name)) {
			return jadx.lookup(name, arguments);
		}
		if (arguments == null || !arguments.isObject() || arguments.size() != 1 || !arguments.path("deviceId").isTextual()) {
			return new Result("Supply an available Android deviceId.", true);
		}
		try {
			var environment = devices.readEnvironment(arguments.path("deviceId").textValue());
			return new Result(JSON.writeValueAsString(environment), false);
		} catch (IOException | IllegalArgumentException failure) {
			return new Result(failure.getMessage(), true);
		}
	}

	record Result(String text, boolean error) {
	}
}
