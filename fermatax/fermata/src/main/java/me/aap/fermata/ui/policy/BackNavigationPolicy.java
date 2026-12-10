package me.aap.fermata.ui.policy;

import static me.aap.utils.ui.UiUtils.ID_NULL;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.fragment.MainActivityFragment;
import me.aap.fermata.ui.view.BodyLayout;
import me.aap.fermata.ui.view.VideoPresentationController;
import me.aap.utils.ui.fragment.ActivityFragment;
import me.aap.utils.ui.menu.OverlayMenu;
import me.aap.utils.ui.view.ToolBarView;

public final class BackNavigationPolicy {
	private BackNavigationPolicy() {
	}

	/**
	 * Top-bar visibility and its click semantics are derived from the same target. Fragment-specific
	 * fullscreen/history/parent behavior remains resolved at execution time by handleActivityBack().
	 */
	public static BackTarget resolveTopBarBackTarget(boolean hasRuntimeHost,
			boolean primaryRoot) {
		return hasRuntimeHost && !primaryRoot ? BackTarget.ACTIVITY_BACK : BackTarget.NONE;
	}

	/**
	 * Automotive/player-bar Back is a secondary rendering of the same Back intent used by the
	 * toolbar, hardware/system Back and every other host. It must not own a second navigation state
	 * machine.
	 */
	public static void handlePlayerBack(MainActivityDelegate a) {
		handleActivityBack(a);
	}

	public static boolean leaveVideoMode(MainActivityDelegate a) {
		ActivityFragment fragment = a.getActiveFragment();
		boolean splitViewSupported = !(fragment instanceof MainActivityFragment main) ||
				main.isSplitViewSupported();
		return VideoPresentationController.leaveFullscreen(a,
				resolveVideoExitMode(splitViewSupported));
	}

	static BodyLayout.Mode resolveVideoExitMode(boolean splitViewSupported) {
		return splitViewSupported ? BodyLayout.Mode.BOTH : BodyLayout.Mode.FRAME;
	}

	/**
	 * Resolves the navigation meaning of selecting the already-active top-level destination.
	 * The nav bar only emits the intent; video-exit/navigation semantics stay centralized here.
	 */
	public static boolean handleNavReselection(MainActivityDelegate a, int navId) {
		NavReselectionAction action = resolveNavReselection(a.getBody().isVideoMode(),
				navId == R.id.dashboard_fragment);
		return switch (action) {
			case LEAVE_VIDEO_MODE -> leaveVideoMode(a);
			case SHOW_DASHBOARD -> {
				a.showDashboard();
				yield true;
			}
			case UNHANDLED -> false;
		};
	}

	static NavReselectionAction resolveNavReselection(boolean videoMode,
			boolean dashboardDestination) {
		if (videoMode) return NavReselectionAction.LEAVE_VIDEO_MODE;
		if (dashboardDestination) return NavReselectionAction.SHOW_DASHBOARD;
		return NavReselectionAction.UNHANDLED;
	}

	/**
	 * xFermaTube Projection: where Back goes once the page has nowhere left to go back to (its dashboard).
	 * Set by the projected car UI while it runs; main thread.
	 */
	@androidx.annotation.Nullable
	private static Runnable carRootBack;

	public static void setCarRootBack(@androidx.annotation.Nullable Runnable r) {
		carRootBack = r;
	}

	/** Clears the hook only if it is still [r] (an old car UI's teardown must not clear a newer one's). */
	public static void clearCarRootBack(Runnable r) {
		if (carRootBack == r) carRootBack = null;
	}

	public static void handleActivityBack(MainActivityDelegate a) {
		if (a.getGlassRailController().onBackPressed()) return;

		OverlayMenu menu = a.getActiveMenu();
		if (menu != null) {
			if (menu.back()) return;
			else if (a.hideActiveMenu()) return;
		}

		ToolBarView tb = a.getToolBar();
		if ((tb != null) && tb.onBackPressed()) return;

		ActivityFragment f = a.getActiveFragment();
		if ((f != null) && f.onBackPressed()) return;
		// Projection: the page had nowhere left to go, so the dashboard; never another root page (Back from
		// an app's settings opened YouTube) and never finish (that closed the whole car UI).
		Runnable rootBack = carRootBack;
		if ((rootBack != null) && a.isCarActivity()) {
			rootBack.run();
			return;
		}
		// xFermata car UI: Settings' root page goes back to the screen it was opened from.
		if ((f != null) && (f.getFragmentId() == R.id.settings_fragment) && a.xfReturnFromSettings()) return;
		// xFermata: automobilyje YouTube yra vienintelis šakninis ekranas, todėl „Atgal“ jame uždaro programą.
		if (me.aap.fermata.xf.XfConfig.YOUTUBE_ONLY && (f != null) && a.isCarActivity() &&
				(f.getFragmentId() == R.id.youtube_fragment)) {
			a.finish();
			return;
		}
		// xFermaTube telefone: šaknis yra nustatymai (video telefone nerodomi), iš jų „Atgal“ uždaro
		// programą, o iš kitų puslapių (YouTube prisijungimo) grįžta į nustatymus.
		if (me.aap.fermata.xf.XfConfig.YOUTUBE_ONLY && (f != null) && !a.isCarActivity()) {
			if (f.getFragmentId() == R.id.settings_fragment) a.finish();
			else a.showPrimaryRoot();
			return;
		}
		boolean phoneRoots = PhoneRootPolicy.usesPhoneRoots(a.getRuntimeHostMode());
		int navId = (f == null) ? ID_NULL :
				(phoneRoots ? a.getPhoneRootId() : a.getActiveNavItemId());
		boolean fragmentMatchesNav = (f != null) && (f.getFragmentId() == navId);
		boolean primaryRoot = fragmentMatchesNav &&
				PhoneRootPolicy.isPrimaryRoot(a.getRuntimeHostMode(), a.getPhoneRootId(), navId) &&
				f.isRootPage();

		switch (resolveActivityBack(f != null, false, navId != ID_NULL,
				fragmentMatchesNav, primaryRoot)) {
			case SHOW_NAV_FRAGMENT -> {
				if (phoneRoots) a.showPhoneRoot(navId);
				else a.showFragment(navId);
			}
			case SHOW_PRIMARY_ROOT -> a.showPrimaryRoot();
			case FINISH -> a.finish();
			case HANDLED -> {
			}
		}
	}

	static ActivityBackAction resolveActivityBack(boolean hasFragment, boolean fragmentHandled,
			boolean hasNavFragment, boolean fragmentMatchesNav, boolean primaryRoot) {
		if (fragmentHandled) return ActivityBackAction.HANDLED;
		if (hasFragment && hasNavFragment && !fragmentMatchesNav)
			return ActivityBackAction.SHOW_NAV_FRAGMENT;
		if (hasFragment && !primaryRoot) return ActivityBackAction.SHOW_PRIMARY_ROOT;
		return ActivityBackAction.FINISH;
	}

	public enum BackTarget {
		NONE, ACTIVITY_BACK
	}

	enum NavReselectionAction {
		LEAVE_VIDEO_MODE, SHOW_DASHBOARD, UNHANDLED
	}

	enum ActivityBackAction {
		SHOW_NAV_FRAGMENT, SHOW_PRIMARY_ROOT, FINISH, HANDLED
	}
}
