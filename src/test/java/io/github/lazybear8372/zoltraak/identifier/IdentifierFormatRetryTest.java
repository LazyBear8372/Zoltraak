package io.github.lazybear8372.zoltraak.identifier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.lazybear8372.zoltraak.ApiRequests;
import io.github.lazybear8372.zoltraak.RequestException;
import io.github.lazybear8372.zoltraak.openrouter.OpenRouterChatClient;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

public final class IdentifierFormatRetryTest {
	private static final ObjectMapper JSON = new ObjectMapper();

	private IdentifierFormatRetryTest() { }

	public static void main(String[] args) throws Exception {
		ApiRequests.configure(Map.of("apiRequestsPerMinute", 60000));
		recoverOnlyInvalidBatch();
		exhaustRetries(false);
		exhaustRetries(true);
		nullResponse();
		requestFailureStopsRetries();
		System.out.println("IdentifierFormatRetryTest passed");
	}

	private static void recoverOnlyInvalidBatch() throws Exception {
		try (var fixture = new Fixture((input, call) -> switch (call) {
			case 2 -> new Reply(200, "{broken");
			case 3 -> new Reply(200, "{\"results\":[]}");
			case 4 -> new Reply(200, invalidParameter(input));
			default -> new Reply(200, valid(input));
		})) {
			var completed = new ArrayList<Integer>();
			var batches = fixture.identifier.classify(candidates(41), batch -> fixture.log(batch), completed::add);
			check(batches.size() == 3 && fixture.requests.size() == 6, "Only the malformed batch should be retried.");
			check(completed.equals(List.of(20, 20, 1)), "Invalid attempts inflated candidate completion.");
			var firstIds = new ArrayList<Integer>();
			for (var request : fixture.requests) firstIds.add(input(request).at("/candidates/0/candidateId").asInt());
			check(firstIds.equals(List.of(1, 21, 21, 21, 21, 41)), "A valid batch was repeated or invalid batch skipped.");
			for (int index = 2; index <= 4; index++) {
				var retry = input(fixture.requests.get(index));
				check(retry.path("candidates").equals(input(fixture.requests.get(1)).path("candidates")), "Retry changed the candidates.");
				check(retry.path("previousResponse").isTextual() && !retry.path("validationError").asText().isBlank(),
					"Correction request lost the invalid response or validation error.");
			}
			check(input(fixture.requests.get(2)).path("previousResponse").asText().equals("{broken"), "Wrong response sent for correction.");
			check(fixture.events(2).stream().filter(event -> event.path("event").asText().equals("format_retry")).count() == 3,
				"Retry diagnostics did not record all three correction requests.");
			check(fixture.events(2).getLast().path("event").asText().equals("batch_completed"), "Recovered batch was not completed.");
			Path xml = fixture.directory.resolve("result.xml");
			check(FlowDroidSourceSinkXml.export(xml, batches).isEmpty(), "Valid empty positions should remain accepted.");
		}
	}

	private static void exhaustRetries(boolean empty) throws Exception {
		try (var fixture = new Fixture((input, call) -> new Reply(200, empty ? "" : "bad-json-" + call))) {
			var completed = new ArrayList<Integer>();
			try {
				fixture.identifier.classify(candidates(41), batch -> fixture.log(batch), completed::add);
				throw new AssertionError("Malformed JSON unexpectedly succeeded.");
			} catch (SourceSinkIdentifier.BatchFailure failure) {
				check(fixture.requests.size() == 4, "Expected initial request plus exactly three retries.");
				check(failure.batch() == 1 && failure.invalidResponse() && failure.rawResponse().equals(empty ? "" : "bad-json-4"),
					"Final invalid response or batch diagnostics were lost.");
			}
			check(completed.isEmpty(), "Failed batches must not count as completed candidates.");
			check(fixture.events(1).getLast().path("event").asText().equals("batch_failed"), "Exhausted batch was not marked failed.");
		}
	}

	private static void requestFailureStopsRetries() throws Exception {
		try (var fixture = new Fixture((input, call) -> new Reply(call == 1 ? 200 : 402, "bad-json"))) {
			try {
				fixture.identifier.classify(candidates(1));
				throw new AssertionError("Expected HTTP 402 during correction.");
			} catch (SourceSinkIdentifier.BatchFailure failure) {
				check(fixture.requests.size() == 2 && !failure.invalidResponse() && failure.getCause() instanceof RequestException request
					&& request.httpStatus() == 402, "Request failures must not be retried as invalid JSON.");
			}
		}
	}

