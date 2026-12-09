package me.aap.fermata.xf;

import static me.aap.fermata.xf.XfControlRows.ONE_ROW;
import static me.aap.fermata.xf.XfControlRows.TWO_ROWS;
import static me.aap.fermata.xf.XfControlRows.TWO_ROWS_COMPACT;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Juostos eilių sprendimas (dp = px, kad būtų paprasčiau skaityti). */
public class XfControlRowsTest {
	// Atgal + Skyriai ~165, CC + Kokybė + Daugiau ~233 (žr. XfCarScale.BAR_W)
	private static final int TILES = 398;
	private static final int COMPACT = 270;
	private static final int GAP = 8;
	private static final int MIN_SLOT = 56;
	private static final int HYST = 24;

	private static int decide(int width, int current) {
		return XfControlRows.decide(width, TILES, COMPACT, GAP, MIN_SLOT, 5, current, HYST);
	}

	@Test
	public void fullScreenStaysOneRow() {
		assertEquals(ONE_ROW, decide(1024, ONE_ROW)); // Taycan 1280 dp / 1,25
		assertEquals(ONE_ROW, decide(720, ONE_ROW));  // mažiausias plotis po XfCarScale
		assertEquals(ONE_ROW, decide(720, TWO_ROWS)); // ir grįžta iš dviejų eilių
	}

	@Test
	public void splitScreenMovesTransportToOwnRow() {
		// 639 px iš 1920 (240 dpi, juosta 125 %) ≈ 341 dp
		assertEquals(TWO_ROWS_COMPACT, decide(341, ONE_ROW));
		assertEquals(TWO_ROWS, decide(500, ONE_ROW));
		// riba: viskas vos telpa / vos netelpa
		int need = TILES + 2 * GAP + 5 * MIN_SLOT;
		assertEquals(ONE_ROW, decide(need, ONE_ROW));
		assertEquals(TWO_ROWS, decide(need - 1, ONE_ROW));
	}

	@Test
	public void hysteresisKeepsModeNearTheEdge() {
		int need = TILES + 2 * GAP + 5 * MIN_SLOT;
		assertEquals(TWO_ROWS, decide(need, TWO_ROWS));
		assertEquals(TWO_ROWS, decide(need + HYST - 1, TWO_ROWS));
		assertEquals(ONE_ROW, decide(need + HYST, TWO_ROWS));

		int two = TILES + GAP;
		assertEquals(TWO_ROWS, decide(two, TWO_ROWS));
		assertEquals(TWO_ROWS_COMPACT, decide(two - 1, TWO_ROWS));
		assertEquals(TWO_ROWS_COMPACT, decide(two + HYST - 1, TWO_ROWS_COMPACT));
		assertEquals(TWO_ROWS, decide(two + HYST, TWO_ROWS_COMPACT));
	}

	@Test
	public void unknownWidthKeepsCurrentMode() {
		assertEquals(TWO_ROWS, decide(0, TWO_ROWS));
		assertEquals(ONE_ROW, decide(0, ONE_ROW));
	}

	@Test
	public void noCompactWhenItWouldNotHelp() {
		assertEquals(TWO_ROWS, XfControlRows.decide(200, TILES, TILES, GAP, MIN_SLOT, 5, ONE_ROW, HYST));
	}
}
