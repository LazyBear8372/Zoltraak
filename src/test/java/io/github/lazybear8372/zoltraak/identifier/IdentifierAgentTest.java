package io.github.lazybear8372.zoltraak.identifier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.lazybear8372.zoltraak.ApiRequests;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.ExternalCall;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.MethodSignature;
import io.github.lazybear8372.zoltraak.openrouter.OpenRouterChatClient;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Regression guard for signature-only classification while Identifier tools are disabled. */
public final class IdentifierAgentTest {
	private static final ObjectMapper JSON = new ObjectMapper();

	private IdentifierAgentTest() { }

	public static void main(String[] args) throws Exception {
		ApiRequests.configure(Map.of("apiRequestsPerMinute", 60000));
		var requests = new CopyOnWriteArrayList<JsonNode>();
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			try (exchange) {
				var request = JSON.readTree(exchange.getRequestBody());
				requests.add(request);
				if (requests.size() > 2) {
					byte[] error = JSON.writeValueAsBytes(Map.of("error", Map.of("code", 402, "message", "fixture credits exhausted")));
					exchange.sendResponseHeaders(402, error.length);
					exchange.getResponseBody().write(error);
					return;
				}
				var result = JSON.createObjectNode();
				var results = result.putArray("results");
				var input = JSON.readTree(request.path("messages").get(1).path("content").asText());
				for (var candidate : input.path("candidates")) {
					int id = candidate.path("candidateId").asInt();
					var positions = results.addObject().put("candidateId", id).putArray("positions");
					if (id == 1) positions.addObject().put("role", "sink").put("target", "parameter").put("parameterIndex", 1);
				}
				var choice = JSON.createObjectNode().put("finish_reason", "stop");
				choice.putObject("message").put("role", "assistant").put("content", JSON.writeValueAsString(result));
				byte[] bytes = JSON.writeValueAsBytes(Map.of("choices", List.of(choice)));
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		Path directory = Files.createTempDirectory("identifier-signatures-");
		server.start();
		try {
			var constructor = OpenRouterChatClient.class.getDeclaredConstructor(String.class, URI.class);
			constructor.setAccessible(true);
			try (var client = new OpenRouterIdentifierClient(constructor.newInstance("fixture",
				URI.create("http://127.0.0.1:" + server.getAddress().getPort())))) {
				var methods = new ArrayList<ExternalCall>();
				methods.add(new ExternalCall(new MethodSignature("Ljava/lang/reflect/Method;", "invoke",
					"(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;"), true,
					List.of(new MethodSignature("Ldemo/App;", "review", "()V"))));
				for (int i = 0; i < 20; i++) methods.add(new ExternalCall(new MethodSignature("Ldemo/Api;", "call" + i, "()V"), false));
				var candidates = new ApkCandidates(methods, List.of());
				var identifier = new SourceSinkIdentifier("test", "", "fixture", "default", client);
				var artifacts = new ArrayList<Path>();
				var completed = new ArrayList<Integer>();
				var batches = identifier.classify(candidates, batch -> new IdentifierLookupLog(
					directory.resolve("batch-" + batch + ".jsonl"), "fixture", batch, artifacts::add), completed::add);
				check(batches.size() == 2 && requests.size() == 2 && completed.equals(List.of(20, 1)),
					"Expected one classification request per batch and accurate candidate progress.");
				check(FlowDroidSourceSinkXml.export(directory.resolve("result.xml"), batches).isPresent(), "XML contract changed.");
				for (var request : requests) {
					check(!request.has("tools") && !request.has("tool_choice"), "Identifier tools were still exposed.");
					String instructions = request.path("messages").get(0).path("content").asText();
					check(!instructions.contains("get_java_method") && !instructions.contains("JADX")
						&& !instructions.contains("lookup"), "Identifier still received lookup instructions.");
					var input = JSON.readTree(request.path("messages").get(1).path("content").asText());
					for (var candidate : input.path("candidates")) {
						check(!candidate.has("callers") && !candidate.has("javaMethod") && candidate.has("method"),
							"Caller or lookup metadata was sent instead of signature-only input.");
					}
				}
				check(artifacts.size() == 2, "Batch logs were not registered.");
				for (var artifact : artifacts) {
					var lines = Files.readAllLines(artifact);
					check(lines.size() == 2 && JSON.readTree(lines.getLast()).path("lookupCount").asInt() == 0,
						"Disabled lookup must leave only batch start/end events and a zero count.");
				}
				try {
					identifier.classify(candidates);
					throw new AssertionError("Expected HTTP 402.");
				} catch (SourceSinkIdentifier.BatchFailure failure) {
					check(failure.batch() == 1 && failure.getCause() instanceof io.github.lazybear8372.zoltraak.RequestException request
						&& request.httpStatus() == 402, "Batch failure diagnostics changed.");
				}
			}
		} finally {
			server.stop(0);
			try (var files = Files.list(directory)) {
				for (var file : files.toList()) Files.delete(file);
			}
			Files.delete(directory);
		}
		System.out.println("IdentifierAgentTest passed (signature-only mode)");
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
