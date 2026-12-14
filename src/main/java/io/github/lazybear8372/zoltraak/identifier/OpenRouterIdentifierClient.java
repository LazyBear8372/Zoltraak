package io.github.lazybear8372.zoltraak.identifier;

import io.github.lazybear8372.zoltraak.openrouter.OpenRouterChatClient;
import java.io.IOException;

public record OpenRouterIdentifierClient(OpenRouterChatClient chat) implements IdentifierClient {
	@Override
	public boolean supportsReasoningEffort(String effort) {
		return chat.supportsReasoningEffort(effort);
	}

	@Override
	public String classify(String model, String effort, String instructions, String input) throws IOException {
		var request = chat.request(model, effort);
		var messages = request.putArray("messages");
		messages.addObject().put("role", "system").put("content", instructions);
		messages.addObject().put("role", "user").put("content", input);
		var choice = chat.complete(request);
		if (!"stop".equals(choice.path("finish_reason").textValue())) {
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
		chat.close();
	}
}
