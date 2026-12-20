package io.github.lazybear8372.zoltraak.openrouter;

import java.lang.reflect.Proxy;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

public final class ErrorDiagnosticsTest {
	private ErrorDiagnosticsTest() { }

	@SuppressWarnings("unchecked")
	public static void main(String[] args) throws Exception {
		String body = """
			{"error":{"message":"upstream secret-key", "metadata":{"limit_source":"upstream_provider_shared_pool",
			"provider_name":"Example", "retry_after_seconds":10}}}
			""";
		HttpHeaders headers = HttpHeaders.of(Map.of("Retry-After", List.of("10")), (name, value) -> true);
		var response = (HttpResponse<String>) Proxy.newProxyInstance(ErrorDiagnosticsTest.class.getClassLoader(),
			new Class<?>[]{HttpResponse.class}, (proxy, method, arguments) -> switch (method.getName()) {
				case "body" -> body;
				case "headers" -> headers;
				default -> throw new UnsupportedOperationException(method.getName());
			});
		try (var client = new OpenRouterChatClient("secret-key")) {
			var details = client.errorDetails(response);
			if (!"10".equals(details.get("retryAfter"))
				|| !"upstream_provider_shared_pool".equals(details.get("limit_source"))
				|| details.toString().contains("secret-key")) {
				throw new AssertionError("Incorrect or unsafe HTTP diagnostics: " + details);
			}
		}
		testRateLimitRetry();
	}

	private static void testRateLimitRetry() throws Exception {
		io.github.lazybear8372.zoltraak.ApiRequests.configure(Map.of("apiRequestsPerMinute", 60000));
		var count = new java.util.concurrent.atomic.AtomicInteger();
		var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			try (exchange) {
				exchange.getRequestBody().readAllBytes();
				boolean limited = count.incrementAndGet() == 1;
				String responseBody = limited ? "{\"error\":{\"message\":\"limited\"}}"
					: "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"ok\"}}]}";
				byte[] bytes = responseBody.getBytes(java.nio.charset.StandardCharsets.UTF_8);
				if (limited) exchange.getResponseHeaders().set("Retry-After", "0");
				exchange.sendResponseHeaders(limited ? 429 : 200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.start();
		try (var client = new OpenRouterChatClient("test", java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort()))) {
			var choice = client.complete(client.request("model", "default"));
			if (count.get() != 2 || !"ok".equals(choice.path("message").path("content").asText())) {
				throw new AssertionError("OpenRouter 429 was not retried.");
			}
		} finally {
			server.stop(0);
		}
	}
}
