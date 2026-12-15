package me.app.fermatax.auto;

import static android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP;
import static android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.Nullable;

import me.aap.fermata.ui.activity.MainActivity;

/** Phone launcher entry: a no-display trampoline that opens MainActivity. */
public final class PhoneLauncherActivity extends Activity {
	@Override
	protected void onCreate(@Nullable Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);

		// Do not clone the launcher intent. Some OEM launchers attach task flags, categories,
		// bounds and extras that make ActivityTaskManager deliver the request back to this
		// no-display trampoline. Finishing it then leaves an empty task and returns to Home.
		var target = new Intent(this, MainActivity.class);
		target.setAction(Intent.ACTION_MAIN);
		target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP);
		startActivity(target);
		finishAndRemoveTask();
	}
}
