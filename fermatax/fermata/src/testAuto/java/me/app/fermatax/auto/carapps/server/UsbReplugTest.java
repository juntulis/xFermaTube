package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class UsbReplugTest {
	private final List<String> did = new ArrayList<>();
	private String mode = "mtp";
	/** What happens to the phone while the other mode lasts. */
	private Runnable meanwhile = () -> {};
	private boolean refuses;
	/** Waits since the last command. */
	private int looks;

	private final UsbReplug usb = new UsbReplug(cmd -> {
		String c = String.join(" ", cmd).replace("svc usb ", "");
		if (c.equals("getFunctions")) return (mode == null) ? null : mode + "\n";
		did.add(c);
		looks = 0;
		if (refuses) return null;
		if (c.startsWith("setFunctions")) mode = c.substring("setFunctions".length()).trim();
		return "";
	}, ms -> {
		if (looks++ == 0) did.add("sleep");
		meanwhile.run();
	});

	@Test public void aResetOnlyResets() {
		assertEquals("USB reset", usb.run(true));
		assertEquals(List.of("resetUsbGadget"), did);
	}

	@Test public void itComesBackToTheModeItWas() {
		assertEquals("USB mode changed and back (mtp)", usb.run(false));
		assertEquals(List.of("setFunctions midi", "sleep", "setFunctions mtp"), did);
	}

	@Test public void fromChargingItComesBackToCharging() {
		mode = "";
		assertEquals("USB mode changed and back (charging)", usb.run(false));
		assertEquals(List.of("setFunctions midi", "sleep", "setFunctions"), did);
	}

	@Test public void fromMidiItPassesThroughCharging() {
		mode = "midi,adb";
		usb.run(false);
		assertEquals(List.of("setFunctions", "sleep", "setFunctions midi"), did);
	}

	@Test public void aCarThatHasThePhoneIsLeftAlone() {
		mode = "accessory,adb";
		usb.run(false);
		usb.run(true);
		assertTrue(did.isEmpty());
	}

	@Test public void aCarThatTakesItMeanwhileKeepsIt() {
		meanwhile = () -> mode = "accessory";
		assertEquals("USB mode changed, and a car took the phone", usb.run(false));
		assertEquals(List.of("setFunctions midi", "sleep"), did);
		assertEquals("seen at the first look", 1, looks);
	}

	@Test public void aCarThatTakesSomeSecondsIsNotDisturbed() {
		meanwhile = () -> {
			if (looks == UsbReplug.LOOKS) mode = "accessory,adb";
		};
		assertEquals("USB mode changed, and a car took the phone", usb.run(false));
		assertEquals(List.of("setFunctions midi", "sleep"), did);
	}

	@Test public void filesStayClosedOnceTheUserChoseChargingMeanwhile() {
		for (String m : new String[]{"mtp", "ptp"}) {
			did.clear();
			mode = m;
			meanwhile = () -> mode = "";
			assertEquals("USB mode changed, NOT back: something else chose charging meanwhile, left alone", usb.run(false));
			assertEquals(List.of("setFunctions midi", "sleep"), did);
			assertEquals("", mode);
		}
	}

	@Test public void filesStayClosedWhenTheModeIsUnknownMeanwhile() {
		meanwhile = () -> mode = null;
		assertEquals("USB mode changed, NOT back: unknown now, left alone", usb.run(false));
		assertEquals(List.of("setFunctions midi", "sleep"), did);
	}

	@Test public void anotherModeChosenMeanwhileStays() {
		mode = "";
		meanwhile = () -> mode = "mtp,adb";
		assertTrue(usb.run(false).contains("NOT back"));
		assertEquals("mtp,adb", mode);
	}

	@Test public void debuggingIsNoChangeOfTheMode() {
		mode = "mtp,adb";
		meanwhile = () -> mode = "midi,adb";
		assertEquals("USB mode changed and back (mtp)", usb.run(false));
		did.clear();
		mode = "midi,adb";
		meanwhile = () -> mode = "adb";
		assertEquals("USB mode changed and back (midi)", usb.run(false));
		assertEquals(List.of("setFunctions", "sleep", "setFunctions midi"), did);
	}

	@Test public void aSecondOneMeanwhileDoesNothing() {
		List<String> second = new ArrayList<>();
		meanwhile = () -> {
			if (!second.isEmpty()) return;
			second.add(usb.run(false));
			second.add(usb.run(true));
		};
		assertEquals("USB mode changed and back (mtp)", usb.run(false));
		assertEquals(List.of("another one is still running", "another one is still running"), second);
		assertEquals(List.of("setFunctions midi", "sleep", "setFunctions mtp"), did);
		assertEquals("USB reset", usb.run(true));
	}

	@Test public void sharedInternetAndAnUnknownModeAreLeftAlone() {
		for (String m : new String[]{"rndis", "ncm,adb", null}) {
			mode = m;
			usb.run(false);
			usb.run(true);
		}
		assertTrue(did.isEmpty());
	}

	@Test public void aRefusalIsSaid() {
		refuses = true;
		assertEquals("the USB reset failed", usb.run(true));
		assertEquals("the USB mode could not be changed", usb.run(false));
	}
}
