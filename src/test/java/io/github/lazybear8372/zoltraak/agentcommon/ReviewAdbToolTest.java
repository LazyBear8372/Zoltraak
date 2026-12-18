package io.github.lazybear8372.zoltraak.agentcommon;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;

public final class ReviewAdbToolTest {
	private static final ObjectMapper JSON = new ObjectMapper();

	private ReviewAdbToolTest() {
	}

	public static void main(String[] args) throws Exception {
		var lookup = new ReviewTools.Lookup() {
			@Override
			public List<Tool> definitions() {
				return List.of(Tool.builder("get_java_method", Map.of("type", "object")).description("Read a method.").build());
			}

			@Override
			public ReviewTools.Result lookup(String name, com.fasterxml.jackson.databind.JsonNode arguments) {
				return new ReviewTools.Result("jadx:" + name, !"get_java_method".equals(name));
			}
		};
		var staticTools = new ReviewTools(lookup, AndroidDevices.disabled());
		check(staticTools.definitions().stream().map(Tool::name).toList().equals(List.of("get_java_method")),
			"Static review exposed a device command.");
		check(staticTools.call("run_adb", "{}").error(), "Static review executed a device command.");

		var devices = AndroidDevices.discover();
		var tools = new ReviewTools(lookup, devices);
		check(tools.definitions().stream().map(Tool::name).toList()
			.equals(List.of("get_java_method", "get_android_device_environment", "run_adb")),
			"Dynamic review did not expose the common ADB tool.");
		var adbDefinition = tools.definitions().getLast();
		var schema = JSON.valueToTree(adbDefinition.inputSchema());
		check(schema.path("required").size() == 2 && schema.path("required").toString().contains("deviceId")
			&& schema.path("required").toString().contains("arguments")
			&& schema.path("properties").path("arguments").path("type").asText().equals("array")
			&& schema.path("additionalProperties").isBoolean() && !schema.path("additionalProperties").asBoolean(),
			"The ADB tool schema does not require a device and argument array.");

		var success = tools.call("run_adb", "{\"deviceId\":\"device-1\",\"arguments\":[\"shell\",\"input\",\"tap\",\"3\",\"4\"]}");
		check(!success.error(), "Successful ADB command was marked as an error.");
		var result = JSON.readTree(success.text());
		check(result.path("exitCode").asInt(-1) == 0
			&& result.path("output").asText().equals("0:-s\n1:SER123\n2:shell\n3:input\n4:tap\n5:3\n6:4\n"),
			"ADB result was not returned to the agent.");
		var failure = tools.call("run_adb", "{\"deviceId\":\"device-1\",\"arguments\":[\"failure\"]}");
		check(failure.error() && JSON.readTree(failure.text()).path("exitCode").asInt() == 7,
			"Nonzero ADB result was not marked as a tool error.");
		for (String input : List.of("{}", "{\"deviceId\":\"device-1\",\"arguments\":[]}",
			"{\"deviceId\":\"device-1\",\"arguments\":[5]}",
			"{\"deviceId\":\"device-1\",\"arguments\":[\"shell\"],\"extra\":1}")) {
			check(tools.call("run_adb", input).error(), "Invalid ADB arguments were accepted: " + input);
		}
		check(tools.call("run_adb", "{\"deviceId\":\"missing\",\"arguments\":[\"shell\"]}").error(),
			"Unknown device alias was accepted.");
		check(tools.call("get_java_method", "{}").text().equals("jadx:get_java_method"),
			"JADX lookup dispatch changed.");

		var prompt = new ReviewPrompt("Review", List.of());
		check(prompt.withDeviceGuidance(devices).systemPrompt().contains("run_adb")
			&& prompt.withDeviceGuidance(devices).systemPrompt().contains("32 KiB")
			&& prompt.withDeviceGuidance(devices).systemPrompt().contains("arguments"),
			"Dynamic guidance does not explain the ADB tool's use or output limit.");
		check(prompt.withDeviceGuidance(AndroidDevices.disabled()).systemPrompt().equals("Review"),
			"Static guidance changed.");
		System.out.println("ReviewAdbToolTest passed");
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
