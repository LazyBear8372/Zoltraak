package io.github.lazybear8372.zoltraak.agentcommon;

import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.WebSearchTool20250305;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.google.genai.types.Content;
import com.google.genai.types.FinishReason;
import com.google.genai.types.FunctionCallingConfig;
import com.google.genai.types.FunctionCallingConfigMode;
import com.google.genai.types.FunctionDeclaration;
import com.google.genai.types.FunctionResponse;
import com.google.genai.types.GoogleSearch;
import com.google.genai.types.Part;
import com.google.genai.types.Tool;
import com.google.genai.types.ToolConfig;
import com.openai.core.JsonValue;
import com.openai.models.responses.EasyInputMessage;
import com.openai.models.responses.FunctionTool;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseIncludable;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseOutputMessage.Phase;
import com.openai.models.responses.ResponseStatus;
import com.openai.models.responses.WebSearchTool;
import io.github.lazybear8372.zoltraak.RequestException;
import io.github.lazybear8372.zoltraak.ApiRequests;
import io.github.lazybear8372.zoltraak.RequestException.Kind;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Claude;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Gemini;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.OpenAi;
import io.github.lazybear8372.zoltraak.openrouter.OpenRouterChatClient;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

final class ReviewProviders {
	private static final ObjectMapper JSON = new ObjectMapper();

	private ReviewProviders() {
	}

	static String openAi(ReviewPrompt prompt, ReviewTools tools, OpenAi client, String model, String effort, History history)
		throws IOException {
		var request = client.requestBuilder(model, effort).instructions(prompt.webSearchSystemPrompt())
			.store(false).addInclude(ResponseIncludable.REASONING_ENCRYPTED_CONTENT)
			.addTool(WebSearchTool.builder().type(WebSearchTool.Type.WEB_SEARCH).build());
		for (var tool : tools.definitions()) {
			var parameters = FunctionTool.Parameters.builder();
			tool.inputSchema().forEach((key, value) -> parameters.putAdditionalProperty(key, JsonValue.from(value)));
			request.addTool(FunctionTool.builder().name(tool.name()).description(tool.description())
				.parameters(parameters.build()).strict(true).build());
		}

		var input = new ArrayList<>(history.openAi);
		for (String message : prompt.userMessages()) {
			input.add(ResponseInputItem.ofEasyInputMessage(EasyInputMessage.builder()
				.role(EasyInputMessage.Role.USER).content(message).build()));
		}
		while (true) {
			var response = ApiRequests.call(() -> client.sdk().responses().create(
				request.input(ResponseCreateParams.Input.ofResponse(input)).build()));
			if (!ResponseStatus.COMPLETED.equals(response.status().orElse(null))) {
				throw new RequestException(Kind.INCOMPLETE_RESPONSE, "OpenAI stopped before returning a complete review.");
			}
			var output = response.outputOrThrow();
			var calls = output.stream().filter(ResponseOutputItem::isFunctionCall).map(ResponseOutputItem::asFunctionCall).toList();
			for (var item : output) {
				item.message().map(ResponseInputItem::ofResponseOutputMessage).ifPresent(input::add);
				item.reasoning().map(ResponseInputItem::ofReasoning).ifPresent(input::add);
				item.webSearchCall().map(ResponseInputItem::ofWebSearchCall).ifPresent(input::add);
				item.functionCall().map(ResponseInputItem::ofFunctionCall).ifPresent(input::add);
			}
			if (calls.isEmpty()) {
				history.openAi = List.copyOf(input);
				return output.stream().flatMap(item -> item.message().stream())
					.filter(message -> Phase.FINAL_ANSWER.equals(message.phase().orElse(Phase.FINAL_ANSWER)))
					.flatMap(message -> message.contentOrThrow().stream()).flatMap(content -> content.outputText().stream())
					.flatMap(text -> text.text().stream()).collect(Collectors.joining("\n"));
			}
			for (var call : calls) {
				var result = tools.call(call.name().orElse(null), call.arguments().orElse(null));
				input.add(ResponseInputItem.ofFunctionCallOutput(ResponseInputItem.FunctionCallOutput.builder()
					.callId(call.callIdOrThrow()).output(result.text()).build()));
			}
		}
	}

