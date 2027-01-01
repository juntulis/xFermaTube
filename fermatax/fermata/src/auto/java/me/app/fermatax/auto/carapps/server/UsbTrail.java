package me.app.fermatax.auto.carapps.server;

import androidx.annotation.NonNull;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What Android's own USB and debugging code logged around the moment a car's cable session broke off: why it did is told
 * nowhere else, and in the car there is no computer to read it. Only these tags, and nothing that names a network or a key.
 */
final class UsbTrail {
	static final int MAX_LINES = 60;
	static final int MAX_CHARS = 200;
	private static final String TIME = "MM-dd HH:mm:ss.SSS";
	private static final Pattern PRIVATE = Pattern.compile("(?i)ssid|serial|finger|key|guid|token|password|"
			+ "([0-9a-f]{2}:){5}[0-9a-f]{2}|[0-9a-f]{16}"); // (a hardware address, a hash)

	private UsbTrail() {
	}

	/** Prints the log since that time ({@link System#currentTimeMillis}). */
	@NonNull
	static String[] command(long from) {
		return new String[]{"logcat", "-d", "-v", "time", "-b", "main,system", "-T", time(from), "-s", "UsbDeviceManager:V",
				"UsbDeviceManagerJNI:V", "UsbUserSettingsManager:I", "UsbPortManager:I", "AdbService:V",
				"AdbDebuggingManager:V", "adbd:V", "init:V"};
	}

	/** The last lines of its output up to that time, one per line. */
	@NonNull
	static String pick(@NonNull String out, long to) {
		String until = time(to);
		ArrayDeque<String> lines = new ArrayDeque<>();
		for (String line : out.split("\n")) {
			line = line.trim();
			// (a line without a time: logcat's own "beginning of main")
			if (line.isEmpty() || !Character.isDigit(line.charAt(0)) || (line.compareTo(until) > 0)) continue;
			if (PRIVATE.matcher(line).find()) continue;
			if (lines.size() == MAX_LINES) lines.removeFirst();
			lines.add((line.length() > MAX_CHARS) ? line.substring(0, MAX_CHARS) : line);
		}
		return String.join("\n", lines);
	}

	private static String time(long ms) {
		return new SimpleDateFormat(TIME, Locale.ROOT).format(new Date(ms));
	}
}
