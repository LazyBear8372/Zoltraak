package io.github.lazybear8372.zoltraak;

import java.io.IOException;

public final class RequestException extends IOException {
	private final Kind kind;
	private final Integer httpStatus;

	public RequestException(int httpStatus, String message) {
		this(Kind.HTTP_STATUS, message, httpStatus, null);
	}

	public RequestException(Kind kind, String message) {
		this(kind, message, null, null);
	}

	public RequestException(Kind kind, String message, Throwable cause) {
		this(kind, message, null, cause);
	}

	private RequestException(Kind kind, String message, Integer httpStatus, Throwable cause) {
		super(message, cause);
		this.kind = kind;
		this.httpStatus = httpStatus;
	}

	public Kind kind() {
		return kind;
	}

	public Integer httpStatus() {
		return httpStatus;
	}

	public enum Kind {
		HTTP_STATUS, TIMEOUT, CONNECTION_FAILED, INTERRUPTED, INCOMPLETE_RESPONSE, INVALID_API_RESPONSE,
		JADX_MCP_ERROR, INVALID_CONFIGURATION, UNKNOWN
	}
}
