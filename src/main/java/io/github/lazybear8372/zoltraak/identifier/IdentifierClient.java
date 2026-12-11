package io.github.lazybear8372.zoltraak.identifier;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.google.genai.Client;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.ThinkingConfig;
import com.google.genai.types.ThinkingLevel;
import com.openai.models.Reasoning;
import com.openai.models.ReasoningEffort;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.responses.OpenAIResponsesClient;
import com.openai.responses.okhttp.OpenAIResponsesOkHttpClient;
import java.util.Locale;

public sealed interface IdentifierClient extends AutoCloseable {
	static IdentifierClient create(String provider, String apiKey, String location) {
		return switch (provider) {
			case "openai" -> new OpenAi(OpenAIResponsesOkHttpClient.builder().apiKey(apiKey).build());
			case "anthropic" -> new Claude(AnthropicOkHttpClient.builder().apiKey(apiKey).build());
			case "google" -> new Gemini(Client.builder().enterprise(false).apiKey(apiKey).build());
			default -> throw new IllegalArgumentException(location + ".provider must be openai, anthropic, or google.");
		};
	}

	boolean supportsReasoningEffort(String effort);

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
		public void close() {
			sdk.close();
		}

		private static ThinkingLevel thinkingLevel(String effort) {
			return new ThinkingLevel(effort.toUpperCase(Locale.ROOT));
		}
	}
}
