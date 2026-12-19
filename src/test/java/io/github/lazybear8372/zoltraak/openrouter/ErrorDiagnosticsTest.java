package io.github.lazybear8372.zoltraak.openrouter;

import java.lang.reflect.Proxy;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

public final class ErrorDiagnosticsTest {
	private ErrorDiagnosticsTest() { }

	@SuppressWarnings("unchecked")
	public static void main(String[] args) {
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
	}
}
