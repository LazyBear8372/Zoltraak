package io.github.lazybear8372.zoltraak.verifier;

import com.anthropic.errors.AnthropicServiceException;
import com.google.genai.errors.ApiException;
import com.openai.errors.OpenAIServiceException;
import io.github.lazybear8372.zoltraak.RequestException;
import io.github.lazybear8372.zoltraak.RequestException.Kind;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport.Failure;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport.FailureType;
import java.io.InterruptedIOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;

final class RequestFailureDiagnostics {
	private RequestFailureDiagnostics() {
	}

	static Failure describe(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			Failure diagnostic = switch (cause) {
				case RequestException request -> requestFailure(request.kind(), request.getMessage(), request.httpStatus());
				case OpenAIServiceException openAi -> httpFailure(openAi.statusCode());
				case AnthropicServiceException claude -> httpFailure(claude.statusCode());
				case ApiException gemini -> httpFailure(gemini.code());
				case HttpTimeoutException _, SocketTimeoutException _, TimeoutException _ -> timeout();
				case InterruptedIOException io when "timeout".equalsIgnoreCase(io.getMessage()) -> timeout();
				case InterruptedException _ -> requestFailure(Kind.INTERRUPTED, "Verifier request was interrupted.", null);
				case UnknownHostException _ -> requestFailure(Kind.CONNECTION_FAILED, "Could not resolve the API host.", null);
				case SSLException _ -> requestFailure(Kind.CONNECTION_FAILED, "The TLS connection failed.", null);
				case SocketException _ -> requestFailure(Kind.CONNECTION_FAILED, "The network connection failed.", null);
				default -> null;
			};
			if (diagnostic != null) {
				return diagnostic;
			}
		}
		if (failure instanceof IllegalArgumentException) {
			return requestFailure(Kind.INVALID_CONFIGURATION, "The verifier configuration or request arguments are invalid.", null);
		}
		return requestFailure(Kind.UNKNOWN, "Verifier request failed (" + failure.getClass().getSimpleName() + ").", null);
	}

	private static Failure httpFailure(int status) {
		if (status < 100 || status > 599) {
			return requestFailure(Kind.INVALID_API_RESPONSE, "The model API reported an error without an HTTP status.", null);
		}
		return requestFailure(Kind.HTTP_STATUS, "Model API returned HTTP " + status + ".", status);
	}

	private static Failure timeout() {
		return requestFailure(Kind.TIMEOUT, "Verifier request timed out.", null);
	}

	private static Failure requestFailure(Kind kind, String message, Integer httpStatus) {
		return new Failure(FailureType.REQUEST_FAILED, message, null, null, kind, httpStatus);
	}
}
