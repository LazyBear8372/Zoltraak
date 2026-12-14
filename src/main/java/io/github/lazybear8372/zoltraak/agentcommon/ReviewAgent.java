package io.github.lazybear8372.zoltraak.agentcommon;

import static io.github.lazybear8372.zoltraak.AgentYaml.optionalText;
import static io.github.lazybear8372.zoltraak.AgentYaml.requiredText;

import io.github.lazybear8372.zoltraak.RequestException;
import io.github.lazybear8372.zoltraak.RequestException.Kind;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Claude;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Gemini;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.OpenAi;
import io.github.lazybear8372.zoltraak.identifier.OpenRouterIdentifierClient;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public record ReviewAgent(String id, String provider, String model, String reasoningEffort, String additionalPrompt,
	String apiKey) {
	public static List<ReviewAgent> fromYaml(Map<?, ?> root, String role) {
		if (!root.containsKey(role)) {
			return List.of();
		}
		String section = role + ".agents";
		if (!(root.get(role) instanceof Map<?, ?> group) || !(group.get("agents") instanceof List<?> entries)) {
			throw new IllegalArgumentException(section + " must be a YAML list.");
		}
		var agents = new ArrayList<ReviewAgent>(entries.size());
		for (int index = 0; index < entries.size(); index++) {
			String location = section + "[" + index + "]";
			if (!(entries.get(index) instanceof Map<?, ?> entry)) {
				throw new IllegalArgumentException(location + " must be a YAML mapping.");
			}
			agents.add(new ReviewAgent(role + "-" + (index + 1), requiredText(entry, "provider", location),
				requiredText(entry, "model", location), requiredText(entry, "reasoningEffort", location),
				optionalText(entry, "additionalPrompt", location), optionalText(entry, "apiKey", location)));
		}
		return List.copyOf(agents);
	}

	public String request(String role, ReviewPrompt prompt, URI endpoint) throws IOException {
		return request(role, prompt, endpoint, AndroidDevices.disabled());
	}

	public String request(String role, ReviewPrompt prompt, URI endpoint, AndroidDevices devices) throws IOException {
		String section = role + ".agents";
		if (apiKey.isBlank()) {
			throw new RequestException(Kind.INVALID_CONFIGURATION, "The API key is missing from " + section + ".");
		}
		try (var client = IdentifierClient.create(provider, apiKey, section)) {
			if (!client.supportsReasoningEffort(reasoningEffort)) {
				throw new RequestException(Kind.INVALID_CONFIGURATION, "The reasoningEffort in " + section + " is unsupported.");
			}
			var requestPrompt = prompt.withDeviceGuidance(devices);
			return JadxReviewTools.run(endpoint, lookup -> {
				var tools = new ReviewTools(lookup, devices);
				return switch (client) {
					case OpenAi openAi -> ReviewProviders.openAi(requestPrompt, tools, openAi, model, reasoningEffort);
					case Claude claude -> ReviewProviders.claude(requestPrompt, tools, claude, model, reasoningEffort);
					case Gemini gemini -> ReviewProviders.gemini(requestPrompt, tools, gemini, model, reasoningEffort);
					case OpenRouterIdentifierClient openRouter ->
						ReviewProviders.openRouter(requestPrompt, tools, openRouter.chat(), model, reasoningEffort);
				};
			});
		}
	}

	@Override
	public String toString() {
		return id + " (" + provider + "/" + model + ")";
	}
}
