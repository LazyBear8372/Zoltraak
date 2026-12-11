package io.github.lazybear8372.zoltraak.identifier;

import java.util.List;

public record ApkCandidates(List<MethodSignature> externalCalls, List<Callback> callbacks) {
	public record MethodSignature(String owner, String name, String descriptor) {
		@Override
		public String toString() {
			return owner + "->" + name + descriptor;
		}
	}

	public record Callback(MethodSignature implementation, List<MethodSignature> externalDeclarations) {
	}
}
