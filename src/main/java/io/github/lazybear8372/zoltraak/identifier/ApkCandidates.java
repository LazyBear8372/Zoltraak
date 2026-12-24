package io.github.lazybear8372.zoltraak.identifier;

import java.util.List;

public record ApkCandidates(List<ExternalCall> externalCalls, List<Callback> callbacks) {
	public record MethodSignature(String owner, String name, String descriptor) {
		@Override
		public String toString() {
			return owner + "->" + name + descriptor;
		}
	}

	public record ExternalCall(MethodSignature method, boolean declarationResolved, List<MethodSignature> callers) {
		public ExternalCall {
			callers = List.copyOf(callers);
		}

		public ExternalCall(MethodSignature method, boolean declarationResolved) {
			this(method, declarationResolved, List.of());
		}
	}

	public record Callback(MethodSignature implementation, List<MethodSignature> externalDeclarations) {
	}
}
