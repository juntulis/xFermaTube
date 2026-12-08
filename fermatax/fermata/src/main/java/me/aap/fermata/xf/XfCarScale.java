package me.aap.fermata.xf;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.activity.MainActivityPrefs;

/**
 * Grotuvo juostos dydis automobilio ekrane.
 * <p>
 * Juosta suderinta Taycan ekranui (944×576 dp). Kitame ekrane ji padidinama ar sumažinama tiek pat,
 * kiek skiriasi ekranas (auto), o naudotojas nustatymuose gali ją dar padidinti ar sumažinti.
 * Dydis keičiamas per tankį: juostos rodiniai gauna resursus su padaugintu dpi, tad vienodai
 * keičiasi visi dp, tekstas ir ikonos, nereikia taisyti kiekvieno matmens atskirai.
 */
public final class XfCarScale {
	private static final float REF_W = 944F;
	private static final float REF_H = 576F;
	/**
	 * Juostos plotis (dp, kai dydis 100 %), kai matomos visos plytelės: Atgal + Skyriai (~162),
	 * CC + Kokybė + Daugiau (~233), ⏮⏪⏯⏩⏭ (5 × 64 – kiek mažiau dar gerai atrodo) ir tarpai.
	 */
	private static final float BAR_W = 720F;

	private XfCarScale() {
	}

	/** Kontekstas juostos rodiniams: automobilyje – su pakeistu tankiu, kitur – tas pats. */
	public static Context wrap(Context ctx) {
		if (!BuildConfig.AUTO) return ctx;
		try {
			MainActivityDelegate a = MainActivityDelegate.get(ctx);
			if (!a.isCarActivity()) return ctx;
			Configuration c = ctx.getResources().getConfiguration();
			int user = a.getPrefs().getIntPref(MainActivityPrefs.XF_CAR_CONTROLS_SIZE);
			float auto = auto(c.screenWidthDp, c.screenHeightDp);
			float s = clamp(auto * user / 100F, 0.6F, 2F);
			// Didesnė juosta nebetelpa į plotį: ⏮⏪⏯⏩⏭ tada tik mažėdavo (plytelės atimdavo vietą)
			if (c.screenWidthDp > 0) s = Math.min(s, Math.max(0.6F, c.screenWidthDp / BAR_W));
			XfLog.i("xfCar", "player bar size: screen " + c.screenWidthDp + "x" + c.screenHeightDp +
					"dp, auto " + Math.round(auto * 100) + "%, user " + user + "%, used " +
					Math.round(s * 100) + "%");
			if (Math.abs(s - 1F) < 0.01F) return ctx;
			Configuration sc = new Configuration(c);
			sc.densityDpi = Math.round(c.densityDpi * s);
			if (c.screenWidthDp > 0) sc.screenWidthDp = Math.round(c.screenWidthDp / s);
			if (c.screenHeightDp > 0) sc.screenHeightDp = Math.round(c.screenHeightDp / s);
			if (c.smallestScreenWidthDp > 0) sc.smallestScreenWidthDp = Math.round(c.smallestScreenWidthDp / s);
			Resources r = ctx.createConfigurationContext(sc).getResources();
			return XfCarContext.withResources(ctx, r);
		} catch (Throwable ex) {
			XfLog.w("xfCar", "player bar size failed: " + ex);
			return ctx;
		}
	}

	/** Kiek kartų ekranas didesnis už Taycan'o (pagal siauresnę kryptį), su ribomis. */
	static float auto(int wDp, int hDp) {
		if ((wDp <= 0) || (hDp <= 0)) return 1F;
		float f = Math.min(wDp / REF_W, hDp / REF_H);
		// Maži skirtumai (sistemos juostos, apvalinimas) – paliekam kaip Taycan'e
		if (Math.abs(f - 1F) < 0.06F) return 1F;
		return clamp(f, 0.75F, 1.5F);
	}

	private static float clamp(float v, float min, float max) {
		return Math.max(min, Math.min(max, v));
	}
}
