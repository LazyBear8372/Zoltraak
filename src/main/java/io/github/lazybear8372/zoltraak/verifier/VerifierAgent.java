package io.github.lazybear8372.zoltraak.verifier;

import static io.github.lazybear8372.zoltraak.AgentYaml.optionalText;
import static io.github.lazybear8372.zoltraak.AgentYaml.requiredText;

import com.openai.responses.okhttp.OpenAIResponsesOkHttpClient;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.OpenAi;
import io.github.lazybear8372.zoltraak.mapping.JadxMcpServer;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public record VerifierAgent(String provider, String model, String reasoningEffort, String additionalPrompt, String apiKey) {
	public static List<VerifierAgent> fromYaml(Map<?, ?> root) {
		if (!root.containsKey("verifier")) {
			return List.of();
		}
		if (!(root.get("verifier") instanceof Map<?, ?> verifier)
			|| !(verifier.get("agents") instanceof List<?> entries)) {
			throw new IllegalArgumentException("verifier.agents must be a YAML list.");
		}
		var agents = new ArrayList<VerifierAgent>(entries.size());
		for (int index = 0; index < entries.size(); index++) {
			String location = "verifier.agents[" + index + "]";
			if (!(entries.get(index) instanceof Map<?, ?> entry)) {
				throw new IllegalArgumentException(location + " must be a YAML mapping.");
			}
			agents.add(new VerifierAgent(requiredText(entry, "provider", location), requiredText(entry, "model", location),
				requiredText(entry, "reasoningEffort", location), optionalText(entry, "additionalPrompt", location),
				optionalText(entry, "apiKey", location)));
		}
		return List.copyOf(agents);
	}

	public String verify(String vulnerabilityType, Flow flow, JadxMcpServer server) throws IOException {
		if (!provider.equals("openai")) {
			throw new IllegalArgumentException("Unsupported verifier provider: " + provider);
		}
		if (apiKey.isBlank()) {
			throw new IllegalArgumentException("Set apiKey for " + this + " in verifier.agents.");
		}
		var prompt = VerifierPrompt.create(vulnerabilityType, additionalPrompt, flow);
		try (var client = new OpenAi(OpenAIResponsesOkHttpClient.builder().apiKey(apiKey).build())) {
			if (!client.supportsReasoningEffort(reasoningEffort)) {
				throw new IllegalArgumentException("Unsupported reasoningEffort for " + this + ": " + reasoningEffort);
			}
			return VerifierHarness.run(prompt, server.endpoint(), client.requestBuilder(model, reasoningEffort),
				client.sdk().responses()::create);
		}
	}

	@Override
	public String toString() {
		return provider + "/" + model;
	}
}
