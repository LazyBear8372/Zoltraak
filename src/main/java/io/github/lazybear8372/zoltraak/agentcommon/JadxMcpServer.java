package io.github.lazybear8372.zoltraak.agentcommon;

import io.github.lazybear8372.zoltraak.ApkManifest;
import io.github.lazybear8372.zoltraak.mapping.JadxOutput;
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
	static final String METHOD_TOOL = "get_java_method";
	static final String MANIFEST_TOOL = "get_android_manifest";
	private static final String LOOPBACK = "127.0.0.1";
	private static final String ENDPOINT = "/mcp";
	private final JadxOutput output;
	private final Server http = new Server();
	private final ServerConnector connector = new ServerConnector(http);
	private final McpSyncServer mcp;
	private boolean closed;

	private JadxMcpServer(JadxOutput output, Path androidJar, boolean sweepIdleSessions) {
		this.output = output;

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
		var readOnly = ToolAnnotations.builder().readOnlyHint(true).openWorldHint(false).build();
		var methodTool = Tool.builder(METHOD_TOOL, schema)
			.description("Read a single decompiled Java method from this server's APK.")
			.annotations(readOnly)
			.build();
		var manifestTool = Tool.builder(MANIFEST_TOOL,
				Map.of("type", "object", "properties", Map.of(), "required", List.of(), "additionalProperties", false))
			.description("Read this APK's AndroidManifest.xml, including SDK targets, permissions, and component declarations.")
			.annotations(readOnly)
			.build();
		var server = McpServer.sync(transport)
			.serverInfo("zoltraak-jadx", JadxOutput.version())
			.capabilities(ServerCapabilities.builder().tools(false).build())
			.toolCall(methodTool, (exchange, request) -> readMethod(request.arguments()))
			.toolCall(manifestTool, (exchange, request) -> readManifest(request.arguments()));
		if (androidJar != null) {
			var lookup = new AndroidFlagLookup(androidJar);
			server.toolCall(AndroidFlagLookup.definition(readOnly), (exchange, request) -> readFlags(lookup, request.arguments()));
		}
		mcp = server.build();
	}

	public static JadxMcpServer start(JadxOutput output) throws IOException {
		return start(output, null);
	}

	public static JadxMcpServer start(JadxOutput output, Path androidJar) throws IOException {
		return start(output, androidJar, false);
	}

	public static void serve(JadxOutput output) throws IOException {
		try (var server = start(output, null, true)) {
			System.out.printf("JADX MCP for %s: %s%n", output.apk(), server.endpoint());
			server.waitForShutdown();
		}
	}

	private static JadxMcpServer start(JadxOutput output, Path androidJar, boolean sweepIdleSessions) throws IOException {
		var server = new JadxMcpServer(output, androidJar, sweepIdleSessions);
		try {
			server.http.start();
			return server;
		} catch (Exception failure) {
			try {
				server.close();
			} catch (IOException | RuntimeException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw new IOException("Could not start the JADX MCP server for " + output.apk() + ": " + failure.getMessage(), failure);
		}
	}

	public URI endpoint() {
		return URI.create("http://" + LOOPBACK + ":" + connector.getLocalPort() + ENDPOINT);
	}

	private void waitForShutdown() {
		Thread shutdown = new Thread(() -> {
			// JVM shutdown can exit before the caller closes the decompiler output.
			try (output) {
				close();
			} catch (IOException failure) {
				System.err.println(failure.getMessage());
			}
		}, "stop-jadx-mcp");
		Runtime runtime = Runtime.getRuntime();
		runtime.addShutdownHook(shutdown);
		try {
			http.join();
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
		} finally {
			try {
				runtime.removeShutdownHook(shutdown);
			} catch (IllegalStateException ignored) {
				// The JVM is already running its shutdown hooks.
			}
		}
	}

	private CallToolResult readMethod(Map<String, Object> arguments) {
		try {
			var method = output.findJavaMethod((String) arguments.get("originalClassName"), (String) arguments.get("signature"));
			if (method.status() == Status.MAPPED) {
				return result(method.code(), false);
			}
			return result("Java method unavailable (" + method.status() + ").", true);
		} catch (IOException failure) {
			return result("Could not read the decompiled class.", true);
		}
	}

	private CallToolResult readManifest(Map<String, Object> arguments) {
		if (arguments != null && !arguments.isEmpty()) {
			return result("get_android_manifest takes no arguments.", true);
		}
		try {
			return result(ApkManifest.readXml(output.apk()), false);
		} catch (IOException failure) {
			return result("Could not read AndroidManifest.xml from this APK.", true);
		}
	}

	private static CallToolResult result(String message, boolean error) {
		return CallToolResult.builder().content(List.of(TextContent.builder(message).build())).isError(error).build();
	}

	private static CallToolResult readFlags(AndroidFlagLookup lookup, Map<String, Object> arguments) {
		try {
			return result(lookup.lookup(arguments), false);
		} catch (IllegalArgumentException failure) {
			return result(failure.getMessage(), true);
		} catch (IOException failure) {
			return result("Could not read constants from the selected android.jar.", true);
		}
	}

	@Override
	public synchronized void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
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
