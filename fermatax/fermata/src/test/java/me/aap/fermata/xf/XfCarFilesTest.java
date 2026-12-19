package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Test;

/** The side menu's edge the car's files pages keep clear of. */
public class XfCarFilesTest {

	@After
	public void reset() {
		XfCarFiles.setLeftInset(0);
	}

	@Test
	public void insetIsKeptAndNeverNegative() {
		assertEquals(0, XfCarFiles.leftInset());
		XfCarFiles.setLeftInset(150);
		assertEquals(150, XfCarFiles.leftInset());
		XfCarFiles.setLeftInset(-20);
		assertEquals(0, XfCarFiles.leftInset());
	}
}
