package io.github.lazybear8372.zoltraak.agentcommon;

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
import java.util.Map;

final class JadxReviewTools {
	private static final String METHOD_TOOL = "get_java_method";

	private JadxReviewTools() {
	}

	static String run(URI endpoint, Review review) throws IOException {
		var transport = HttpClientStreamableHttpTransport.builder(endpoint.resolve("/").toString())
			.endpoint(endpoint.getPath())
			.build();
		try (var mcp = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build()) {
			mcp.initialize();
			var tool = mcp.listTools().tools().stream().filter(t -> METHOD_TOOL.equals(t.name())).findFirst()
				.orElseThrow(() -> new RequestException(Kind.JADX_MCP_ERROR, "JADX MCP does not provide " + METHOD_TOOL + "."));
			return review.run(new MethodLookup(mcp, tool));
		} catch (McpError failure) {
			throw new RequestException(Kind.JADX_MCP_ERROR, "Could not initialize the review agent's JADX MCP session.", failure);
		}
	}

	@FunctionalInterface
	interface Review {
		String run(MethodLookup lookup) throws IOException;
	}

	static final class MethodLookup implements ReviewTools.Lookup {
		private final McpSyncClient mcp;
		private final Tool definition;

		private MethodLookup(McpSyncClient mcp, Tool definition) {
			this.mcp = mcp;
			this.definition = definition;
		}

		@Override
		public Tool definition() {
			return definition;
		}

		@Override
		public ReviewTools.Result lookup(String name, JsonNode arguments) {
			if (!METHOD_TOOL.equals(name)) {
				return new ReviewTools.Result("Unknown tool. Use " + METHOD_TOOL + ".", true);
			}
			if (arguments == null || !arguments.isObject()) {
				return new ReviewTools.Result("Supply the lookup arguments as a JSON object.", true);
			}
			String className = arguments.path("originalClassName").textValue();
			String signature = arguments.path("signature").textValue();
			if (className == null || className.isBlank() || signature == null || signature.isBlank() || arguments.size() != 2) {
				return new ReviewTools.Result("Supply originalClassName and signature as non-empty strings.", true);
			}
			try {
				var result = mcp.callTool(CallToolRequest.builder(METHOD_TOOL)
					.arguments(Map.of("originalClassName", className, "signature", signature)).build());
				return result.content().stream().filter(TextContent.class::isInstance).map(TextContent.class::cast)
					.map(text -> new ReviewTools.Result(text.text(), Boolean.TRUE.equals(result.isError()))).findFirst()
					.orElse(new ReviewTools.Result("JADX MCP returned no method text.", true));
			} catch (McpError failure) {
				return new ReviewTools.Result("JADX MCP lookup failed: " + failure.getMessage(), true);
			}
		}
	}
}
