package io.github.lazybear8372.zoltraak.agentcommon;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class ReviewTools {
	private static final String DEVICE_TOOL = "get_android_device_environment";
	private static final String ADB_TOOL = "run_adb";
	private static final ObjectMapper JSON = new ObjectMapper();

	private final Lookup jadx;
	private final AndroidDevices devices;
	private final String agentId;
	private final List<Tool> definitions;

	ReviewTools(Lookup jadx, AndroidDevices devices) {
		this(jadx, devices, null);
	}

	ReviewTools(Lookup jadx, AndroidDevices devices, String agentId) {
		this.jadx = jadx;
		this.devices = devices;
		this.agentId = agentId;
		var available = new ArrayList<>(jadx.definitions());
		if (devices.enabled()) {
			available.add(deviceTool(devices.ids()));
			available.add(adbTool(devices.ids()));
		}
		definitions = List.copyOf(available);
	}

	private static Tool deviceTool(List<String> ids) {
		var schema = Map.<String, Object>of("type", "object",
			"properties", Map.of("deviceId", Map.of("type", "string", "enum", ids)),
			"required", List.of("deviceId"), "additionalProperties", false);
		return Tool.builder(DEVICE_TOOL, schema)
			.description("Read Android version, API level, and supported ABIs from a connected physical device.")
			.build();
	}

	private static Tool adbTool(List<String> ids) {
		var schema = Map.<String, Object>of("type", "object",
			"properties", Map.of("deviceId", Map.of("type", "string", "enum", ids),
				"arguments", Map.of("type", "array", "items", Map.of("type", "string"))),
			"required", List.of("deviceId", "arguments"), "additionalProperties", false);
		return Tool.builder(ADB_TOOL, schema)
			.description("Run any ADB subcommand on a selected physical Android device. Pass ADB arguments as separate strings.")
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
		if (!devices.enabled() || !DEVICE_TOOL.equals(name) && !ADB_TOOL.equals(name)) {
			return jadx.lookup(name, arguments);
		}
		if (ADB_TOOL.equals(name)) {
			return callAdb(arguments);
		}
		if (arguments == null || !arguments.isObject() || arguments.size() != 1 || !arguments.path("deviceId").isTextual()) {
			return new Result("Supply an available Android deviceId.", true);
		}
		try {
			var environment = devices.readEnvironment(arguments.path("deviceId").textValue(), agentId);
			return new Result(JSON.writeValueAsString(environment), false);
		} catch (IOException | IllegalArgumentException failure) {
			return new Result(failure.getMessage(), true);
		}
	}

	private Result callAdb(JsonNode arguments) {
		if (arguments == null || !arguments.isObject() || arguments.size() != 2
			|| !arguments.path("deviceId").isTextual() || !arguments.path("arguments").isArray()
			|| arguments.path("arguments").isEmpty()) {
			return new Result("Supply a deviceId and non-empty ADB arguments array.", true);
		}
		var command = new ArrayList<String>();
		for (var argument : arguments.path("arguments")) {
			if (!argument.isTextual() || argument.textValue().isEmpty()) {
				return new Result("Supply ADB arguments as non-empty strings.", true);
			}
			command.add(argument.textValue());
		}
		try {
			var result = devices.run(arguments.path("deviceId").textValue(), command, agentId);
			return new Result(JSON.writeValueAsString(result), result.exitCode() != 0);
		} catch (IOException | IllegalArgumentException failure) {
			return new Result(failure.getMessage(), true);
		}
	}

	interface Lookup {
		List<Tool> definitions();

		Result lookup(String name, JsonNode arguments);
	}

	record Result(String text, boolean error) {
	}
}