	static String claude(ReviewPrompt prompt, ReviewTools tools, Claude client, String model, String effort, History history)
		throws IOException {
		var request = client.requestBuilder(model, effort).system(prompt.webSearchSystemPrompt()).maxTokens(8192)
			.addTool(WebSearchTool20250305.builder().build());
		for (var tool : tools.definitions()) {
			var schema = com.anthropic.core.JsonValue.from(tool.inputSchema()).convert(com.anthropic.models.messages.Tool.InputSchema.class);
			request.addTool(com.anthropic.models.messages.Tool.builder().name(tool.name()).description(tool.description())
				.inputSchema(schema).build());
		}
		var messages = new ArrayList<>(history.claude);
		for (String text : prompt.userMessages()) {
			messages.add(builder -> builder.addUserMessage(text));
		}
		messages.forEach(message -> message.accept(request));
		while (true) {
			var response = ApiRequests.call(() -> client.sdk().messages().create(request.build()));
			var reason = response.stopReason().orElse(null);
			if (StopReason.END_TURN.equals(reason)) {
				messages.add(builder -> builder.addMessage(response));
				history.claude = List.copyOf(messages);
				return response.content().stream().flatMap(block -> block.text().stream())
					.map(text -> text.text()).collect(Collectors.joining("\n"));
			}
			if (StopReason.PAUSE_TURN.equals(reason)) {
				request.addMessage(response);
				messages.add(builder -> builder.addMessage(response));
				continue;
			}
			if (!StopReason.TOOL_USE.equals(reason)) {
				throw new RequestException(Kind.INCOMPLETE_RESPONSE, "Claude stopped before returning a complete review.");
			}
			var results = new ArrayList<ContentBlockParam>();
			for (var block : response.content()) {
				block.toolUse().ifPresent(call -> {
					var result = tools.call(call.name(), call._input().convert(JsonNode.class));
					results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder().toolUseId(call.id())
						.content(result.text()).isError(result.error()).build()));
				});
			}
			if (results.isEmpty()) {
				throw new RequestException(Kind.INVALID_API_RESPONSE, "Claude indicated tool use without returning any tool calls.");
			}
			request.addMessage(response).addUserMessageOfContentBlockParams(results);
			messages.add(builder -> builder.addMessage(response).addUserMessageOfContentBlockParams(results));
		}
	}

	static String gemini(ReviewPrompt prompt, ReviewTools tools, Gemini client, String model, String effort, History history)
		throws IOException {
		var functions = tools.definitions().stream().map(tool -> FunctionDeclaration.builder().name(tool.name())
			.description(tool.description()).parametersJsonSchema(tool.inputSchema()).build()).toList();
		var functionsTool = Tool.builder().functionDeclarations(functions).build();
		var request = client.requestBuilder(effort).systemInstruction(Content.fromParts(Part.fromText(prompt.systemPrompt())))
			.tools(functionsTool);
		// Google Search can be combined with custom functions on the Gemini 3 and 4 families.
		if (model.matches("(?:models/)?gemini-[34](?:[.-].*)?")) {
			request.systemInstruction(Content.fromParts(Part.fromText(prompt.webSearchSystemPrompt())))
				.tools(functionsTool, Tool.builder().googleSearch(GoogleSearch.builder()).build())
				.toolConfig(ToolConfig.builder().includeServerSideToolInvocations(true)
					.functionCallingConfig(FunctionCallingConfig.builder().mode(FunctionCallingConfigMode.Known.VALIDATED)));
		}
		var config = request.build();
		var messages = new ArrayList<>(history.gemini);
		messages.add(Content.builder().role("user").parts(prompt.userMessages().stream().map(Part::fromText).toList()).build());
		while (true) {
			var response = ApiRequests.call(() -> client.sdk().models.generateContent(model, messages, config));
			var candidates = response.candidates().orElse(List.of());
			if (candidates.isEmpty()) {
				throw new RequestException(Kind.INVALID_API_RESPONSE, "Gemini returned no completion candidates.");
			}
			var candidate = candidates.getFirst();
			var reason = candidate.finishReason().orElse(null);
			if (reason == null || reason.knownEnum() != FinishReason.Known.STOP) {
				throw new RequestException(Kind.INCOMPLETE_RESPONSE, "Gemini stopped before returning a complete review.");
			}
			var calls = response.functionCalls();
			if (calls.isEmpty()) {
				candidate.content().ifPresent(messages::add);
				history.gemini = List.copyOf(messages);
				return response.text();
			}
			var assistant = candidate.content().orElseThrow(() ->
				new RequestException(Kind.INVALID_API_RESPONSE, "Gemini returned tool calls without a model turn."));
			messages.add(assistant);
			var results = new ArrayList<Part>();
			for (var call : calls) {
				String name = call.name().filter(value -> !value.isBlank())
					.orElseThrow(() -> new RequestException(Kind.INVALID_API_RESPONSE, "Gemini returned an unnamed tool call."));
				var result = tools.call(name, JSON.valueToTree(call.args().orElse(Map.of())));
				var functionResponse = FunctionResponse.builder().name(name)
					.response(Map.of(result.error() ? "error" : "output", result.text()));
				call.id().ifPresent(functionResponse::id);
				results.add(Part.builder().functionResponse(functionResponse).build());
			}
			messages.add(Content.builder().role("user").parts(results).build());
		}
	}

	static String openRouter(ReviewPrompt prompt, ReviewTools tools, OpenRouterChatClient client, String role, String model,
			String effort, History history) throws IOException {
		var request = client.request(model, effort);
		request.putObject("provider").put("require_parameters", true);
		request.set("response_format", JSON.valueToTree(OpenRouterReviewFormat.forRole(role)));
		var declarations = request.putArray("tools");
		declarations.addObject().put("type", "openrouter:web_search");
		for (var tool : tools.definitions()) {
			declarations.addObject().put("type", "function").putObject("function")
				.put("name", tool.name()).put("description", tool.description()).set("parameters", JSON.valueToTree(tool.inputSchema()));
		}
		var messages = request.putArray("messages");
		messages.addObject().put("role", "system").put("content", prompt.webSearchSystemPrompt());
		messages.addAll(history.openRouter);
		for (String message : prompt.userMessages()) {
			messages.addObject().put("role", "user").put("content", message);
		}
		while (true) {
			var choice = client.complete(request);
			var message = choice.path("message");
			String reason = choice.path("finish_reason").asText();
			if (reason.equals("stop")) {
				messages.add(message);
				messages.remove(0);
				history.openRouter = messages;
				return message.path("content").textValue();
			}
			var calls = message.path("tool_calls");
			if (!reason.equals("tool_calls")) {
				String detail = switch (reason) {
					case "length" -> "OpenRouter reached the output token limit.";
					case "content_filter" -> "OpenRouter filtered the model response.";
					case "error" -> "OpenRouter reported an error while generating the model response.";
					default -> "OpenRouter stopped before returning a complete review.";
				};
				throw new RequestException(Kind.INCOMPLETE_RESPONSE, detail);
			}
			if (!calls.isArray() || calls.isEmpty()) {
				throw new RequestException(Kind.INVALID_API_RESPONSE, "OpenRouter indicated tool use without returning any tool calls.");
			}
			messages.add(message);
			for (var call : calls) {
				String id = call.path("id").textValue();
				if (id == null || id.isBlank()) {
					throw new RequestException(Kind.INVALID_API_RESPONSE, "OpenRouter returned a tool call without an ID.");
				}
				var function = call.path("function");
				var result = tools.call(function.path("name").textValue(), function.path("arguments").textValue());
				messages.addObject().put("role", "tool").put("tool_call_id", id).put("content", result.text());
			}
		}
	}

	static final class History {
		private List<ResponseInputItem> openAi = List.of();
		private List<Consumer<MessageCreateParams.Builder>> claude = List.of();
		private List<Content> gemini = List.of();
		private ArrayNode openRouter = JSON.createArrayNode();
	}
}
