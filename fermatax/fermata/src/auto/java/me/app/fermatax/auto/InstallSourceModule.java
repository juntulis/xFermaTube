package me.app.fermatax.auto;

import static de.robv.android.xposed.XposedBridge.log;
import static de.robv.android.xposed.XposedHelpers.findAndHookMethod;

import android.content.pm.InstallSourceInfo;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Optional LSPosed (Vector) module for rooted phones, loaded by the name in assets/xposed_init. Inside Android
 * Auto every app looks installed by Google Play, so Android Auto shows the sideloaded video app without
 * "Fix install source". It hooks nothing else.
 */
public class InstallSourceModule implements IXposedHookLoadPackage {
	private static final String AA_PKG = "com.google.android.projection.gearhead";
	private static final String GPLAY_PKG = "com.android.vending";
	private static final String PKG_MGR_CLASS = "android.content.pm.IPackageManager.Stub.Proxy";

	@Override
	public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
		// LSPosed also loads the module into xFermaTube itself, whatever the scope says. XfInstallFix has to
		// read the real install record there.
		if (!AA_PKG.equals(lpparam.packageName)) return;

		var playStore = new XC_MethodHook() {
			@Override
			protected void afterHookedMethod(MethodHookParam param) {
				param.setResult(GPLAY_PKG);
			}
		};

		if (VERSION.SDK_INT >= VERSION_CODES.R) {
			hookInfo("getInitiatingPackageName", playStore);
			hookInfo("getInstallingPackageName", playStore);
			hookInfo("getOriginatingPackageName", playStore);
		}
		if (VERSION.SDK_INT >= VERSION_CODES.UPSIDE_DOWN_CAKE) {
			hookInfo("getUpdateOwnerPackageName", playStore);
		}
		try {
			findAndHookMethod(PKG_MGR_CLASS, lpparam.classLoader, "getInstallerPackageName", String.class,
					playStore);
		} catch (Throwable t) {
			failed("getInstallerPackageName", t);
		}
		log("[xFermaTube] Install source hooks loaded in " + lpparam.processName);
	}

	private static void hookInfo(String method, XC_MethodHook hook) {
		try {
			findAndHookMethod(InstallSourceInfo.class, method, hook);
		} catch (Throwable t) {
			failed(method, t);
		}
	}

	private static void failed(String method, Throwable t) {
		log("[xFermaTube] Failed to hook " + method + ": " + t);
	}
}
