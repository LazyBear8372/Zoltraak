package io.github.lazybear8372.zoltraak.identifier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

final class OpenRouterIdentifierClient implements IdentifierClient {
	static final URI CHAT_COMPLETIONS = URI.create("https://openrouter.ai/api/v1/chat/completions");
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final Set<String> REASONING_EFFORTS = Set.of(
		"default", "none", "minimal", "low", "medium", "high", "xhigh", "max"
	);
	private final String apiKey;
	private final URI endpoint;
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

	OpenRouterIdentifierClient(String apiKey, URI endpoint) {
		this.apiKey = apiKey;
		this.endpoint = endpoint;
	}

	@Override
	public boolean supportsReasoningEffort(String effort) {
		return REASONING_EFFORTS.contains(effort);
	}

	@Override
	public String classify(String model, String effort, String instructions, String input) throws IOException {
		var body = JSON.createObjectNode().put("model", model);
		var messages = body.putArray("messages");
		messages.addObject().put("role", "system").put("content", instructions);
		messages.addObject().put("role", "user").put("content", input);
		if (!effort.equals("default")) {
			body.put("reasoning_effort", effort);
		}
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
			throw new IOException("OpenRouter request was interrupted.", failure);
		} catch (HttpTimeoutException failure) {
			throw new IOException("OpenRouter request timed out.", failure);
		} catch (IOException failure) {
			throw new IOException("Could not reach OpenRouter.", failure);
		}
		if (response.statusCode() != 200) {
			throw new IOException("OpenRouter returned HTTP " + response.statusCode() + ".");
		}
		return classificationText(response.body());
	}

	private static String classificationText(String payload) throws IOException {
		JsonNode completion;
		try {
			completion = JSON.readTree(payload);
		} catch (JsonProcessingException failure) {
			throw new IOException("OpenRouter returned invalid JSON.", failure);
		}
		if (completion == null || !completion.isObject()) {
			throw new IOException("OpenRouter returned an invalid completion.");
		}
		JsonNode choice = completion.path("choices").path(0);
		if (completion.hasNonNull("error") || choice.hasNonNull("error") || !"stop".equals(choice.path("finish_reason").textValue())) {
			throw new IOException("OpenRouter did not complete the classification.");
		}
		String text = choice.path("message").path("content").textValue();
		if (text == null || text.isBlank()) {
			throw new IOException("OpenRouter returned no classification text.");
		}
		return text;
	}

	@Override
	public void close() {
		http.close();
	}
}
