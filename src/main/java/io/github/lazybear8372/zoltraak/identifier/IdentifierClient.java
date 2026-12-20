package io.github.lazybear8372.zoltraak.identifier;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.google.genai.Client;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.Part;
import com.google.genai.types.ThinkingConfig;
import com.google.genai.types.ThinkingLevel;
import com.openai.models.Reasoning;
import com.openai.models.ReasoningEffort;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.responses.OpenAIResponsesClient;
import com.openai.responses.okhttp.OpenAIResponsesOkHttpClient;
import io.github.lazybear8372.zoltraak.openrouter.OpenRouterChatClient;
import io.github.lazybear8372.zoltraak.ApiRequests;
import java.io.IOException;
import java.util.Locale;
import java.util.stream.Collectors;

public sealed interface IdentifierClient extends AutoCloseable
	permits IdentifierClient.OpenAi, IdentifierClient.Claude, IdentifierClient.Gemini, OpenRouterIdentifierClient {
	static IdentifierClient create(String provider, String apiKey, String location) {
		return switch (provider) {
			case "openai" -> new OpenAi(OpenAIResponsesOkHttpClient.builder().apiKey(apiKey).maxRetries(0).build());
			case "anthropic" -> new Claude(AnthropicOkHttpClient.builder().apiKey(apiKey).maxRetries(0).build());
			case "google" -> new Gemini(Client.builder().enterprise(false).apiKey(apiKey)
				.httpOptions(com.google.genai.types.HttpOptions.builder()
					.retryOptions(com.google.genai.types.HttpRetryOptions.builder().attempts(1)).build()).build());
			case "openrouter" -> new OpenRouterIdentifierClient(new OpenRouterChatClient(apiKey));
			default -> throw new IllegalArgumentException(
				location + ".provider must be openai, anthropic, google, or openrouter.");
		};
	}

	boolean supportsReasoningEffort(String effort);

	String classify(String model, String effort, String instructions, String input) throws IOException;

	@Override
	void close();

	record OpenAi(OpenAIResponsesClient sdk) implements IdentifierClient {
		@Override
		public boolean supportsReasoningEffort(String effort) {
			return effort.equals("default") || ReasoningEffort.of(effort).value() != ReasoningEffort.Value._UNKNOWN;
		}

		public ResponseCreateParams.Builder requestBuilder(String model, String effort) {
			ResponseCreateParams.Builder request = ResponseCreateParams.builder().model(model);
			if (!effort.equals("default")) {
				request.reasoning(Reasoning.builder().effort(ReasoningEffort.of(effort)).build());
			}
			return request;
		}

		@Override
		public String classify(String model, String effort, String instructions, String input) throws IOException {
			var request = requestBuilder(model, effort).instructions(instructions).input(input).store(false).build();
			return ApiRequests.call(() -> sdk.responses().create(request)).outputOrThrow().stream()
				.flatMap(item -> item.message().stream())
				.flatMap(message -> message.contentOrThrow().stream())
				.flatMap(content -> content.outputText().stream())
				.flatMap(text -> text.text().stream())
				.collect(Collectors.joining());
		}

		@Override
		public void close() {
			sdk.close();
		}
	}

	record Claude(AnthropicClient sdk) implements IdentifierClient {
		@Override
		public boolean supportsReasoningEffort(String effort) {
			return effort.equals("default") || OutputConfig.Effort.of(effort).value() != OutputConfig.Effort.Value._UNKNOWN;
		}

		public MessageCreateParams.Builder requestBuilder(String model, String effort) {
			MessageCreateParams.Builder request = MessageCreateParams.builder().model(model);
			if (!effort.equals("default")) {
				request.outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(effort)).build());
			}
			return request;
		}

		@Override
		public String classify(String model, String effort, String instructions, String input) throws IOException {
			var request = requestBuilder(model, effort)
				.system(instructions)
				.addUserMessage(input)
				.maxTokens(8192)
				.build();
			return ApiRequests.call(() -> sdk.messages().create(request)).content().stream()
				.flatMap(content -> content.text().stream())
				.map(block -> block.text())
				.collect(Collectors.joining());
		}

		@Override
		public void close() {
			sdk.close();
		}
	}

	record Gemini(Client sdk) implements IdentifierClient {
		@Override
		public boolean supportsReasoningEffort(String effort) {
			if (effort.equals("default")) {
				return true;
			}
			ThinkingLevel.Known level = thinkingLevel(effort).knownEnum();
			return level != null && level != ThinkingLevel.Known.THINKING_LEVEL_UNSPECIFIED;
		}

		public GenerateContentConfig.Builder requestBuilder(String effort) {
			GenerateContentConfig.Builder request = GenerateContentConfig.builder();
			if (!effort.equals("default")) {
				request.thinkingConfig(ThinkingConfig.builder().thinkingLevel(thinkingLevel(effort)));
			}
			return request;
		}

		@Override
		public String classify(String model, String effort, String instructions, String input) throws IOException {
			var config = requestBuilder(effort)
				.systemInstruction(Content.fromParts(Part.fromText(instructions)))
				.responseMimeType("application/json")
				.build();
			return ApiRequests.call(() -> sdk.models.generateContent(model, input, config)).text();
		}

		@Override
		public void close() {
			sdk.close();
		}

		private static ThinkingLevel thinkingLevel(String effort) {
			return new ThinkingLevel(effort.toUpperCase(Locale.ROOT));
		}
	}
}
