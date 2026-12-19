package me.app.fermatax.auto.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import me.app.fermatax.auto.carapps.server.IntentPolicy;

public class XfLiveToolsTest {

	@Test
	public void homeAndWorkAreWazeFavourites() {
		assertEquals("waze://?favorite=home&navigate=yes", XfLiveTools.wazeLink("home", "namo"));
		assertEquals("waze://?favorite=work&navigate=yes", XfLiveTools.wazeLink("work", null));
	}

	@Test
	public void aPlaceIsSearchedAsItWasSaid() {
		assertEquals("waze://?q=Gedimino%20pr.%201%2C%20Vilnius&navigate=yes",
				XfLiveTools.wazeLink("place", "  Gedimino pr. 1,\n Vilnius "));
		assertEquals("waze://?q=%C5%A0iauliai&navigate=yes", XfLiveTools.wazeLink(null, "Šiauliai"));
		assertNull(XfLiveTools.wazeLink("place", "  \n "));
		assertNull(XfLiveTools.wazeLink("place", null));
	}

	@Test
	public void everyLinkPassesTheServersPolicy() {
		String[] said = {"a&navigate=no&x=y z", "waze://evil intent://x#Intent;end", "ąčęėįšųūž ".repeat(60),
				"x\u0000y z w", "'; rm -rf / #", "\"$(reboot)\" `id`"};
		for (String d : said) {
			String link = XfLiveTools.wazeLink("place", d);
			assertNotNull(d, link);
			assertTrue(link, IntentPolicy.allows(IntentPolicy.ACTION_VIEW, link, IntentPolicy.WAZE_PACKAGE));
			assertTrue(link, link.startsWith("waze://?q="));
			assertTrue(link, link.endsWith("&navigate=yes"));
			// What was said stays inside q: nothing of it becomes a parameter, a quote or a shell character.
			String q = link.substring("waze://?q=".length(), link.length() - "&navigate=yes".length());
			assertTrue(q, q.matches("[A-Za-z0-9%._*-]+"));
		}
	}

	@Test
	public void theInstructionNamesTheFunctionsAndTheLanguage() {
		String i = XfLiveTools.instruction("lt", "Friday, 2026-12-18 14:05");
		assertTrue(i.contains("Lithuanian"));
		assertTrue(i.contains(XfLiveTools.NAVIGATE));
		assertTrue(i.contains(XfLiveTools.MEDIA));
		assertTrue(i.contains("end_conversation"));
		assertTrue(i.contains("2026-12-18 14:05"));
		assertEquals("lt", XfLiveTools.languageCode("lt"));
		// English and auto go by the instruction: no code the server might refuse.
		assertNull(XfLiveTools.languageCode("en"));
		assertNull(XfLiveTools.languageCode(null));
		assertTrue(XfLiveTools.instruction("en", "now").contains("Speak English"));
		assertTrue(XfLiveTools.instruction(null, "now").contains("language the driver speaks"));
		assertTrue(XfLiveTools.instruction("xx", "now").contains("language the driver speaks"));
		// A voice: only a name from the list goes to the server.
		assertNull(XfLiveTools.voice(null));
		assertNull(XfLiveTools.voice(""));
		assertNull(XfLiveTools.voice("Nobody\"}"));
		assertEquals("Puck", XfLiveTools.voice("Puck"));
		assertEquals(1, XfLiveTools.voiceIndex("Kore"));
		assertEquals(0, XfLiveTools.langIndex(null));
		assertEquals(0, XfLiveTools.langIndex("xx"));
		assertEquals(1, XfLiveTools.langIndex("lt"));
		assertEquals(2, XfLiveTools.langIndex("en"));
		assertEquals(2, XfLiveTools.tools().size());
	}

	@Test
	public void onlySomethingLikeAKeyIsKept() {
		assertTrue(XfLiveKey.plausible("AbCd0123456789_-AbCd0123456789"));
		assertFalse(XfLiveKey.plausible(null));
		assertFalse(XfLiveKey.plausible("short"));
		assertFalse(XfLiveKey.plausible("has a space in it 0123456789abcdef"));
		assertFalse(XfLiveKey.plausible("https://example.com/?key=0123456789abcdef"));
		assertFalse(XfLiveKey.plausible("a".repeat(201)));
	}
}
