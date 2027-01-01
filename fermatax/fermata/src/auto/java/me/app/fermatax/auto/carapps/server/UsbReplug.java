package me.app.fermatax.auto.carapps.server;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;

/**
 * Takes the phone off the USB cable it is on and brings it back, with the shell's own {@code svc usb}: the USB mode
 * changes, and changes back when no car took the phone meanwhile (Android itself leaves the mode when a car did). Reset:
 * the USB controller is reset, the mode stays; it does nothing on some phones. Never while the phone shares its internet
 * over the cable, nor once a car has it.
 */
final class UsbReplug {
	/** The mode passed through: never one that would open the phone's files to the other end. */
	private static final String PASSING = "midi";
	/**
	 * The other mode lasts this many looks: changed back at once, the phone would vanish a second time just when the car
	 * starts to talk to it. The Taycan took it 1 s after the change once, 6 s after it once (2026-12-22).
	 */
	static final int LOOKS = 5;
	static final long LOOK_MS = 800;

	interface Shell {
		/** The command's output, null if it failed. */
		@Nullable
		String run(String... cmd);
	}

	private final Shell shell;
	private final LongConsumer sleep;
	private final AtomicBoolean running = new AtomicBoolean();

	UsbReplug(@NonNull Shell shell, @NonNull LongConsumer sleep) {
		this.shell = shell;
		this.sleep = sleep;
	}

	/** What was done, for the log. One at a time: another one meanwhile does nothing and does not wait. */
	@NonNull
	String run(boolean reset) {
		if (!running.compareAndSet(false, true)) return "another one is still running";
		try {
			return replug(reset);
		} finally {
			running.set(false);
		}
	}

	private String replug(boolean reset) {
		String before = mode();
		if (before == null) return "the USB mode is unknown, left alone";
		if (has(before, "accessory")) return "a car has the phone already, left alone";
		if (has(before, "rndis") || has(before, "ncm")) return "the phone shares its internet over the cable, left alone";
		if (reset) return (shell.run("svc", "usb", "resetUsbGadget") == null) ? "the USB reset failed" : "USB reset";

		String back = has(before, "mtp") ? "mtp" : has(before, "ptp") ? "ptp" : has(before, "midi") ? "midi" : "";
		String passing = back.equals(PASSING) ? "" : PASSING;
		if (!set(passing)) return "the USB mode could not be changed";
		// Only the mode set above is taken back. The car or the user may have chosen another one in that very moment, and
		// file access must not open on a guess: left as it is, the passing mode does no harm until the next plug-in.
		for (int i = 0; i < LOOKS; i++) {
			sleep.accept(LOOK_MS);
			String now = mode();
			if (now == null) return "USB mode changed, NOT back: unknown now, left alone";
			if (has(now, "accessory")) return "USB mode changed, and a car took the phone";
			if (!functions(now).equals(functions(passing))) {
				return "USB mode changed, NOT back: something else chose " + name(now) + " meanwhile, left alone";
			}
		}
		return "USB mode changed and " + (set(back) ? "back" : "NOT back") + " (" + name(back) + ")";
	}

	private static String name(String mode) {
		return mode.isEmpty() ? "charging" : mode;
	}

	private boolean set(String mode) {
		return (mode.isEmpty() ? shell.run("svc", "usb", "setFunctions") : shell.run("svc", "usb", "setFunctions", mode)) != null;
	}

	/** "mtp", "mtp,adb", "" (charging); null when it can't be told. */
	@Nullable
	private String mode() {
		String out = shell.run("svc", "usb", "getFunctions");
		return (out == null) ? null : out.trim().toLowerCase(Locale.ROOT);
	}

	private static boolean has(String mode, String function) {
		return functions(mode).contains(function);
	}

	/** Without adb: debugging is a setting of its own, on in any mode. */
	private static Set<String> functions(String mode) {
		Set<String> all = new HashSet<>(Arrays.asList(mode.split("[^a-z0-9_]+")));
		all.remove("");
		all.remove("adb");
		return all;
	}
}
