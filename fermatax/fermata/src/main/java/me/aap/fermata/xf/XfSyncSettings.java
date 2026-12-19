package me.aap.fermata.xf;

import android.content.Context;

import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.pref.PreferenceSet;

/**
 * xFermaTube: the YouTube addon's rows for the phone Settings' groups (Sound &amp; picture, YouTube). The addon lives
 * in the web module, which the main module cannot see; it implements this.
 */
public interface XfSyncSettings {
	/** The older flat list: camera test (phone only), ⏱ badge and a page with its place and the sync signal. */
	void xfContributeSyncSettings(Context ctx, PreferenceSet set, MainActivityDelegate a);

	/** Opens the camera sync test (phone only). */
	void xfOpenCamSync(MainActivityDelegate a);

	/** The ⏱ badge switch, its place (YouTube, and Web when there is one) and the sync signal. */
	void xfContributeBadgeSettings(Context ctx, PreferenceSet set);

	/** "Always pick the highest quality" and, only while it is on, the quality limit. */
	void xfContributeQualitySettings(Context ctx, PreferenceSet set);

	/** The Video quality row's summary: the limit, or that YouTube decides. */
	CharSequence xfQualitySummary(Context ctx);

	/** The rest of YouTube's page settings: dark pages, fullscreen, ads, SponsorBlock. */
	void xfContributePageSettings(Context ctx, PreferenceSet set);
}
