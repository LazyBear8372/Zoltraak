package io.github.lazybear8372.zoltraak.agentcommon;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public final class AndroidDevices {
	private static final AndroidDevices DISABLED = new AndroidDevices(List.of());
	private static final Pattern SERIAL = Pattern.compile("[A-Za-z0-9_.:%\\[\\]-]{1,255}");
	private static final Pattern INSTALL_ERROR = Pattern.compile("\\bINSTALL_[A-Z0-9_]+\\b");
	private static final int MAX_ADB_OUTPUT_BYTES = 32 * 1024;
	private static final String READ_ENVIRONMENT = """
		getprop ro.boot.qemu
		getprop ro.kernel.qemu
		getprop ro.build.version.release
		getprop ro.build.version.sdk
		getprop ro.product.cpu.abilist
		getprop ro.product.cpu.abi
		""";

	private final List<Device> devices;
	private final Map<String, DeviceStatus> statuses = new LinkedHashMap<>();
	private Consumer<List<DeviceStatus>> observer;

	private AndroidDevices(List<Device> devices) {
		this.devices = List.copyOf(devices);
		for (Device device : devices) {
			statuses.put(device.id(), new DeviceStatus(device.id(), Connection.CONNECTED, Activity.IDLE, null));
		}
	}

	public static AndroidDevices disabled() {
		return DISABLED;
	}

	public static AndroidDevices discover() throws IOException {
		var devices = new ArrayList<Device>();
		IOException lastFailure = null;
		for (var entry : deviceConnections(runAdb("devices")).entrySet()) {
			if (entry.getValue() != Connection.CONNECTED) {
				continue;
			}
			String id = "device-" + (devices.size() + 1);
			var device = new Device(id, entry.getKey());
			try {
				device.queryEnvironment();
				devices.add(device);
			} catch (IOException failure) {
				if (Thread.currentThread().isInterrupted()) {
					throw failure;
				}
				lastFailure = failure;
			}
		}
		if (devices.isEmpty()) {
			throw new IOException("No physical Android device is ready. Connect a device and authorize USB debugging.", lastFailure);
		}
		return new AndroidDevices(devices);
	}

	public Monitor monitor(Consumer<List<DeviceStatus>> listener) {
		if (!enabled()) {
			return () -> { };
		}
		synchronized (this) {
			observer = listener;
			publishStatuses();
		}
		var poller = Thread.startVirtualThread(this::pollConnections);
		return () -> {
			synchronized (this) {
				observer = null;
			}
			poller.interrupt();
		};
	}

	private void pollConnections() {
		while (!Thread.currentThread().isInterrupted()) {
			try {
				TimeUnit.SECONDS.sleep(2);
			} catch (InterruptedException stopped) {
				Thread.currentThread().interrupt();
				return;
			}
			try {
				updateConnections(deviceConnections(runAdb("devices")), Connection.DISCONNECTED);
			} catch (IOException unavailable) {
				if (!Thread.currentThread().isInterrupted()) {
					updateConnections(Map.of(), Connection.UNKNOWN);
				}
			}
		}
	}

	private synchronized void updateConnections(Map<String, Connection> connections, Connection absent) {
		boolean changed = false;
		for (Device device : devices) {
			var previous = statuses.get(device.id());
			var connection = connections.getOrDefault(device.serial(), absent);
			if (connection != previous.connection()) {
				statuses.put(device.id(), new DeviceStatus(device.id(), connection, previous.activity(), previous.agentId()));
				changed = true;
			}
		}
		if (changed) {
			publishStatuses();
		}
	}

	private synchronized void updateActivity(String id, Activity activity, String agentId) {
		var previous = statuses.get(id);
		statuses.put(id, new DeviceStatus(id, previous.connection(), activity, agentId));
		publishStatuses();
	}

	private void publishStatuses() {
		if (observer != null) {
			observer.accept(List.copyOf(statuses.values()));
		}
	}

	public void install(Path apk) throws IOException {
		var failures = new ArrayList<String>();
		for (Device device : devices) {
			try {
				boolean installed = withTicket(device, Activity.INSTALLING, null, () -> device.installForCurrentUser(apk));
				System.out.printf("%s on %s: %s%n", apk.getFileName(), device.id(),
					installed ? "Installed" : "Already installed (version unverified)");
			} catch (IOException failure) {
				if (Thread.currentThread().isInterrupted()) {
					throw failure;
				}
				failures.add(failure.getMessage());
			}
		}
		if (!failures.isEmpty()) {
			throw new IOException(String.join(System.lineSeparator(), failures));
		}
	}

	public boolean enabled() {
		return !devices.isEmpty();
	}

	List<String> ids() {
		return devices.stream().map(Device::id).toList();
	}

	Environment readEnvironment(String id, String agentId) throws IOException {
		var device = devices.stream().filter(entry -> entry.id().equals(id)).findFirst()
			.orElseThrow(() -> new IllegalArgumentException("Supply an available Android deviceId."));
		return withTicket(device, Activity.IN_USE, agentId, device::queryEnvironment);
	}

	CommandResult run(String id, List<String> arguments) throws IOException {
		return run(id, arguments, null);
	}

	CommandResult run(String id, List<String> arguments, String agentId) throws IOException {
		var device = devices.stream().filter(entry -> entry.id().equals(id)).findFirst()
			.orElseThrow(() -> new IllegalArgumentException("Supply an available Android deviceId."));
		if (arguments == null || arguments.isEmpty()
			|| arguments.stream().anyMatch(argument -> argument == null || argument.isEmpty())) {
			throw new IllegalArgumentException("Supply non-empty ADB arguments.");
		}
		return withTicket(device, Activity.IN_USE, agentId, () -> device.run(arguments));
	}

	private static Map<String, Connection> deviceConnections(String output) {
		var connections = new TreeMap<String, Connection>();
		for (String line : output.lines().toList()) {
			String[] fields = line.strip().split("\\s+", 3);
			if (fields.length < 2 || !physicalSerialCandidate(fields[0])) {
				continue;
			}
			var connection = switch (fields[1]) {
				case "device" -> fields.length == 2 ? Connection.CONNECTED : Connection.UNKNOWN;
				case "offline" -> Connection.OFFLINE;
				case "unauthorized" -> Connection.UNAUTHORIZED;
				default -> Connection.UNKNOWN;
			};
			connections.put(fields[0], connection);
		}
		return connections;
	}

	private static boolean physicalSerialCandidate(String serial) {
		return SERIAL.matcher(serial).matches() && !serial.startsWith("emulator-");
	}

	private static String runAdb(String... arguments) throws IOException {
		var result = executeAdb(10, false, arguments);
		if (result.exitCode() != 0) {
			throw new IOException("ADB could not complete the read. Check device connection and authorization.");
		}
		return result.output();
	}

	private static AdbResult executeAdb(int timeoutSeconds, boolean captureErrors, String... arguments) throws IOException {
		var command = new ArrayList<String>();
		command.add("adb");
		command.addAll(List.of(arguments));
		var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
		builder.redirectErrorStream(captureErrors);
		Process process;
		try {
			process = builder.start();
		} catch (IOException failure) {
			throw new IOException("Could not start adb. Add Android SDK Platform-Tools to PATH.", failure);
		}
		var capture = new FutureTask<>(() -> {
			try (var stream = process.getInputStream()) {
				return stream.readNBytes(MAX_ADB_OUTPUT_BYTES + 1);
			}
		});
		Thread.startVirtualThread(capture);
		try {
			process.getOutputStream().close();
			if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
				throw new IOException("ADB timed out.");
			}
			byte[] data = capture.get(1, TimeUnit.SECONDS);
			if (data.length > MAX_ADB_OUTPUT_BYTES) {
				throw new IOException("ADB returned too much output.");
			}
			try {
				String output = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
				if (output.codePoints().anyMatch(value -> Character.isISOControl(value)
					&& value != '\n' && value != '\r' && value != '\t')) {
					throw new IOException("ADB returned binary or control-character output.");
				}
				return new AdbResult(process.exitValue(), output);
			} catch (CharacterCodingException failure) {
				throw new IOException("ADB output is not valid UTF-8.", failure);
			}
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IOException("ADB command interrupted.", failure);
		} catch (ExecutionException | TimeoutException failure) {
			throw new IOException("Could not read ADB output.", failure);
		} finally {
			process.destroyForcibly().onExit().join();
			capture.cancel(true);
		}
	}

	private record AdbResult(int exitCode, String output) {
	}

	record CommandResult(int exitCode, String output) {
	}

	public enum Connection {
		CONNECTED, OFFLINE, UNAUTHORIZED, DISCONNECTED, UNKNOWN
	}

	public enum Activity {
		IDLE, INSTALLING, IN_USE
	}

	public record DeviceStatus(String id, Connection connection, Activity activity, String agentId) {
	}

	@FunctionalInterface
	public interface Monitor extends AutoCloseable {
		@Override
		void close();
	}

	private <T> T withTicket(Device device, Activity activity, String agentId, DeviceOperation<T> operation) throws IOException {
		try {
			device.ticket().acquire();
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while waiting for " + device.id() + ".", failure);
		}
		try {
			updateActivity(device.id(), activity, agentId);
			return operation.run();
		} finally {
			try {
				updateActivity(device.id(), Activity.IDLE, null);
			} finally {
				device.ticket().release();
			}
		}
	}

	private record Device(String id, String serial, Semaphore ticket) {
		private Device(String id, String serial) {
			this(id, serial, new Semaphore(1, true));
		}

		private CommandResult run(List<String> arguments) throws IOException {
			var command = new ArrayList<String>(arguments.size() + 2);
			command.add("-s");
			command.add(serial);
			command.addAll(arguments);
			var result = executeAdb(60, true, command.toArray(String[]::new));
			return new CommandResult(result.exitCode(), result.output());
		}

		private boolean installForCurrentUser(Path apk) throws IOException {
			String failureMessage = "APK installation failed for " + apk.getFileName() + " on " + id;
			AdbResult result;
			try {
				result = executeAdb(120, true, "-s", serial, "install", "-R", "--user", "current", apk.toAbsolutePath().toString());
			} catch (IOException failure) {
				throw new IOException(failureMessage + ". " + failure.getMessage(), failure);
			}
			if (result.exitCode() == 0 && result.output().lines().map(String::strip).anyMatch("Success"::equals)) {
				return true;
			}
			var error = INSTALL_ERROR.matcher(result.output());
			String reason = error.find() ? error.group() : "check ADB connection and device installation permissions";
			if (reason.equals("INSTALL_FAILED_ALREADY_EXISTS")) {
				return false;
			}
			throw new IOException(failureMessage + " (" + reason + ").");
		}

		private Environment queryEnvironment() throws IOException {
			String[] fields = runAdb("-s", serial, "shell", "-n", "-T", READ_ENVIRONMENT).split("\\R", -1);
			if (fields.length < 6) {
				throw new IOException("Android environment information is unavailable for " + id + ".");
			}
			if (fields[0].equals("1") || fields[1].equals("1")) {
				throw new IOException(id + " is an emulator. Use a physical Android device.");
			}
			String version = fields[2];
			String sdk = fields[3];
			String abis = fields[4].isEmpty() ? fields[5] : fields[4];
			if (!version.matches("[A-Za-z0-9._-]{1,40}") || !sdk.matches("[1-9][0-9]{0,8}")
				|| abis.length() > 128 || !abis.matches("[A-Za-z0-9_-]+(,[A-Za-z0-9_-]+)*")) {
				throw new IOException("Android environment information is invalid for " + id + ".");
			}
			return new Environment(id, version, Integer.parseInt(sdk), List.of(abis.split(",")));
		}

	}

	@FunctionalInterface
	private interface DeviceOperation<T> {
		T run() throws IOException;
	}

	record Environment(String deviceId, String androidVersion, int apiLevel, List<String> supportedAbis) {
	}
}
