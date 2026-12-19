package io.github.lazybear8372.zoltraak.agentcommon;

import static io.github.lazybear8372.zoltraak.agentcommon.AndroidFlagLookup.FLAG_TOOL;
import static io.github.lazybear8372.zoltraak.agentcommon.JadxMcpServer.MANIFEST_TOOL;
import static io.github.lazybear8372.zoltraak.agentcommon.JadxMcpServer.METHOD_TOOL;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lazybear8372.zoltraak.RequestException;
import io.github.lazybear8372.zoltraak.RequestException.Kind;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

final class JadxReviewTools {
	private JadxReviewTools() {
	}

	static String run(URI endpoint, Review review) throws IOException {
		var transport = HttpClientStreamableHttpTransport.builder(endpoint.resolve("/").toString())
			.endpoint(endpoint.getPath())
			.build();
		try (var mcp = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build()) {
			mcp.initialize();
			var tools = mcp.listTools().tools().stream()
				.filter(tool -> METHOD_TOOL.equals(tool.name()) || MANIFEST_TOOL.equals(tool.name()) || FLAG_TOOL.equals(tool.name()))
				.toList();
			if (tools.stream().noneMatch(tool -> METHOD_TOOL.equals(tool.name()))) {
				throw new RequestException(Kind.JADX_MCP_ERROR, "JADX MCP does not provide " + METHOD_TOOL + ".");
			}
			return review.run(new McpLookup(mcp, tools));
		} catch (McpError failure) {
			throw new RequestException(Kind.JADX_MCP_ERROR, "Could not initialize the review agent's JADX MCP session.", failure);
		}
	}

	@FunctionalInterface
	interface Review {
		String run(ReviewTools.Lookup lookup) throws IOException;
	}

	private record McpLookup(McpSyncClient mcp, List<Tool> definitions) implements ReviewTools.Lookup {
		@Override
		public ReviewTools.Result lookup(String name, JsonNode arguments) {
			if (definitions.stream().noneMatch(tool -> tool.name().equals(name))) {
				return new ReviewTools.Result("Unknown JADX MCP tool.", true);
			}
			if (MANIFEST_TOOL.equals(name)) {
				if (arguments != null && !arguments.isNull() && !(arguments.isObject() && arguments.isEmpty())) {
					return new ReviewTools.Result(MANIFEST_TOOL + " takes no arguments.", true);
				}
				return call(name, Map.of());
			}
			if (arguments == null || !arguments.isObject()) {
				return new ReviewTools.Result("Supply the lookup arguments as a JSON object.", true);
			}
			if (FLAG_TOOL.equals(name)) {
				String className = arguments.path("className").textValue();
				String value = arguments.path("value").textValue();
				if (className == null || value == null || arguments.size() != 2) {
					return new ReviewTools.Result("Supply className and value as strings.", true);
				}
				return call(name, Map.of("className", className, "value", value));
			}
			String className = arguments.path("originalClassName").textValue();
			String signature = arguments.path("signature").textValue();
			if (className == null || className.isBlank() || signature == null || signature.isBlank() || arguments.size() != 2) {
				return new ReviewTools.Result("Supply originalClassName and signature as non-empty strings.", true);
			}
			return call(name, Map.of("originalClassName", className, "signature", signature));
		}

		private ReviewTools.Result call(String name, Map<String, Object> arguments) {
			try {
				var result = mcp.callTool(CallToolRequest.builder(name).arguments(arguments).build());
				return result.content().stream().filter(TextContent.class::isInstance).map(TextContent.class::cast)
					.map(text -> new ReviewTools.Result(text.text(), Boolean.TRUE.equals(result.isError()))).findFirst()
					.orElse(new ReviewTools.Result("JADX MCP returned no text for " + name + ".", true));
			} catch (McpError failure) {
				return new ReviewTools.Result("JADX MCP lookup failed: " + failure.getMessage(), true);
			}
		}
	}
}
