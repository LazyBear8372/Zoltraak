package io.github.lazybear8372.zoltraak.verifier;

import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.types.Content;
import com.google.genai.types.FinishReason;
import com.google.genai.types.FunctionDeclaration;
import com.google.genai.types.FunctionResponse;
import com.google.genai.types.Part;
import com.google.genai.types.Tool;
import com.openai.core.JsonValue;
import com.openai.models.responses.EasyInputMessage;
import com.openai.models.responses.FunctionTool;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseIncludable;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseOutputMessage.Phase;
import com.openai.models.responses.ResponseStatus;
import io.github.lazybear8372.zoltraak.RequestException;
import io.github.lazybear8372.zoltraak.RequestException.Kind;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Claude;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Gemini;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.OpenAi;
import io.github.lazybear8372.zoltraak.openrouter.OpenRouterChatClient;
import io.github.lazybear8372.zoltraak.verifier.VerifierHarness.MethodLookup;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

final class VerifierProviders {
	private static final ObjectMapper JSON = new ObjectMapper();

	private VerifierProviders() {
	}

	static String openAi(VerifierPrompt prompt, MethodLookup lookup, OpenAi client, String model, String effort)
		throws IOException {
		var tool = lookup.definition();
		var parameters = FunctionTool.Parameters.builder();
		tool.inputSchema().forEach((key, value) -> parameters.putAdditionalProperty(key, JsonValue.from(value)));
		var request = client.requestBuilder(model, effort).instructions(prompt.systemPrompt())
			.store(false).addInclude(ResponseIncludable.REASONING_ENCRYPTED_CONTENT)
			.addTool(FunctionTool.builder().name(tool.name()).description(tool.description())
				.parameters(parameters.build()).strict(true).build());

		var input = new ArrayList<ResponseInputItem>();
		for (String message : prompt.userMessages()) {
			input.add(ResponseInputItem.ofEasyInputMessage(EasyInputMessage.builder()
				.role(EasyInputMessage.Role.USER).content(message).build()));
		}
		while (true) {
			var response = client.sdk().responses().create(request.input(ResponseCreateParams.Input.ofResponse(input)).build());
			if (!ResponseStatus.COMPLETED.equals(response.status().orElse(null))) {
				throw new RequestException(Kind.INCOMPLETE_RESPONSE, "OpenAI stopped before returning a complete verifier review.");
			}
			var output = response.outputOrThrow();
			var calls = output.stream().filter(ResponseOutputItem::isFunctionCall).map(ResponseOutputItem::asFunctionCall).toList();
			if (calls.isEmpty()) {
				return output.stream().flatMap(item -> item.message().stream())
					.filter(message -> Phase.FINAL_ANSWER.equals(message.phase().orElse(Phase.FINAL_ANSWER)))
					.flatMap(message -> message.contentOrThrow().stream()).flatMap(content -> content.outputText().stream())
					.flatMap(text -> text.text().stream()).collect(Collectors.joining("\n"));
			}
			for (var item : output) {
				item.message().map(ResponseInputItem::ofResponseOutputMessage).ifPresent(input::add);
				item.reasoning().map(ResponseInputItem::ofReasoning).ifPresent(input::add);
				item.functionCall().map(ResponseInputItem::ofFunctionCall).ifPresent(input::add);
			}
			for (var call : calls) {
				var result = lookup.lookup(call.name().orElse(null), call.arguments().orElse(null));
				input.add(ResponseInputItem.ofFunctionCallOutput(ResponseInputItem.FunctionCallOutput.builder()
					.callId(call.callIdOrThrow()).output(result.text()).build()));
			}
		}
	}

