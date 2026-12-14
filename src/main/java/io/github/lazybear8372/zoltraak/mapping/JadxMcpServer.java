package io.github.lazybear8372.zoltraak.mapping;

import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Status;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;

public final class JadxMcpServer implements AutoCloseable {
	private static final String LOOPBACK = "127.0.0.1";
	private static final String ENDPOINT = "/mcp";
	private final Path apk;
	private final JadxOutput output;
	private final JadxMethodIndex methods;
	private final Server http = new Server();
	private final ServerConnector connector = new ServerConnector(http);
	private final McpSyncServer mcp;
	private boolean closed;

	private JadxMcpServer(Path apk, JadxOutput output, boolean sweepIdleSessions) throws IOException {
		this.apk = apk;
		this.output = output;
		methods = new JadxMethodIndex(output.sources());

		var transportBuilder = HttpServletStreamableServerTransportProvider.builder()
			.mcpEndpoint(ENDPOINT)
			.httpHeaderValidator(DefaultServerTransportSecurityValidator.builder()
				.allowedHost(LOOPBACK + ":*")
				.allowedOrigin("http://" + LOOPBACK + ":*")
				.build());
		if (!sweepIdleSessions) {
			// MCP SDK 2.2.0 leaves the session sweeper thread alive after shutdown.
			transportBuilder.sessionSweepInterval(null);
		}
		var transport = transportBuilder.build();
		connector.setHost(LOOPBACK);
		http.addConnector(connector);
		var context = new ServletContextHandler("/");
		context.addServlet(transport, ENDPOINT);
		http.setHandler(context);

		var schema = Map.<String, Object>of(
			"type", "object",
			"properties", Map.of(
				"originalClassName", Map.of("type", "string", "minLength", 1,
					"description", "The originalClassName from the Java method slice"),
				"signature", Map.of("type", "string", "minLength", 1,
					"description", "The method name and DEX descriptor from the Java method slice")),
			"required", List.of("originalClassName", "signature"),
			"additionalProperties", false);
		var tool = Tool.builder("get_java_method", schema)
			.description("Read a single decompiled Java method from this server's APK.")
			.annotations(ToolAnnotations.builder().readOnlyHint(true).openWorldHint(false).build())
			.build();
		mcp = McpServer.sync(transport)
			.serverInfo("zoltraak-jadx", JadxOutput.version())
			.capabilities(ServerCapabilities.builder().tools(false).build())
			.toolCall(tool, (exchange, request) -> readMethod(request.arguments()))
			.build();
	}

	public static JadxMcpServer start(Path apk) throws IOException {
		return start(apk, true);
	}

	public static JadxMcpServer startForMapping(Path apk) throws IOException {
		return start(apk, false);
	}

	private static JadxMcpServer start(Path apk, boolean sweepIdleSessions) throws IOException {
		JadxOutput output = JadxOutput.decompile(apk);
		JadxMcpServer server;
		try {
			server = new JadxMcpServer(apk, output, sweepIdleSessions);
		} catch (IOException | RuntimeException failure) {
			closeAfterFailure(output, failure);
			throw failure;
		}
		try {
			server.http.start();
			return server;
		} catch (Exception failure) {
			closeAfterFailure(server, failure);
			throw new IOException("Could not start the JADX MCP server for " + apk + ": " + failure.getMessage(), failure);
		}
	}

	public URI endpoint() {
		return URI.create("http://" + LOOPBACK + ":" + connector.getLocalPort() + ENDPOINT);
	}

	public Path writeSlices(Path input, TaintPaths taintPaths) throws IOException {
		return JavaMethodSlices.writeReport(mapSlices(input, taintPaths));
	}

	public JavaMethodSlices.Report mapSlices(Path input, TaintPaths taintPaths) throws IOException {
		return JavaMethodSlices.map(apk, input, taintPaths, methods);
	}

	public void awaitShutdown() throws InterruptedException {
		http.join();
	}

	private CallToolResult readMethod(Map<String, Object> arguments) {
		try {
			var method = methods.find((String) arguments.get("originalClassName"), (String) arguments.get("signature"));
			if (method.status() == Status.MAPPED) {
				return result(method.code(), false);
			}
			return result("Java method unavailable (" + method.status() + ").", true);
		} catch (IOException failure) {
			return result("Could not read the decompiled class.", true);
		}
	}

	private static CallToolResult result(String message, boolean error) {
		return CallToolResult.builder().content(List.of(TextContent.builder(message).build())).isError(error).build();
	}

	private static void closeAfterFailure(AutoCloseable resource, Exception failure) {
		try {
			resource.close();
		} catch (Exception cleanup) {
			failure.addSuppressed(cleanup);
		}
	}

	@Override
	public synchronized void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
		try (output) {
			try {
				mcp.close();
			} finally {
				try {
					http.stop();
				} catch (Exception failure) {
					throw new IOException("Could not stop the JADX MCP server.", failure);
				}
			}
		}
	}
}
