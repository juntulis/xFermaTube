package me.aap.fermata.xf;

/**
 * Automobilio grotuvo juostos eilės (grynoji funkcija, be Android).
 * <p>
 * Plačioje juostoje viskas vienoje eilėje: Atgal [Skyriai] | ⏮ ⏪ ⏯ ⏩ ⏭ | [CC] [Kokybė] Daugiau.
 * Siauroje (pvz. padalytas ekranas) ⏮⏪⏯⏩⏭ nebetelpa tarp plytelių – jie keliami į savo eilę
 * po laiko juosta, o plytelės lieka apačioje. Jei ir plytelės vienoje eilėje netelpa – jos
 * sutraukiamos (mažesnės paraštės ir minimalus plotis), bet ne mažiau nei 48 dp.
 * <p>
 * Viskas pikseliais. Sprendžiama pagal tikrus plotus, ne pagal fiksuotą ribą; histerezė –
 * kad juosta nešokinėtų tarp režimų, kai plotis ties riba.
 */
public final class XfControlRows {
	/** Viena eilė (kaip anksčiau). */
	public static final int ONE_ROW = 0;
	/** ⏮⏪⏯⏩⏭ savo eilėje virš plytelių. */
	public static final int TWO_ROWS = 1;
	/** Dvi eilės, plytelės sutrauktos. */
	public static final int TWO_ROWS_COMPACT = 2;

	private XfControlRows() {
	}

	/**
	 * @param width       juostos plotis
	 * @param tilesW      visų plytelių plotis įprasto dydžio (su paraštėmis)
	 * @param compactW    tas pats sutrauktų plytelių
	 * @param gap         tarpas tarp ⏮⏪⏯⏩⏭ grupės ir plytelių (ir tarp kairių bei dešinių plytelių)
	 * @param minSlot     mažiausias vieno transporto mygtuko plotis vienoje eilėje
	 * @param count       transporto mygtukų skaičius
	 * @param current     dabartinis režimas (histerezei)
	 * @param hysteresis  kiek papildomai vietos reikia grįžti į „laisvesnį“ režimą
	 */
	public static int decide(int width, int tilesW, int compactW, int gap, int minSlot, int count,
			int current, int hysteresis) {
		if (width <= 0) return current;
		int h = Math.max(0, hysteresis);
		int oneRow = tilesW + 2 * gap + count * minSlot;
		if (width >= oneRow + ((current == ONE_ROW) ? 0 : h)) return ONE_ROW;
		int twoRows = tilesW + gap;
		if ((tilesW <= compactW) || (width >= twoRows + ((current == TWO_ROWS_COMPACT) ? h : 0)))
			return TWO_ROWS;
		return TWO_ROWS_COMPACT;
	}
}
