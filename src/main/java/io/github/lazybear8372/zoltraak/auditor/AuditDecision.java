package io.github.lazybear8372.zoltraak.auditor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewJson;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public record AuditDecision(Decision decision, String summary, List<Concern> concerns) {
	public AuditDecision {
		concerns = List.copyOf(concerns);
	}

	static AuditDecision parse(String response, int sliceCount) throws InvalidAudit {
		if (response == null || response.isBlank()) {
			throw new InvalidAudit("The Auditor returned an empty response.");
		}
		JsonNode json;
		try {
			json = ReviewJson.read(response);
		} catch (JsonProcessingException failure) {
			var location = failure.getLocation();
			throw new InvalidAudit("The Auditor returned invalid JSON at line " + location.getLineNr()
				+ ", column " + location.getColumnNr() + ": " + failure.getOriginalMessage(), response);
		}
		if (json == null || !json.isObject() || json.size() != 3 || !json.path("concerns").isArray()) {
			throw new InvalidAudit("Expected an audit object with decision, summary, and a concerns array.");
		}
		String value = json.path("decision").asText();
		Decision decision = switch (value) {
			case "APPROVE" -> Decision.APPROVE;
			case "REQUEST_REVISION" -> Decision.REQUEST_REVISION;
			default -> throw new InvalidAudit("Expected Auditor decision APPROVE or REQUEST_REVISION.");
		};
		String summary = requiredText(json, "summary");
		var concerns = new ArrayList<Concern>();
		for (JsonNode item : json.path("concerns")) {
			JsonNode position = item.path("slicePosition");
			if (!item.isObject() || item.size() != 2 || !(position.isNull()
				|| position.isIntegralNumber() && position.canConvertToInt() && position.intValue() >= 1
				&& position.intValue() <= sliceCount)) {
				throw new InvalidAudit("Each audit concern needs a 1-based slicePosition or null, and a message.");
			}
			concerns.add(new Concern(position.isNull() ? null : position.intValue(), requiredText(item, "message")));
		}
		if (decision == Decision.APPROVE && !concerns.isEmpty() || decision == Decision.REQUEST_REVISION && concerns.isEmpty()) {
			throw new InvalidAudit("Approval requires an empty concerns array. Revision requires at least one concern.");
		}
		return new AuditDecision(decision, summary, concerns);
	}

	String feedback() {
		var text = new StringBuilder(summary);
		for (Concern concern : concerns) {
			text.append("\n").append(concern.slicePosition() == null ? "Whole path" : "Slice " + concern.slicePosition())
				.append(": ").append(concern.message());
		}
		return text.toString();
	}

	private static String requiredText(JsonNode node, String field) throws InvalidAudit {
		String value = node.path(field).textValue();
		if (value == null || value.isBlank()) {
			throw new InvalidAudit("Expected non-empty text for audit " + field + ".");
		}
		return value;
	}

	public enum Decision {
		APPROVE, REQUEST_REVISION
	}

	public record Concern(Integer slicePosition, String message) {
	}

	static final class InvalidAudit extends IOException {
		private final String rawResponse;
		InvalidAudit(String message) { this(message, null); }
		InvalidAudit(String message, String rawResponse) {
			super(message);
			this.rawResponse = rawResponse;
		}
		String rawResponse() { return rawResponse; }
	}
}
