package me.app.fermatax.auto.carapps.server;

import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.os.Build;
import android.view.Surface;

import androidx.annotation.Nullable;

/**
 * Plain virtual displays with their own refresh rate. Without one a virtual display follows the phone panel: up
 * to 120 Hz with the phone screen on (twice what the car can show), ~20 Hz with it off (apps stutter). The car
 * picture is 60 Hz at most, so every display the car sees asks for 60.
 */
final class VirtualDisplays {
	static final float REFRESH_HZ = 60f;

	private VirtualDisplays() {
	}

	@Nullable
	static VirtualDisplay create(DisplayManager dm, String name, int w, int h, int dpi, @Nullable Surface s,
															 int flags) {
		if (Build.VERSION.SDK_INT >= 34) {
			return dm.createVirtualDisplay(new VirtualDisplayConfig.Builder(name, w, h, dpi)
					.setSurface(s).setFlags(flags).setRequestedRefreshRate(REFRESH_HZ).build(), null, null);
		}
		return dm.createVirtualDisplay(name, w, h, dpi, s, flags);
	}
}
