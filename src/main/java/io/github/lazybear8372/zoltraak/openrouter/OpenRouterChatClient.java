package io.github.lazybear8372.zoltraak.openrouter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lazybear8372.zoltraak.RequestException;
import io.github.lazybear8372.zoltraak.ApiRequests;
import io.github.lazybear8372.zoltraak.RequestException.Kind;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Set;

public final class OpenRouterChatClient implements AutoCloseable {
	private static final URI CHAT_COMPLETIONS = URI.create("https://openrouter.ai/api/v1/chat/completions");
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final Set<String> REASONING_EFFORTS = Set.of(
		"default", "none", "minimal", "low", "medium", "high", "xhigh", "max"
	);
	private final String apiKey;
	private final URI endpoint;
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

	public OpenRouterChatClient(String apiKey) {
		this(apiKey, CHAT_COMPLETIONS);
	}

	OpenRouterChatClient(String apiKey, URI endpoint) {
		this.apiKey = apiKey;
		this.endpoint = endpoint;
	}

	public boolean supportsReasoningEffort(String effort) {
		return REASONING_EFFORTS.contains(effort);
	}

	public ObjectNode request(String model, String effort) {
		var body = JSON.createObjectNode().put("model", model);
		if (!effort.equals("default")) {
			body.put("reasoning_effort", effort);
		}
		return body;
	}

	public JsonNode complete(ObjectNode body) throws IOException {
		return ApiRequests.call(() -> completeOnce(body));
	}

	private JsonNode completeOnce(ObjectNode body) throws IOException {
		var request = HttpRequest.newBuilder(endpoint)
			.timeout(Duration.ofMinutes(2))
			.header("Authorization", "Bearer " + apiKey)
			.header("Content-Type", "application/json")
			.POST(BodyPublishers.ofString(JSON.writeValueAsString(body)))
			.build();

		HttpResponse<String> response;
		try {
			response = http.send(request, BodyHandlers.ofString());
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new RequestException(Kind.INTERRUPTED, "OpenRouter request was interrupted.", failure);
		} catch (HttpTimeoutException failure) {
			throw new RequestException(Kind.TIMEOUT, "OpenRouter request timed out.", failure);
		} catch (IOException failure) {
			throw new RequestException(Kind.CONNECTION_FAILED, "Could not reach OpenRouter.", failure);
		}
		if (response.statusCode() != 200) {
			throw new RequestException(response.statusCode(), "OpenRouter returned HTTP " + response.statusCode() + ".", errorDetails(response));
		}
		return firstChoice(response.body());
	}

	java.util.Map<String, String> errorDetails(HttpResponse<String> response) {
		var details = new java.util.LinkedHashMap<String, String>();
		response.headers().firstValue("Retry-After").ifPresent(v -> details.put("retryAfter", v));
		response.headers().firstValue("X-Generation-Id").ifPresent(v -> details.put("generationId", v));
		response.headers().firstValue("X-RateLimit-Reset").ifPresent(v -> details.put("rateLimitReset", v));
		try {
			var error = JSON.readTree(response.body()).path("error");
			for (String field : java.util.List.of("code", "message")) {
				if (error.path(field).isValueNode()) details.put(field, safeDetail(error.path(field).asText()));
			}
			for (String field : java.util.List.of("limit_source", "provider_name", "retry_after_seconds", "reason", "raw")) {
				var value = error.path("metadata").path(field);
				if (value.isValueNode()) details.put(field, safeDetail(value.asText()));
			}
		} catch (Exception ignored) {
			details.put("body", safeDetail(response.body()));
		}
		return details;
	}

	private String safeDetail(String text) {
		String safe = text.replace(apiKey, "[REDACTED]");
		return safe.length() <= 4096 ? safe : safe.substring(0, 4096) + " [truncated]";
	}

	private static JsonNode firstChoice(String payload) throws IOException {
		JsonNode completion;
		try {
			completion = JSON.readTree(payload);
		} catch (JsonProcessingException failure) {
			throw new RequestException(Kind.INVALID_API_RESPONSE, "OpenRouter returned invalid JSON.", failure);
		}
		if (completion == null || !completion.isObject()) {
			throw new RequestException(Kind.INVALID_API_RESPONSE, "OpenRouter returned an invalid completion.");
		}
		JsonNode choice = completion.path("choices").path(0);
		if (completion.hasNonNull("error") || choice.hasNonNull("error") || !choice.isObject()) {
			throw new RequestException(Kind.INVALID_API_RESPONSE, "OpenRouter did not return a valid completion choice.");
		}
		return choice;
	}

	@Override
	public void close() {
		http.close();
	}
}
