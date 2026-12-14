package io.github.lazybear8372.zoltraak.verifier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

final class VerifierHarness {
	private static final String METHOD_TOOL = "get_java_method";
	private static final ObjectMapper JSON = new ObjectMapper();

	private VerifierHarness() {
	}

	static String run(URI endpoint, Review review) throws IOException {
		var transport = HttpClientStreamableHttpTransport.builder(endpoint.resolve("/").toString())
			.endpoint(endpoint.getPath())
			.build();
		try (var mcp = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build()) {
			mcp.initialize();
			var tool = mcp.listTools().tools().stream().filter(t -> METHOD_TOOL.equals(t.name())).findFirst()
				.orElseThrow(() -> new IOException("JADX MCP does not provide " + METHOD_TOOL + "."));
			return review.run(new MethodLookup(mcp, tool));
		} catch (McpError failure) {
			throw new IOException("Could not connect to JADX MCP: " + failure.getMessage(), failure);
		}
	}

	static String requireFinding(String finding) throws IOException {
		if (finding == null || finding.isBlank()) {
			throw new IOException("Verifier returned no findings.");
		}
		return finding;
	}

	@FunctionalInterface
	interface Review {
		String run(MethodLookup lookup) throws IOException;
	}

	static final class MethodLookup {
		private final McpSyncClient mcp;
		private final Tool definition;

		private MethodLookup(McpSyncClient mcp, Tool definition) {
			this.mcp = mcp;
			this.definition = definition;
		}

		Tool definition() {
			return definition;
		}

		LookupResult lookup(String name, String arguments) {
			try {
				return lookup(name, arguments == null ? null : JSON.readTree(arguments));
			} catch (JsonProcessingException failure) {
				return new LookupResult("Supply the lookup arguments as a JSON object.", true);
			}
		}

		LookupResult lookup(String name, JsonNode arguments) {
			if (!METHOD_TOOL.equals(name)) {
				return new LookupResult("Unknown tool. Use " + METHOD_TOOL + ".", true);
			}
			if (arguments == null || !arguments.isObject()) {
				return new LookupResult("Supply the lookup arguments as a JSON object.", true);
			}
			String className = arguments.path("originalClassName").textValue();
			String signature = arguments.path("signature").textValue();
			if (className == null || className.isBlank() || signature == null || signature.isBlank() || arguments.size() != 2) {
				return new LookupResult("Supply originalClassName and signature as non-empty strings.", true);
			}
			try {
				var result = mcp.callTool(CallToolRequest.builder(METHOD_TOOL)
					.arguments(Map.of("originalClassName", className, "signature", signature)).build());
				return result.content().stream().filter(TextContent.class::isInstance).map(TextContent.class::cast)
					.map(text -> new LookupResult(text.text(), Boolean.TRUE.equals(result.isError()))).findFirst()
					.orElse(new LookupResult("JADX MCP returned no method text.", true));
			} catch (McpError failure) {
				return new LookupResult("JADX MCP lookup failed: " + failure.getMessage(), true);
			}
		}
	}

	record LookupResult(String text, boolean error) {
	}
}
