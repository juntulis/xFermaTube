package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class IntentPolicyTest {

	private static final String VIEW = "android.intent.action.VIEW";
	private static final String VOICE = "android.intent.action.VOICE_COMMAND";
	private static final String ASSIST = "android.intent.action.ASSIST";

	@Test
	public void wazeLinksIntoWazeAreAllowed() {
		assertTrue(IntentPolicy.allows(VIEW, "waze://?ll=54.687,25.279&navigate=yes", "com.waze"));
		assertTrue(IntentPolicy.allows(VIEW, "waze://?q=Gedimino%20pr.%201&navigate=yes", "com.waze"));
	}

	@Test
	public void wazeLinksAnywhereElseAreRefused() {
		assertFalse("no package", IntentPolicy.allows(VIEW, "waze://?q=x", null));
		assertFalse("empty package", IntentPolicy.allows(VIEW, "waze://?q=x", ""));
		assertFalse("another package", IntentPolicy.allows(VIEW, "waze://?q=x", "com.evil"));
		assertFalse("a package that only starts the same", IntentPolicy.allows(VIEW, "waze://?q=x", "com.waze.evil"));
	}

	@Test
	public void onlyTheWazeSchemeIsAllowed() {
		assertFalse(IntentPolicy.allows(VIEW, "https://waze.com/ul?q=x", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "WAZE://?q=x", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "intent://x#Intent;scheme=waze;end", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "file:///sdcard/x", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, null, "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "", "com.waze"));
	}

	@Test
	public void spacesAndNewlinesInTheLinkAreRefused() {
		assertFalse(IntentPolicy.allows(VIEW, "waze://?q=a b", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "waze://?q=a\nb", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "waze://?q=a\rb", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "waze://?q=a\tb", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "waze://?q=a\u0000b", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "waze://?q=a b", "com.waze"));
		assertFalse(IntentPolicy.allows(VIEW, "waze://?q=a b", "com.waze"));
	}

	@Test
	public void tooLongLinksAreRefused() {
		StringBuilder b = new StringBuilder("waze://?q=");
		while (b.length() < IntentPolicy.MAX_DATA_LENGTH) b.append('a');
		assertTrue(IntentPolicy.allows(VIEW, b.toString(), "com.waze"));
		b.append('a');
		assertFalse(IntentPolicy.allows(VIEW, b.toString(), "com.waze"));
	}

	@Test
	public void theVoiceAssistantIsAllowedOnlyBare() {
		assertTrue(IntentPolicy.allows(VOICE, null, null));
		assertTrue(IntentPolicy.allows(VOICE, null, ""));
		assertTrue(IntentPolicy.allows(ASSIST, null, null));
		assertTrue(IntentPolicy.allows(ASSIST, null, ""));
		assertFalse(IntentPolicy.allows(VOICE, "waze://?q=x", null));
		assertFalse(IntentPolicy.allows(ASSIST, "", null));
		assertFalse(IntentPolicy.allows(VOICE, null, "com.google.android.googlequicksearchbox"));
		assertFalse(IntentPolicy.allows(ASSIST, null, "com.waze"));
	}

	@Test
	public void everythingElseIsRefused() {
		assertFalse(IntentPolicy.allows(null, null, null));
		assertFalse(IntentPolicy.allows("", null, null));
		assertFalse(IntentPolicy.allows("android.intent.action.MAIN", null, null));
		assertFalse(IntentPolicy.allows("android.intent.action.CALL", "tel:112", null));
		assertFalse(IntentPolicy.allows("android.intent.action.DELETE", "package:com.waze", "com.waze"));
		assertFalse(IntentPolicy.allows("android.intent.action.view", "waze://?q=x", "com.waze"));
		assertFalse(IntentPolicy.allows(" android.intent.action.VIEW", "waze://?q=x", "com.waze"));
	}
}
