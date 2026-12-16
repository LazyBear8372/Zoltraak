package io.github.lazybear8372.zoltraak.dashboard;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOError;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PipelineDashboard implements AutoCloseable {
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final byte[] HEARTBEAT = ": keep-alive\n\n".getBytes(StandardCharsets.UTF_8);
	private static final String ARTIFACT_PREFIX = "/artifacts/";
	private final HttpServer server;
	private final ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
	private final PipelineProgress progress;

	private PipelineDashboard(PipelineProgress progress) throws IOException {
		this.progress = progress;
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(requests);
		server.createContext("/", this::handle);
		server.start();
	}

	public static PipelineDashboard start(PipelineProgress progress) {
		try {
			var dashboard = new PipelineDashboard(progress);
			System.out.printf("Pipeline dashboard: http://localhost:%d/%n", dashboard.port());
			return dashboard;
		} catch (IOException failure) {
			System.err.println("Pipeline dashboard unavailable: " + failure.getMessage());
			return null;
		}
	}

	private int port() {
		return server.getAddress().getPort();
	}

	public void waitForArtifactReview() {
		var console = System.console();
		if (console != null && console.isTerminal() && progress.hasArtifacts()) {
			try {
				console.readLine("Dashboard: http://localhost:%d/ (press Enter to close)%n", port());
			} catch (IOError disconnected) {
				// The terminal may close before the review is dismissed.
			}
		}
	}

	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			String host = exchange.getRequestHeaders().getFirst("Host");
			String site = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
			boolean localHost = ("localhost:" + port()).equalsIgnoreCase(host) || ("127.0.0.1:" + port()).equals(host);
			if (!localHost || "cross-site".equals(site)) {
				exchange.sendResponseHeaders(403, -1);
				return;
			}
			if (!"GET".equals(exchange.getRequestMethod())) {
				exchange.getResponseHeaders().set("Allow", "GET");
				exchange.sendResponseHeaders(405, -1);
				return;
			}
			var headers = exchange.getResponseHeaders();
			headers.set("Cache-Control", "no-store");
			headers.set("X-Content-Type-Options", "nosniff");
			headers.set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; frame-ancestors 'none';"
				+ " base-uri 'none'; form-action 'none'");
			String path = exchange.getRequestURI().getRawPath();
			if (path.startsWith(ARTIFACT_PREFIX)) {
				artifact(exchange, path.substring(ARTIFACT_PREFIX.length()));
				return;
			}
			switch (path) {
				case "/" -> resource(exchange, "index.html", "text/html");
				case "/dashboard.css" -> resource(exchange, "dashboard.css", "text/css");
				case "/dashboard.js" -> resource(exchange, "dashboard.js", "text/javascript");
				case "/events" -> stream(exchange);
				default -> exchange.sendResponseHeaders(404, -1);
			}
		}
	}

	private void artifact(HttpExchange exchange, String identifier) throws IOException {
		int id;
		try {
			id = Integer.parseInt(identifier);
		} catch (NumberFormatException invalidId) {
			exchange.sendResponseHeaders(404, -1);
			return;
		}
		var artifact = progress.artifact(id);
		try (var input = openArtifact(artifact)) {
			if (input == null) {
				exchange.sendResponseHeaders(404, -1);
				return;
			}
			var headers = exchange.getResponseHeaders();
			headers.set("Content-Type", "text/plain; charset=utf-8");
			headers.set("Content-Security-Policy", "default-src 'none'; sandbox; frame-ancestors 'none'");
			String filename = artifact.view().filename().replaceAll("[^A-Za-z0-9._-]", "_");
			headers.set("Content-Disposition", "inline; filename=\"" + filename + "\"");
			exchange.sendResponseHeaders(200, 0);
			input.transferTo(exchange.getResponseBody());
		}
	}

	private static InputStream openArtifact(PipelineProgress.Artifact artifact) {
		if (artifact == null) {
			return null;
		}
		var path = artifact.path();
		try {
			if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && path.equals(path.toRealPath())) {
				return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
			}
		} catch (IOException unavailable) {
			// An output may have been moved or removed after it was listed.
		}
		return null;
	}

	private static void resource(HttpExchange exchange, String filename, String mimeType) throws IOException {
		try (var input = PipelineDashboard.class.getResourceAsStream("/dashboard/" + filename)) {
			if (input == null) {
				exchange.sendResponseHeaders(404, -1);
				return;
			}
			byte[] content = input.readAllBytes();
			exchange.getResponseHeaders().set("Content-Type", mimeType + "; charset=utf-8");
			exchange.sendResponseHeaders(200, content.length);
			exchange.getResponseBody().write(content);
		}
	}

	private void stream(HttpExchange exchange) throws IOException {
		exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
		exchange.sendResponseHeaders(200, 0);
		var output = exchange.getResponseBody();
		long previous = -1;
		try {
			for (;;) {
				var snapshot = progress.awaitChange(previous, 15_000);
				if (snapshot == null) {
					output.write(HEARTBEAT);
					output.flush();
					continue;
				}
				String event = "data: " + JSON.writeValueAsString(snapshot) + "\n\n";
				output.write(event.getBytes(StandardCharsets.UTF_8));
				output.flush();
				previous = snapshot.revision();
				if (snapshot.status() != PipelineProgress.Status.RUNNING) {
					return;
				}
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		} catch (IOException disconnected) {
			// A browser may close or reconnect without affecting the analysis.
		}
	}

	@Override
	public void close() {
		server.stop(1);
		requests.shutdownNow();
	}
}
