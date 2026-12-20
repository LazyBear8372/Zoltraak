package io.github.lazybear8372.zoltraak.agentcommon;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.openai.responses.okhttp.OpenAIResponsesOkHttpClient;
import com.sun.net.httpserver.HttpServer;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Claude;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Gemini;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.OpenAi;
import io.github.lazybear8372.zoltraak.openrouter.OpenRouterChatClient;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewTools.Tool;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;

public final class ReviewWebSearchTest {
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final ReviewPrompt PROMPT = new ReviewPrompt("Review Android API behavior.", List.of("Review this call."));
	private static final ReviewTools TOOLS = new ReviewTools(new ReviewTools.Lookup() {
		@Override
		public List<Tool> definitions() {
			return List.of(new Tool("get_java_method", "Read a method.", Map.of("type", "object")));
		}

		@Override
		public ReviewTools.Result lookup(String name, JsonNode arguments) {
			check("get_java_method".equals(name), "A server tool was dispatched to the local broker.");
			return new ReviewTools.Result("method body", false);
		}
	}, AndroidDevices.disabled());

	private ReviewWebSearchTest() {
	}

	public static void main(String[] args) throws Exception {
		io.github.lazybear8372.zoltraak.ApiRequests.configure(java.util.Map.of("apiRequestsPerMinute", 60000));
		testOpenRouter("auditor", Set.of("decision", "summary", "concerns"),
			"{\"decision\":\"APPROVE\",\"summary\":\"review\",\"concerns\":[]}");
		testOpenRouter("verifier", Set.of("verdict", "summary", "evidence", "limitations"),
			"{\"verdict\":\"SUPPORTED\",\"summary\":\"review\",\"evidence\":[],\"limitations\":[]}");
		testOpenAi();
		testClaude();
		testGemini("gemini-3.8-flash", true);
		testGemini("gemini-2.5-flash", false);
		System.out.println("ReviewWebSearchTest passed");
	}

	private static void testOpenRouter(String role, Set<String> requiredFields, String review) throws Exception {
		try (var fixture = new Fixture("""
			{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[
				{"type":"function","id":"call_1","function":{"name":"get_java_method","arguments":"{}"}}]}}]}
			""", """
			{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":%s}}]}
			""".formatted(JSON.writeValueAsString(review)))) {
			var constructor = OpenRouterChatClient.class.getDeclaredConstructor(String.class, URI.class);
			constructor.setAccessible(true);
			try (var client = constructor.newInstance("fixture", URI.create(fixture.url()))) {
				check(review.equals(ReviewProviders.openRouter(PROMPT, TOOLS, client, role, "qwen/qwen4-max", "default",
					new ReviewProviders.History())), "OpenRouter review failed.");
			}
			for (var request : fixture.requests(2)) {
				check(contains(request.path("tools"), "type", "openrouter:web_search"), "OpenRouter search is missing.");
				check(request.path("tools").toString().contains("get_java_method"), "OpenRouter lost the JADX tool.");
				check(request.path("provider").path("require_parameters").asBoolean(), "OpenRouter may ignore the schema.");
				var format = request.path("response_format");
				check("json_schema".equals(format.path("type").asText()), "OpenRouter did not request structured output.");
				var declaration = format.path("json_schema");
				check((role + "_review").equals(declaration.path("name").asText()) && declaration.path("strict").asBoolean(),
					"Wrong or non-strict OpenRouter schema for " + role);
				var schema = declaration.path("schema");
				var required = new HashSet<String>();
				schema.path("required").forEach(field -> required.add(field.asText()));
				check(requiredFields.equals(required) && !schema.path("additionalProperties").asBoolean(true),
					"Wrong OpenRouter response fields for " + role);
			}
		}
	}

	private static void testOpenAi() throws Exception {
		try (var fixture = new Fixture("""
			{"status":"completed","output":[
				{"type":"web_search_call","id":"ws_1","status":"completed","action":{"type":"search","query":"Android API"}},
				{"type":"function_call","id":"fc_1","call_id":"call_1","name":"get_java_method","arguments":"{}"}]}
			""", """
			{"status":"completed","output":[{"type":"message","id":"msg_1","role":"assistant","status":"completed",
				"content":[{"type":"output_text","text":"review","annotations":[]}]}]}
			""");
				var client = new OpenAi(OpenAIResponsesOkHttpClient.builder().baseUrl(fixture.url()).apiKey("fixture").build())) {
			check("review".equals(ReviewProviders.openAi(PROMPT, TOOLS, client, "gpt-6.1-terra", "default",
				new ReviewProviders.History())), "OpenAI review failed.");
			var requests = fixture.requests(2);
			check(contains(requests.getFirst().path("tools"), "type", "web_search"), "OpenAI search is missing.");
			check(contains(requests.getFirst().path("tools"), "name", "get_java_method"), "OpenAI lost the JADX tool.");
			var input = requests.getLast().path("input");
			check(contains(input, "type", "web_search_call"), "OpenAI lost the search call on continuation.");
			check(contains(input, "type", "function_call_output"), "OpenAI lost the JADX result on continuation.");
		}
	}

