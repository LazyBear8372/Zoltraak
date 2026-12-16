package io.github.lazybear8372.zoltraak.agentcommon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;

public final class AndroidDevicesCommandTest {
	private AndroidDevicesCommandTest() {
	}

	public static void main(String[] args) throws Exception {
		var devices = AndroidDevices.discover();
		check(devices.ids().equals(List.of("device-1")), "Expected one physical device alias.");
		var output = devices.run("device-1", List.of("shell", "input", "text", "hello world"));
		check(output.exitCode() == 0, "Successful command exit code was lost.");
		check(output.output().equals("0:-s\n1:SER123\n2:shell\n3:input\n4:text\n5:hello world\n"),
			"ADB argument boundaries or device selection changed: " + output.output());

		var failure = devices.run("device-1", List.of("failure"));
		check(failure.exitCode() == 7 && failure.output().equals("command failed\n"),
			"Nonzero exit code or stderr was lost.");
		expectFailure(() -> devices.run("missing", List.of("shell", "true")), "deviceId");
		expectFailure(() -> devices.run("device-1", List.of()), "argument");
		expectFailure(() -> devices.run("device-1", List.of("shell", "")), "argument");
		expectFailure(() -> devices.run("device-1", List.of("big")), "too much output");
		expectFailure(() -> devices.run("device-1", List.of("binary")), "UTF-8");
		expectFailure(() -> devices.run("device-1", List.of("binary-valid")), "binary");

		Path events = Path.of("target", "adb-command-test-events");
		Files.deleteIfExists(events);
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = workers.submit(() -> devices.run("device-1", List.of("concurrent")));
			var second = workers.submit(() -> devices.run("device-1", List.of("concurrent")));
			first.get();
			second.get();
		}
		check(Files.readString(events).equals("start\nend\nstart\nend\n"),
			"Commands on the same device overlapped.");
		Files.delete(events);

		expectFailure(() -> devices.run("device-1", List.of("timeout")), "timed out");
		System.out.println("AndroidDevicesCommandTest passed");
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void expectFailure(Operation operation, String message) throws Exception {
		try {
			operation.run();
			throw new AssertionError("Expected failure containing: " + message);
		} catch (IOException | IllegalArgumentException failure) {
			check(failure.getMessage().contains(message), "Wrong failure: " + failure.getMessage());
		}
	}

	@FunctionalInterface
	private interface Operation {
		void run() throws Exception;
	}
}
