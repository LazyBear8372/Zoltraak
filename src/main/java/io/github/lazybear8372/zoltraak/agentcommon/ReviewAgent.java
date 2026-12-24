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

	public String request(String role, ReviewPrompt prompt, JadxReviewTools jadxTools) throws IOException {
		return request(role, prompt, jadxTools, AndroidDevices.disabled());
	}

	public String request(String role, ReviewPrompt prompt, JadxReviewTools jadxTools, AndroidDevices devices) throws IOException {
		return openSession(role, jadxTools, devices).request(prompt);
	}

	public Session openSession(String role, JadxReviewTools jadxTools, AndroidDevices devices) {
		return new Session(role, jadxTools, devices);
	}

	private String request(String role, ReviewPrompt prompt, JadxReviewTools jadxTools, AndroidDevices devices,
			ReviewProviders.History history) throws IOException {
		String section = role + ".agents";
		if (apiKey.isBlank()) {
			throw new RequestException(Kind.INVALID_CONFIGURATION, "The API key is missing from " + section + ".");
		}
		try (var client = IdentifierClient.create(provider, apiKey, section)) {
			if (!client.supportsReasoningEffort(reasoningEffort)) {
				throw new RequestException(Kind.INVALID_CONFIGURATION, "The reasoningEffort in " + section + " is unsupported.");
			}
			var requestPrompt = prompt.withLookupGuidance().withDeviceGuidance(devices);
			var tools = new ReviewTools(jadxTools, devices, id);
			return request(client, role, model, reasoningEffort, requestPrompt, tools, history);
		}
	}

	/** A fresh classification conversation with the same tool loop used by the reviewers. */
	public static String classify(IdentifierClient client, String model, String effort, ReviewPrompt prompt,
			JadxReviewTools jadxTools) throws IOException {
		return request(client, "identifier", model, effort, prompt.withLookupGuidance(),
			new ReviewTools(jadxTools, AndroidDevices.disabled()), new ReviewProviders.History());
	}

	private static String request(IdentifierClient client, String role, String model, String effort, ReviewPrompt prompt,
			ReviewTools tools, ReviewProviders.History history) throws IOException {
		return switch (client) {
			case OpenAi openAi -> ReviewProviders.openAi(prompt, tools, openAi, model, effort, history);
			case Claude claude -> ReviewProviders.claude(prompt, tools, claude, model, effort, history);
			case Gemini gemini -> ReviewProviders.gemini(prompt, tools, gemini, model, effort, history);
			case OpenRouterIdentifierClient openRouter ->
				ReviewProviders.openRouter(prompt, tools, openRouter.chat(), role, model, effort, history);
		};
	}

	public final class Session {
		private final String role;
		private final JadxReviewTools jadxTools;
		private final AndroidDevices devices;
		private final ReviewProviders.History history = new ReviewProviders.History();
		private boolean hasReply;

		private Session(String role, JadxReviewTools jadxTools, AndroidDevices devices) {
			this.role = role;
			this.jadxTools = jadxTools;
			this.devices = devices;
		}

		public String request(ReviewPrompt prompt) throws IOException {
			String response = ReviewAgent.this.request(role, prompt, jadxTools, devices, history);
			hasReply = true;
			return response;
		}

		public String followUp(ReviewPrompt initial, ReviewPrompt continuation) throws IOException {
			return request(hasReply ? continuation : initial);
		}
	}

	@Override
	public String toString() {
		return id + " (" + provider + "/" + model + ")";
	}
}