	private static void testClaude() throws Exception {
		try (var fixture = new Fixture("""
			{"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-5-5",
				"stop_reason":"pause_turn","usage":{"input_tokens":1,"output_tokens":1},"content":[
				{"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{"query":"Android API"}}]}
			""", """
			{"id":"msg_2","type":"message","role":"assistant","model":"claude-sonnet-5-5",
				"stop_reason":"tool_use","usage":{"input_tokens":1,"output_tokens":1},"content":[
				{"type":"tool_use","id":"toolu_1","name":"get_java_method","input":{}}]}
			""", """
			{"id":"msg_3","type":"message","role":"assistant","model":"claude-sonnet-5-5",
				"stop_reason":"end_turn","usage":{"input_tokens":1,"output_tokens":1},"content":[
				{"type":"text","text":"review"}]}
			""");
				var client = new Claude(AnthropicOkHttpClient.builder().baseUrl(fixture.url()).apiKey("fixture").build())) {
			check("review".equals(ReviewProviders.claude(PROMPT, TOOLS, client, "claude-sonnet-5-5", "default",
				new ReviewProviders.History())), "Claude review failed.");
			var requests = fixture.requests(3);
			check(contains(requests.getFirst().path("tools"), "type", "web_search_20250305"), "Claude search is missing.");
			check(contains(requests.getFirst().path("tools"), "name", "get_java_method"), "Claude lost the JADX tool.");
			var resumed = requests.get(1).path("messages");
			check(contains(resumed.get(resumed.size() - 1).path("content"), "id", "srvtoolu_1"),
				"Claude lost the paused search turn.");
			var completed = requests.getLast().path("messages");
			check(contains(completed.get(completed.size() - 1).path("content"), "tool_use_id", "toolu_1"),
				"Claude lost the JADX result on continuation.");
		}
	}

	private static void testGemini(String model, boolean searchExpected) throws Exception {
		String search = searchExpected ? """
			{"toolCall":{"id":"search_1","toolType":"GOOGLE_SEARCH_WEB","args":{"query":"Android API"}}},
			{"toolResponse":{"id":"search_1","toolType":"GOOGLE_SEARCH_WEB","response":{}}},
			""" : "";
		try (var fixture = new Fixture("""
			{"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[
				%s{"functionCall":{"name":"get_java_method","args":{}}}]}}]}
			""".formatted(search), """
			{"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[{"text":"review"}]}}]}
			""");
				var client = new Gemini(Client.builder().enterprise(false).apiKey("fixture")
					.httpOptions(HttpOptions.builder().baseUrl(fixture.url()).build()).build())) {
			check("review".equals(ReviewProviders.gemini(PROMPT, TOOLS, client, model, "default",
				new ReviewProviders.History())), "Gemini review failed.");
			var requests = fixture.requests(2);
			for (var request : requests) {
				check(request.path("tools").toString().contains("get_java_method"), "Gemini lost the JADX tool.");
				check(request.path("tools").toString().contains("googleSearch") == searchExpected,
					"Gemini search availability is wrong for " + model);
				check(request.path("toolConfig").path("includeServerSideToolInvocations").asBoolean() == searchExpected,
					"Gemini mixed tool settings are wrong for " + model);
			}
			check(requests.getLast().path("contents").toString().contains("method body"),
				"Gemini lost the JADX result on continuation.");
			check(requests.getLast().path("contents").toString().contains("search_1") == searchExpected,
				"Gemini search history is wrong for " + model);
		}
	}

	private static boolean contains(JsonNode array, String key, String value) {
		for (var element : array) {
			if (value.equals(element.path(key).asText())) {
				return true;
			}
		}
		return false;
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static final class Fixture implements AutoCloseable {
		private final HttpServer server;
		private final LinkedBlockingQueue<JsonNode> requests = new LinkedBlockingQueue<>();

		Fixture(String... responses) throws Exception {
			var replies = new LinkedBlockingQueue<>(List.of(responses));
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", exchange -> {
				try (exchange) {
					requests.add(JSON.readTree(exchange.getRequestBody()));
					String reply = replies.poll();
					if (reply == null) {
						exchange.sendResponseHeaders(400, -1);
						return;
					}
					byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(200, bytes.length);
					exchange.getResponseBody().write(bytes);
				}
			});
			server.start();
		}

		String url() {
			return "http://127.0.0.1:" + server.getAddress().getPort();
		}

		List<JsonNode> requests(int expected) {
			var result = new ArrayList<JsonNode>();
			requests.drainTo(result);
			check(result.size() == expected, "Expected " + expected + " API requests, received " + result.size());
			return result;
		}

		@Override
		public void close() {
			server.stop(0);
		}
	}
}
