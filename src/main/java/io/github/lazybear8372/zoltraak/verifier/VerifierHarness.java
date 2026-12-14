package io.github.lazybear8372.zoltraak.verifier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.core.JsonValue;
import com.openai.models.responses.EasyInputMessage;
import com.openai.models.responses.FunctionTool;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseFunctionToolCall;
import com.openai.models.responses.ResponseIncludable;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseOutputMessage.Phase;
import com.openai.models.responses.ResponseStatus;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

final class VerifierHarness {
	private static final String METHOD_TOOL = "get_java_method";
	private static final ObjectMapper JSON = new ObjectMapper();

	private VerifierHarness() {
	}

	static String run(VerifierPrompt prompt, URI endpoint, ResponseCreateParams.Builder request,
		Function<ResponseCreateParams, Response> respond) throws IOException {
		var transport = HttpClientStreamableHttpTransport.builder(endpoint.resolve("/").toString())
			.endpoint(endpoint.getPath())
			.build();
		try (var mcp = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build()) {
			mcp.initialize();
			var tool = mcp.listTools().tools().stream().filter(t -> METHOD_TOOL.equals(t.name())).findFirst()
				.orElseThrow(() -> new IOException("JADX MCP does not provide " + METHOD_TOOL + "."));
			var parameters = FunctionTool.Parameters.builder();
			tool.inputSchema().forEach((key, value) -> parameters.putAdditionalProperty(key, JsonValue.from(value)));
			request.instructions(prompt.systemPrompt()).store(false).addInclude(ResponseIncludable.REASONING_ENCRYPTED_CONTENT)
				.addTool(FunctionTool.builder().name(tool.name()).description(tool.description())
					.parameters(parameters.build()).strict(true).build());

			var input = new ArrayList<ResponseInputItem>();
			for (String message : prompt.userMessages()) {
				input.add(ResponseInputItem.ofEasyInputMessage(EasyInputMessage.builder()
					.role(EasyInputMessage.Role.USER).content(message).build()));
			}
			while (true) {
				Response response = respond.apply(request.input(ResponseCreateParams.Input.ofResponse(input)).build());
				if (!ResponseStatus.COMPLETED.equals(response.status().orElse(null))) {
					throw new IOException("Verifier response did not complete: " + response.status().map(Object::toString).orElse("unknown"));
				}
				var output = response.outputOrThrow();
				var calls = output.stream().filter(ResponseOutputItem::isFunctionCall).map(ResponseOutputItem::asFunctionCall).toList();
				if (calls.isEmpty()) {
					String finding = output.stream().flatMap(item -> item.message().stream())
						.filter(message -> Phase.FINAL_ANSWER.equals(message.phase().orElse(Phase.FINAL_ANSWER)))
						.flatMap(message -> message.contentOrThrow().stream()).flatMap(content -> content.outputText().stream())
						.flatMap(text -> text.text().stream()).collect(Collectors.joining("\n"));
					if (finding.isBlank()) {
						throw new IOException("Verifier returned no findings.");
					}
					return finding;
				}
				for (var item : output) {
					item.message().map(ResponseInputItem::ofResponseOutputMessage).ifPresent(input::add);
					item.reasoning().map(ResponseInputItem::ofReasoning).ifPresent(input::add);
					item.functionCall().map(ResponseInputItem::ofFunctionCall).ifPresent(input::add);
				}
				for (var call : calls) {
					input.add(ResponseInputItem.ofFunctionCallOutput(ResponseInputItem.FunctionCallOutput.builder()
						.callId(call.callIdOrThrow()).output(lookup(mcp, call)).build()));
				}
			}
		} catch (McpError failure) {
			throw new IOException("Could not connect to JADX MCP: " + failure.getMessage(), failure);
		}
	}

	private static String lookup(McpSyncClient mcp, ResponseFunctionToolCall call) {
		if (call.name().filter(METHOD_TOOL::equals).isEmpty()) {
			return "Unknown tool. Use " + METHOD_TOOL + ".";
		}
		try {
			var arguments = JSON.readTree(call.arguments().orElse("{}"));
			if (arguments == null || !arguments.isObject()) {
				return "Supply the lookup arguments as a JSON object.";
			}
			String className = arguments.path("originalClassName").textValue();
			String signature = arguments.path("signature").textValue();
			if (className == null || className.isBlank() || signature == null || signature.isBlank() || arguments.size() != 2) {
				return "Supply originalClassName and signature as non-empty strings.";
			}
			var result = mcp.callTool(CallToolRequest.builder(METHOD_TOOL)
				.arguments(Map.of("originalClassName", className, "signature", signature)).build());
			return result.content().stream().filter(TextContent.class::isInstance).map(TextContent.class::cast)
				.map(TextContent::text).findFirst().orElse("JADX MCP returned no method text.");
		} catch (JsonProcessingException failure) {
			return "Supply the lookup arguments as a JSON object.";
		} catch (McpError failure) {
			return "JADX MCP lookup failed: " + failure.getMessage();
		}
	}
}