	static String claude(VerifierPrompt prompt, MethodLookup lookup, Claude client, String model, String effort)
		throws IOException {
		var tool = lookup.definition();
		var schema = com.anthropic.core.JsonValue.from(tool.inputSchema()).convert(com.anthropic.models.messages.Tool.InputSchema.class);
		var request = client.requestBuilder(model, effort).system(prompt.systemPrompt()).maxTokens(8192)
			.addTool(com.anthropic.models.messages.Tool.builder().name(tool.name()).description(tool.description())
				.inputSchema(schema).build());
		prompt.userMessages().forEach(request::addUserMessage);
		while (true) {
			var response = client.sdk().messages().create(request.build());
			var reason = response.stopReason().orElse(null);
			if (StopReason.END_TURN.equals(reason)) {
				return response.content().stream().flatMap(block -> block.text().stream())
					.map(text -> text.text()).collect(Collectors.joining("\n"));
			}
			if (!StopReason.TOOL_USE.equals(reason)) {
				throw new RequestException(Kind.INCOMPLETE_RESPONSE, "Claude stopped before returning a complete verifier review.");
			}
			var results = new ArrayList<ContentBlockParam>();
			for (var block : response.content()) {
				block.toolUse().ifPresent(call -> {
					var result = lookup.lookup(call.name(), call._input().convert(JsonNode.class));
					results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder().toolUseId(call.id())
						.content(result.text()).isError(result.error()).build()));
				});
			}
			if (results.isEmpty()) {
				throw new RequestException(Kind.INVALID_API_RESPONSE, "Claude indicated tool use without returning any tool calls.");
			}
			request.addMessage(response).addUserMessageOfContentBlockParams(results);
		}
	}

	static String gemini(VerifierPrompt prompt, MethodLookup lookup, Gemini client, String model, String effort)
		throws IOException {
		var tool = lookup.definition();
		var config = client.requestBuilder(effort)
			.systemInstruction(Content.fromParts(Part.fromText(prompt.systemPrompt())))
			.tools(Tool.builder().functionDeclarations(FunctionDeclaration.builder().name(tool.name())
				.description(tool.description()).parametersJsonSchema(tool.inputSchema()).build()).build())
			.build();
		var history = new ArrayList<Content>();
		history.add(Content.builder().role("user").parts(prompt.userMessages().stream().map(Part::fromText).toList()).build());
		while (true) {
			var response = client.sdk().models.generateContent(model, history, config);
			var candidates = response.candidates().orElse(List.of());
			if (candidates.isEmpty()) {
				throw new RequestException(Kind.INVALID_API_RESPONSE, "Gemini returned no completion candidates.");
			}
			var candidate = candidates.getFirst();
			var reason = candidate.finishReason().orElse(null);
			if (reason == null || reason.knownEnum() != FinishReason.Known.STOP) {
				throw new RequestException(Kind.INCOMPLETE_RESPONSE, "Gemini stopped before returning a complete verifier review.");
			}
			var calls = response.functionCalls();
			if (calls.isEmpty()) {
				return response.text();
			}
			var assistant = candidate.content().orElseThrow(() ->
				new RequestException(Kind.INVALID_API_RESPONSE, "Gemini returned tool calls without a model turn."));
			history.add(assistant);
			var results = new ArrayList<Part>();
			for (var call : calls) {
				String name = call.name().filter(value -> !value.isBlank())
					.orElseThrow(() -> new RequestException(Kind.INVALID_API_RESPONSE, "Gemini returned an unnamed tool call."));
				var result = lookup.lookup(name, JSON.valueToTree(call.args().orElse(Map.of())));
				var functionResponse = FunctionResponse.builder().name(name)
					.response(Map.of(result.error() ? "error" : "output", result.text()));
				call.id().ifPresent(functionResponse::id);
				results.add(Part.builder().functionResponse(functionResponse).build());
			}
			history.add(Content.builder().role("user").parts(results).build());
		}
	}

	static String openRouter(VerifierPrompt prompt, MethodLookup lookup, OpenRouterChatClient client, String model, String effort)
		throws IOException {
		var tool = lookup.definition();
		var request = client.request(model, effort);
		request.putObject("provider").put("require_parameters", true);
		request.putArray("tools").addObject().put("type", "function").putObject("function")
			.put("name", tool.name()).put("description", tool.description()).set("parameters", JSON.valueToTree(tool.inputSchema()));
		var messages = request.putArray("messages");
		messages.addObject().put("role", "system").put("content", prompt.systemPrompt());
		for (String message : prompt.userMessages()) {
			messages.addObject().put("role", "user").put("content", message);
		}
		while (true) {
			var choice = client.complete(request);
			var message = choice.path("message");
			String reason = choice.path("finish_reason").asText();
			if (reason.equals("stop")) {
				return message.path("content").textValue();
			}
			var calls = message.path("tool_calls");
			if (!reason.equals("tool_calls")) {
				String detail = switch (reason) {
					case "length" -> "OpenRouter reached the output token limit.";
					case "content_filter" -> "OpenRouter filtered the model response.";
					case "error" -> "OpenRouter reported an error while generating the model response.";
					default -> "OpenRouter stopped before returning a complete verifier review.";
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
				var result = lookup.lookup(function.path("name").textValue(), function.path("arguments").textValue());
				messages.addObject().put("role", "tool").put("tool_call_id", id).put("content", result.text());
			}
		}
	}
}
