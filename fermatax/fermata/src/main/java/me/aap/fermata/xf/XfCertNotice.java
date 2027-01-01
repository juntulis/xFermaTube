package me.aap.fermata.xf;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.activity.MainActivityListener;
import me.aap.utils.app.App;

/**
 * The phone app's notice at the top of the screen: the imported phone certificate (XfCarCert) ends within
 * {@link #SOON_MS} or has ended, so the car may refuse the phone. Looked at each time the app is opened; a tap
 * opens Settings at the certificate, ✕ hides it until the next day. Only on the phone and only while Projection
 * is the car connection: never on the car screen, and no Android notification (the owner, 2026-12-21).
 */
public final class XfCertNotice implements MainActivityListener {
	static final long SOON_MS = 14 * 24 * 3600_000L;
	/** How long ✕ keeps it away. */
	static final long CLOSED_MS = 20 * 3600_000L;
	private static final String PREFS = "xf_cert_notice", CLOSED_AT = "closedAt";

	private final MainActivityDelegate activity;
	private final View view;
	private final TextView text;
	private boolean due;
	/** Drops a reading that a newer one has overtaken. */
	private int run;

	public XfCertNotice(@NonNull MainActivityDelegate activity, @NonNull View view) {
		this.activity = activity;
		this.view = view;
		text = view.findViewById(R.id.xf_cert_notice_text);
		view.setOnClickListener(v -> activity.xfOpenSettings(XfSetupPage.OPEN_CERT));
		view.findViewById(R.id.xf_cert_notice_close).setOnClickListener(v -> {
			prefs(v.getContext()).edit().putLong(CLOSED_AT, System.currentTimeMillis()).apply();
			due = false;
			run++; // a reading still under way must not bring it back
			show();
		});
		activity.addBroadcastListener(this);
	}

	/** Reads the certificates again (off the main thread), then shows or hides the notice. */
	public void refresh() {
		int r = ++run;
		Context ctx = activity.getContext().getApplicationContext();
		App.get().execute(() -> message(ctx, System.currentTimeMillis())).main().onSuccess(m -> {
			if ((r != run) || activity.getAppActivity().isDestroyed()) return;
			due = m != null;
			if (due) text.setText(m);
			show();
		});
	}

	/** Not over a video: the bars are hidden then, and so is this. */
	public void show() {
		view.setVisibility((due && !activity.isBarsHidden() && !activity.isVideoMode()) ? View.VISIBLE : View.GONE);
	}

	@Nullable
	private static String message(Context ctx, long now) {
		if (!XfCarMode.isProjection(ctx) || closed(prefs(ctx).getLong(CLOSED_AT, 0), now)) return null;
		XfCarCert.Info c = ending(XfCarCert.infos(ctx, now), now);
		return (c == null) ? null : ctx.getString(c.expired(now) ? R.string.xf_cert_notice_expired :
				R.string.xf_cert_notice_soon, XfCarCert.date(c.notAfter()));
	}

	static boolean closed(long at, long now) {
		return (at != 0) && (now >= at) && (now - at < CLOSED_MS);
	}

	/**
	 * The certificate to tell about: the one that lasts longest, once it ends within {@link #SOON_MS}. Null while
	 * another one still lasts, and when there is none (the app's own one does not end).
	 */
	@Nullable
	static XfCarCert.Info ending(@NonNull List<XfCarCert.Info> certs, long now) {
		XfCarCert.Info last = null;
		for (XfCarCert.Info c : certs) {
			if ((c.notAfter() != 0) && ((last == null) || (c.notAfter() > last.notAfter()))) last = c;
		}
		return ((last == null) || (last.notAfter() - now > SOON_MS)) ? null : last;
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	@Override
	public void onActivityEvent(MainActivityDelegate a, long e) {
		if (handleActivityDestroyEvent(a, e)) run++;
		else if (e == MODE_CHANGED) show();
		else if (e == FRAGMENT_CHANGED) refresh(); // back from Settings with another certificate
	}
}
