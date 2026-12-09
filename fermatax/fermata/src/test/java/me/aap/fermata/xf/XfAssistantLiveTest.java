package me.aap.fermata.xf;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Gemini Live's call-style notification drives the assistant card, not the call card. */
public class XfAssistantLiveTest {
	@Test
	public void geminiLiveNotification() {
		assertTrue(XfCallState.isAssistantLive("com.google.android.googlequicksearchbox",
				"convmode_notification_channel_id"));
		assertTrue(XfCallState.isAssistantLive("com.google.android.apps.bard", "convmode_notification_channel_id"));
		assertTrue(XfCallState.isAssistantLive("com.google.android.googlequicksearchbox", null));
		assertTrue(XfCallState.isAssistantLive("com.google.android.googlequicksearchbox", "gemini_live"));
	}

	@Test
	public void phoneCallsStayCalls() {
		assertFalse(XfCallState.isAssistantLive("com.google.android.dialer", "convmode_notification_channel_id"));
		assertFalse(XfCallState.isAssistantLive("com.samsung.android.incallui", "incall_notification"));
		assertFalse(XfCallState.isAssistantLive(null, null));
		assertFalse(XfCallState.isAssistantLive("com.google.android.googlequicksearchbox", "incoming_call_channel"));
	}

	@Test
	public void endTitles() {
		assertTrue(XfCallState.isEndTitle("End"));
		assertTrue(XfCallState.isEndTitle(" stop "));
		assertTrue(XfCallState.isEndTitle("End Live"));
		assertTrue(XfCallState.isEndTitle("Baigti"));
		assertFalse(XfCallState.isEndTitle("Hold"));
		assertFalse(XfCallState.isEndTitle("Endless"));
		assertFalse(XfCallState.isEndTitle(null));
	}
}
