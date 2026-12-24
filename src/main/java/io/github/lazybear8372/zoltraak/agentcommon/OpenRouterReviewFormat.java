package io.github.lazybear8372.zoltraak.agentcommon;

import java.util.List;
import java.util.Map;

final class OpenRouterReviewFormat {
	private static final Map<String, String> TEXT = Map.of("type", "string");
	private static final Map<String, String> SLICE_POSITION = Map.of("type", "integer");

	private static final Map<String, Object> VERIFIER = object(Map.of(
		"verdict", choices("SUPPORTED", "NOT_SUPPORTED", "INSUFFICIENT_EVIDENCE"),
		"summary", TEXT,
		"evidence", array(object(Map.of("slicePosition", SLICE_POSITION, "finding", TEXT))),
		"limitations", array(object(Map.of("slicePosition", SLICE_POSITION, "reason", TEXT)))));

	private static final Map<String, Object> AUDITOR = object(Map.of(
		"decision", choices("APPROVE", "REQUEST_REVISION"),
		"summary", TEXT,
		"concerns", array(object(Map.of("slicePosition", Map.of("type", List.of("integer", "null")), "message", TEXT)))));

	private OpenRouterReviewFormat() {
	}

	static Map<String, Object> forRole(String role) {
		// Identifier positions have conditional fields; local XML validation remains authoritative.
		if (role.equals("identifier")) return Map.of("type", "json_object");
		var schema = switch (role) {
			case "verifier" -> VERIFIER;
			case "auditor" -> AUDITOR;
			default -> throw new IllegalArgumentException("Unknown OpenRouter review role: " + role);
		};
		return Map.of("type", "json_schema",
			"json_schema", Map.of("name", role + "_review", "strict", true, "schema", schema));
	}

	private static Map<String, Object> object(Map<String, ?> properties) {
		return Map.of("type", "object", "properties", properties, "required", List.copyOf(properties.keySet()),
			"additionalProperties", false);
	}

	private static Map<String, Object> array(Map<String, Object> items) {
		return Map.of("type", "array", "items", items);
	}

	private static Map<String, Object> choices(String... values) {
		return Map.of("type", "string", "enum", List.of(values));
	}
}