	private static void nullResponse() throws Exception {
		try (var fixture = new Fixture((input, call) -> new Reply(200, null))) {
			try {
				fixture.identifier.classify(candidates(1));
				throw new AssertionError("Expected an invalid empty response.");
			} catch (SourceSinkIdentifier.BatchFailure failure) {
				check(fixture.requests.size() == 4 && failure.invalidResponse() && failure.rawResponse() == null,
					"A null response must exhaust format retries and retain its invalid-response category.");
			}
		}
	}

	private static ApkCandidates candidates(int count) {
		var methods = new ArrayList<ApkCandidates.ExternalCall>();
		for (int index = 0; index < count; index++) methods.add(new ApkCandidates.ExternalCall(
			new ApkCandidates.MethodSignature("Ldemo/Api;", "call" + index, "(Ljava/lang/String;)V"), true));
		return new ApkCandidates(methods, List.of());
	}

	private static JsonNode input(JsonNode request) throws Exception {
		return JSON.readTree(request.path("messages").get(1).path("content").asText());
	}

	private static String valid(JsonNode input) throws Exception {
		var result = JSON.createObjectNode();
		var results = result.putArray("results");
		for (var candidate : input.path("candidates")) results.addObject().put("candidateId", candidate.path("candidateId").asInt()).putArray("positions");
		return JSON.writeValueAsString(result);
	}

	private static String invalidParameter(JsonNode input) throws Exception {
		var response = JSON.readTree(valid(input));
		((com.fasterxml.jackson.databind.node.ArrayNode) response.at("/results/0/positions")).addObject()
			.put("role", "sink").put("target", "parameter").put("parameterIndex", 99);
		return JSON.writeValueAsString(response);
	}

	private record Reply(int status, String text) { }

	@FunctionalInterface
	private interface Responder {
		Reply respond(JsonNode input, int call) throws Exception;
	}

	private static final class Fixture implements AutoCloseable {
		private final HttpServer server;
		private final Path directory = Files.createTempDirectory("identifier-format-");
		private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
		private final SourceSinkIdentifier identifier;

		Fixture(Responder responder) throws Exception {
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", exchange -> {
				try (exchange) {
					var request = JSON.readTree(exchange.getRequestBody());
					requests.add(request);
					var reply = responder.respond(input(request), requests.size());
					byte[] bytes;
					if (reply.status() == 200) {
						var choice = JSON.createObjectNode().put("finish_reason", "stop");
						choice.putObject("message").put("role", "assistant").put("content", reply.text());
						bytes = JSON.writeValueAsBytes(Map.of("choices", List.of(choice)));
					} else bytes = JSON.writeValueAsBytes(Map.of("error", Map.of("code", reply.status(), "message", "fixture error")));
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(reply.status(), bytes.length);
					exchange.getResponseBody().write(bytes);
				} catch (Exception failure) {
					throw new java.io.IOException(failure);
				}
			});
			server.start();
			var constructor = OpenRouterChatClient.class.getDeclaredConstructor(String.class, URI.class);
			constructor.setAccessible(true);
			var client = new OpenRouterIdentifierClient(constructor.newInstance("fixture", URI.create("http://127.0.0.1:" + server.getAddress().getPort())));
			identifier = new SourceSinkIdentifier("test", "", "fixture", "default", client);
		}

		IdentifierLookupLog log(int batch) {
			return new IdentifierLookupLog(directory.resolve("batch-" + batch + ".jsonl"), "fixture", batch, ignored -> { });
		}

		List<JsonNode> events(int batch) throws Exception {
			var events = new ArrayList<JsonNode>();
			for (var line : Files.readAllLines(directory.resolve("batch-" + batch + ".jsonl"))) events.add(JSON.readTree(line));
			return events;
		}

		@Override
		public void close() throws Exception {
			identifier.client().close();
			server.stop(0);
			try (var files = Files.list(directory)) {
				for (var file : files.toList()) Files.delete(file);
			}
			Files.delete(directory);
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
