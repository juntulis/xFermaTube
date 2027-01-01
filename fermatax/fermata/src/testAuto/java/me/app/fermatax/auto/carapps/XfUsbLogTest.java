package me.app.fermatax.auto.carapps;

import static org.junit.Assert.assertEquals;

import android.content.Intent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class XfUsbLogTest {

	private static Intent usb(String... on) {
		Intent i = new Intent(XfUsbLog.USB_STATE);
		for (String e : on) i.putExtra(e, true);
		return i;
	}

	@Test public void saysWhatThePhoneIsToTheOtherEnd() {
		assertEquals("no cable", XfUsbLog.describe(usb()));
		assertEquals("functions without a connection say nothing", "no cable", XfUsbLog.describe(usb("adb", "mtp")));
		assertEquals("cable: connecting, accessory", XfUsbLog.describe(usb("connected", "accessory")));
		assertEquals("a car in projection with USB debugging on", "cable: connected, accessory, adb",
				XfUsbLog.describe(usb("connected", "configured", "accessory", "adb")));
		assertEquals("a computer", "cable: connected, adb, mtp",
				XfUsbLog.describe(usb("connected", "configured", "mtp", "adb")));
		assertEquals("cable: a device on the phone", XfUsbLog.describe(usb("host_connected")));
	}

	@Test public void upTimeReadsShort() {
		assertEquals("0 min", XfUsbLog.upTime(59_000));
		assertEquals("59 min", XfUsbLog.upTime(59 * 60_000L));
		assertEquals("49 h 5 min", XfUsbLog.upTime((49 * 60 + 5) * 60_000L));
	}
}
