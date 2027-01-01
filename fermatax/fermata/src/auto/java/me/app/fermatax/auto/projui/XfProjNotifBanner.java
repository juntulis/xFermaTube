package me.app.fermatax.auto.projui;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

import android.animation.LayoutTransition;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.DynamicAnimation;

import java.util.Date;
import java.util.function.Predicate;

import me.aap.fermata.xf.XfNotifState;
import me.aap.fermata.xf.XfNotifState.Message;

/**
 * Top-center projection overlay; only the cards consume touches. Motion (docs/review/animations.claude.md §4.6):
 * a card pops in from 16 dp above, the older ones slide down (LayoutTransition), it leaves with a short lift and
 * fade, a swipe flies it out or springs it back, a tap sends it toward the side screen.
 */
public final class XfProjNotifBanner extends LinearLayout implements XfNotifState.Listener {
	private static final int TIMEOUT = 6000;
	/** The countdown bar moves in this many discrete steps (a frame each), not every vsync. */
	private static final int STEPS = 10;
	private static final long STEP_MS = TIMEOUT / STEPS;
	/** Prototype accent for messages (--lime). */
	private static final int MESSAGE = 0xffd8fba2;
	private final XfProjHost host;
	private final LayoutTransition slide;
	private boolean detaching;
	/** The open reply composer: its conversation's cards hold their countdown meanwhile. */
	@Nullable
	private XfProjReplyComposer composer;

	public XfProjNotifBanner(Context c, XfProjHost host) {
		super(c);
		this.host = host;
		setOrientation(VERTICAL);
		setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
		int pad = dp(c, 16);
		setPadding(pad, pad, pad, 0);
		setClipToPadding(false);
		// Cards slide and lift outside the container's (jumping) bounds while it changes size.
		setClipChildren(false);
		setVisibility(GONE);
		// The older cards slide down when one is added on top, and close the gap when one leaves. Appearing and
		// disappearing are our own enter / exit, so the transition only moves the siblings.
		slide = new LayoutTransition();
		slide.setAnimator(LayoutTransition.APPEARING, null);
		slide.setAnimator(LayoutTransition.DISAPPEARING, null);
		for (int type : new int[]{LayoutTransition.CHANGE_APPEARING, LayoutTransition.CHANGE_DISAPPEARING}) {
			slide.setDuration(type, XfMotion.MEDIUM);
			slide.setInterpolator(type, XfMotion.STANDARD);
			slide.setStartDelay(type, 0);
			slide.setStagger(type, 0);
		}
		slide.setAnimateParentHierarchy(false);
	}

	/** A pressed ripple for a card or control (radiusDp = its corners), as a foreground. */
	static Drawable ripple(Context c, int radiusDp) {
		return new RippleDrawable(ColorStateList.valueOf(0x33ffffff), null, shape(c, 0xffffffff, radiusDp, 0));
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		XfNotifState.get().addListener(this);
	}

	@Override
	protected void onDetachedFromWindow() {
		XfNotifState.get().removeListener(this);
		XfProjReplyComposer rc = composer;
		if (rc != null) rc.dismissNow();
		detaching = true;
		setLayoutTransition(null);
		while (getChildCount() > 0) removeNow((Card) getChildAt(0));
		detaching = false;
		super.onDetachedFromWindow();
	}

	@Override
	public void onMessage(Message m) {
		// A newer message of the conversation being replied to: the reply goes through its action. Only for the
		// same sender, as an app may reuse a notification for another conversation (the composer names the first).
		XfProjReplyComposer rc = composer;
		if ((rc != null) && rc.key.equals(m.key) && rc.to.equals(m.title) && (m.replyAction != null)) {
			rc.setSender(text -> send(m, text));
		}
		// With the floating island the message shows in the island (XfProjMenu), not as a card at the top.
		if (XfProjHost.menuIsland(host.prefs())) return;
		onMessageRemoved(m.key);
		if (host.dashboardShows(m)) return;
		// At most 3 cards take space: the oldest go at once (leaving ones included), the LayoutTransition closes the gap.
		// The card being replied to stays (its "Sent" comes later): the oldest other one goes.
		while (getChildCount() > 2) {
			int i = getChildCount() - 1;
			if ((rc != null) && (getChildCount() > 1) && ((Card) getChildAt(i)).key.equals(rc.key)) i--;
			removeNow((Card) getChildAt(i));
		}
		Card card = new Card(getContext(), m);
		LayoutParams lp = new LayoutParams(FULL, WRAP);
		lp.bottomMargin = dp(getContext(), 10);
		syncTransition();
		addView(card, 0, lp);
		setVisibility(VISIBLE);
		enter(card);
		card.resume();
	}

	@Override
	public void onMessageRemoved(String key) {
		for (int i = getChildCount() - 1; i >= 0; i--) {
			Card card = (Card) getChildAt(i);
			if (!card.key.equals(key)) continue;
			if (card.pendingOpen != null) {
				// Tapped, still flying to the side: the message is gone or replaced, so don't open it.
				card.pendingOpen = null;
				removeNow(card);
			} else if (!card.gone) {
				dismiss(card);
			}
		}
	}

	/** No sliding siblings with reduce motion, or while the window goes away (removal is immediate then). */
	private void syncTransition() {
		LayoutTransition want = (detaching || XfMotion.reduced(getContext())) ? null : slide;
		if (getLayoutTransition() != want) setLayoutTransition(want);
	}

	/** Pop-in: from 16 dp above and .96 to rest (260 ms decelerate) while it fades in (160 ms). */
	private void enter(Card card) {
		Context c = getContext();
		card.setAlpha(0f);
		if (XfMotion.reduced(c)) {
			card.animate().alpha(1f).setDuration(XfMotion.REDUCED_MS).setInterpolator(XfMotion.STANDARD).start();
			return;
		}
		card.setTranslationY(-dp(c, 16));
		card.setScaleX(.96f);
		card.setScaleY(.96f);
		card.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(260)
				.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
		card.animate().alpha(1f).setDuration(160).setInterpolator(XfMotion.DECEL).withLayer().start();
	}

	/** Timeout, × or removed on the phone: a short lift and fade (180 ms accelerate), then the gap closes. */
	private void dismiss(Card card) {
		if (card == null || card.gone) return;
		card.gone = true;
		card.pause();
		card.swipe.cancelGesture();
		if (!isAttachedToWindow()) {
			removeNow(card);
			return;
		}
		XfMotion.cancelSprings(card);
		card.animate().cancel();
		boolean r = XfMotion.reduced(getContext());
		card.animate().alpha(0f).translationY(r ? card.getTranslationY() : -dp(getContext(), 12))
				.scaleX(r ? card.getScaleX() : .98f).scaleY(r ? card.getScaleY() : .98f)
				.setDuration(r ? XfMotion.REDUCED_MS : 180).setInterpolator(XfMotion.EMPHASIZED_ACCEL).withLayer()
				.withEndAction(() -> removeNow(card)).start();
	}

	/** Removes at once. A tapped card cut short (cap, end of its flight) still opens its message, except on detach. */
	private void removeNow(Card card) {
		card.gone = true;
		card.pause();
		card.swipe.cancelGesture();
		Runnable open = card.pendingOpen;
		card.pendingOpen = null;
		card.animate().cancel();
		XfMotion.cancelSprings(card);
		if (card.getParent() == this) {
			syncTransition();
			removeView(card);
		}
		if (getChildCount() == 0) setVisibility(GONE);
		if (open != null && !detaching) open.run();
	}

	/** Reply to a message that has no card here (the dashboard's). */
	public void reply(@NonNull Message m) {
		openComposer(m);
	}

	/**
	 * Reply: the composer opens over the car screen (right above the cards, under the call card); its
	 * conversation's cards hold their countdown until it closes.
	 */
	private void openComposer(Message m) {
		if ((composer != null) || !(getParent() instanceof ViewGroup root)) return;
		XfProjReplyComposer rc = new XfProjReplyComposer(getContext(), m.key, m.title, host.replyInput(),
				text -> send(m, text), this::onComposerClosed);
		composer = rc;
		for (int i = 0; i < getChildCount(); i++) {
			Card card = (Card) getChildAt(i);
			if (card.key.equals(m.key)) card.pause();
		}
		root.addView(rc, root.indexOfChild(this) + 1, new FrameLayout.LayoutParams(FULL, FULL));
		rc.enter();
	}

	/** Sent: the card says so and closes 1.2 s later, as before. Cancelled: the countdown goes on. */
	private void onComposerClosed(XfProjReplyComposer rc, boolean sent) {
		if (composer != rc) return;
		composer = null;
		boolean shown = false;
		for (int i = 0; i < getChildCount(); i++) {
			Card card = (Card) getChildAt(i);
			if (!card.key.equals(rc.key) || card.gone) continue;
			if (sent && !shown) {
				card.sent();
				shown = true;
			} else {
				card.resume();
			}
		}
		if (sent && !shown && !detaching && isAttachedToWindow()) {
			Toast.makeText(getContext(), "Sent", Toast.LENGTH_SHORT).show();
		}
	}

	/** Sends text through the message's reply action (RemoteInput); false, with a toast, if it's gone. */
	private boolean send(Message m, String text) {
		if (sendReply(getContext(), m.replyAction, text)) return true;
		Toast.makeText(getContext(), "Reply no longer available", Toast.LENGTH_SHORT).show();
		return false;
	}

	static boolean sendReply(Context c, @Nullable Notification.Action action, CharSequence text) {
		RemoteInput[] inputs = (action == null) ? null : action.getRemoteInputs();
		if ((inputs == null) || (inputs.length == 0) || (action.actionIntent == null)) return false;
		Bundle results = new Bundle();
		results.putCharSequence(inputs[0].getResultKey(), text);
		Intent intent = new Intent();
		RemoteInput.addResultsToIntent(inputs, intent, results);
		try {
			action.actionIntent.send(c, 0, intent);
			return true;
		} catch (PendingIntent.CanceledException e) {
			return false;
		}
	}

	private final class Card extends LinearLayout implements Swipe.Owner {
		final String key;
		final View progress;
		/** Leaving (exit, fly-out or tap): no touches, no timer, not counted. */
		boolean gone;
		/** Tapped: opens the message when the card is removed (end of its flight), null when cancelled. */
		Runnable pendingOpen;
		private boolean replied;
		/** The Reply button, or null without a reply action. */
		@Nullable
		private TextView reply;
		final Swipe swipe;
		/** Time left before it closes itself; the countdown runs only while ticking. */
		private long left = TIMEOUT, since;
		private boolean ticking, countdown = true;
		private final Runnable tick = this::tick;

		Card(Context c, Message m) {
			super(c);
			key = m.key;
			swipe = new Swipe(this, this);
			setOrientation(VERTICAL);
			GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
					new int[]{0xff252931, CARD});
			background.setCornerRadius(dp(c, 22));
			background.setStroke(dp(c, 1), 0xff595c65);
			setBackground(background);
			setForeground(ripple(c, 22));
			setClipToOutline(true);
			setElevation(dp(c, 8));
			setFocusable(true);
			setOnClickListener(v -> toSide(m));

			LinearLayout body = column(c);
			body.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 10));
			addView(body, FULL, WRAP);
			LinearLayout header = new LinearLayout(c);
			header.setGravity(Gravity.CENTER_VERTICAL);
			body.addView(header, FULL, WRAP);
			App app = installed(c, m.pkg);
			ImageView icon;
			if (app != null && app.icon != null) {
				icon = new ImageView(c);
				icon.setImageDrawable(app.icon);
			} else {
				icon = glyph(c, "edit", TEXT, 10);
				icon.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
						new int[]{0xff8b7bff, 0xff4b35b8}));
			}
			int iconRadius = dp(c, 13);
			icon.setOutlineProvider(new ViewOutlineProvider() {
				@Override
				public void getOutline(View view, Outline outline) {
					outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), iconRadius);
				}
			});
			icon.setClipToOutline(true);
			header.addView(icon, dp(c, 42), dp(c, 42));
			LinearLayout labels = column(c);
			labels.setPadding(dp(c, 12), 0, dp(c, 8), 0);
			header.addView(labels, new LayoutParams(0, WRAP, 1));
			CharSequence label = app == null ? "Messages" : app.label;
			if (m.when > 0) label = label + " · " + DateFormat.getTimeFormat(c).format(new Date(m.when));
			TextView name = text(c, label, 14, MUTED);
			name.setSingleLine();
			labels.addView(name);
			if (!m.title.isEmpty()) {
				TextView sender = text(c, m.title, 18, TEXT);
				sender.setSingleLine();
				sender.setTypeface(Typeface.DEFAULT_BOLD);
				labels.addView(sender);
			}
			// A 56 dp target around the prototype's 48 dp glass button.
			int inset = dp(c, 4);
			TextView close = text(c, "×", 24, TEXT);
			close.setGravity(Gravity.CENTER);
			close.setBackground(new InsetDrawable(shape(c, GLASS, 16, 0), inset));
			close.setForeground(new InsetDrawable(ripple(c, 16), inset));
			close.setContentDescription("Dismiss message");
			close.setFocusable(true);
			close.setOnClickListener(v -> dismiss(this));
			XfMotion.press(close);
			LinearLayout.LayoutParams closeLp = new LayoutParams(dp(c, 56), dp(c, 56));
			closeLp.rightMargin = -inset;
			header.addView(close, closeLp);
			if (!m.text.isEmpty()) {
				TextView preview = text(c, m.text, 16, TEXT);
				preview.setMaxLines(3);
				preview.setPadding(0, dp(c, 6), 0, 0);
				body.addView(preview, FULL, WRAP);
			}
			if (m.replyAction != null) {
				// Reply opens the composer (keyboard or voice, then Send): nothing is sent from the card itself.
				TextView chip = reply = text(c, "Reply", 16, TEXT);
				chip.setGravity(Gravity.CENTER);
				chip.setMinHeight(dp(c, 56));
				chip.setMinWidth(dp(c, 120));
				chip.setSingleLine();
				chip.setBackground(new InsetDrawable(shape(c, GLASS, 16, 0), 0, inset, 0, inset));
				chip.setForeground(new InsetDrawable(ripple(c, 16), 0, inset, 0, inset));
				// After setBackground: the InsetDrawable's own padding would replace this one.
				chip.setPadding(dp(c, 18), inset, dp(c, 18), inset);
				chip.setContentDescription("Reply");
				chip.setFocusable(true);
				chip.setOnClickListener(v -> {
					// A tap already queued when the card started leaving, or after the reply went.
					if (!gone && !replied) openComposer(m);
				});
				XfMotion.press(chip);
				LayoutParams lp = new LayoutParams(WRAP, WRAP);
				lp.topMargin = dp(c, 8) - inset;
				body.addView(chip, lp);
			}
			progress = new View(c);
			progress.setBackgroundColor(MESSAGE);
			progress.setPivotX(0);
			addView(progress, FULL, dp(c, 3));
		}

		/** Starts or continues the countdown; held while the reply composer for its conversation is open. */
		void resume() {
			if (gone || ticking) return;
			XfProjReplyComposer rc = composer;
			if ((rc != null) && rc.key.equals(key)) return;
			ticking = true;
			since = SystemClock.uptimeMillis();
			XfProjNotifBanner.this.postDelayed(tick, untilNextStep());
		}

		/** Holds the countdown (a drag, a reply, leaving). */
		void pause() {
			if (!ticking) return;
			ticking = false;
			XfProjNotifBanner.this.removeCallbacks(tick);
			left -= SystemClock.uptimeMillis() - since;
		}

		/** One countdown step: the bar drops by a tenth (one frame), or the card closes. */
		private void tick() {
			if (!ticking) return;
			long now = SystemClock.uptimeMillis();
			left -= now - since;
			since = now;
			if (left <= 0) {
				ticking = false;
				dismiss(this);
				return;
			}
			if (countdown) progress.setScaleX(stepsLeft() / (float) STEPS);
			XfProjNotifBanner.this.postDelayed(tick, untilNextStep());
		}

		private long stepsLeft() {
			return (Math.max(0, left) + STEP_MS - 1) / STEP_MS;
		}

		/** Time to the next step boundary (or to the end, for a short reply timeout). */
		private long untilNextStep() {
			if (!countdown) return Math.max(0, left);
			long rest = left - (stepsLeft() - 1) * STEP_MS;
			return Math.max(1, Math.min(rest, left));
		}

		/** Tap: the card heads to the side where the conversation opens (180 ms), then it opens there. */
		private void toSide(Message m) {
			if (gone) return;
			gone = true;
			pause();
			swipe.cancelGesture();
			animate().cancel();
			XfMotion.cancelSprings(this);
			// Run by removeNow at the end of the flight; dropped if the message is removed or replaced meanwhile.
			pendingOpen = () -> host.openMessage(m.pkg, m.contentIntent);
			Runnable open = () -> removeNow(this);
			if (XfMotion.reduced(getContext())) {
				animate().alpha(0f).setDuration(XfMotion.REDUCED_MS).setInterpolator(XfMotion.STANDARD)
						.withEndAction(open).start();
				return;
			}
			// The side app is on the right, unless the sides are swapped.
			float dir = host.isSwapped() ? -1f : 1f;
			animate().translationX(dir * dp(getContext(), 80)).scaleX(.9f).scaleY(.9f).alpha(0f).setDuration(180)
					.setInterpolator(XfMotion.EMPHASIZED_ACCEL).withLayer().withEndAction(open).start();
		}

		/** The reply went (from the composer): "Sent" on the button, and the card closes 1.2 s later. */
		void sent() {
			if (gone) return;
			replied = true;
			TextView chip = reply;
			if (chip != null) {
				chip.setEnabled(false);
				long out = XfMotion.dur(getContext(), 100), in = XfMotion.dur(getContext(), 160);
				chip.animate().alpha(0f).setDuration(out).setInterpolator(XfMotion.STANDARD).withEndAction(() -> {
					chip.setText("Sent");
					chip.animate().alpha(1f).setDuration(in).setInterpolator(XfMotion.STANDARD).start();
				}).start();
			}
			// The bar stays where it is.
			pause();
			countdown = false;
			left = 1200;
			resume();
		}

		@Override
		protected void onMeasure(int w, int h) {
			// Wide enough for a few lines of a message, but never wider than ~62 % of the car screen.
			int width = dp(getContext(), 600);
			int screen = getResources().getDisplayMetrics().widthPixels;
			if (screen > 0) width = Math.min(width, Math.max(dp(getContext(), 420), screen * 62 / 100));
			if (MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED) width = Math.min(width, MeasureSpec.getSize(w));
			super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), h);
		}

		@Override
		public boolean dispatchTouchEvent(MotionEvent event) {
			return swipe.dispatch(event, super::dispatchTouchEvent);
		}

		@Override
		public boolean swipeable() {
			return !gone;
		}

		@Override
		public void onDragStart() {
			pause();
		}

		@Override
		public void onSnapBack() {
			resume();
		}

		@Override
		public void onSwipeOut() {
			gone = true;
			pause();
		}

		@Override
		public void onSwipedAway() {
			removeNow(this);
		}
	}

	/**
	 * Horizontal swipe-to-dismiss with velocity, for the message cards and the call card (§4.6). A fling
	 * (> 600 dp/s the same way) or a drag past 30 % of the width flies the card out (decelerate, 120-240 ms
	 * from the distance left); anything else springs back with the release velocity. The card fades as it is
	 * dragged. Feed it every event from the card's dispatchTouchEvent.
	 */
	static final class Swipe {
		interface Owner {
			/** False while the card is leaving: touches are not taken. */
			boolean swipeable();

			/** The drag started (the card's own click was cancelled). */
			void onDragStart();

			/** Released short of dismissing: it springs back. */
			void onSnapBack();

			/** Released past the threshold: the card starts flying out (mark it as leaving). */
			void onSwipeOut();

			/** Flown out: hide or remove the card now. */
			void onSwipedAway();
		}

		private final View card;
		private final Owner owner;
		private final int slop;
		private final float density;
		private float downX, downY, offset;
		private boolean dragging, tracking;
		/** The card started leaving mid-gesture: the rest of this gesture is swallowed. */
		private boolean ignoring;
		/** The last gesture's super.dispatchTouchEvent, to cancel the children's touch when the card leaves. */
		private Predicate<MotionEvent> sup;
		private VelocityTracker velocity;

		Swipe(@NonNull View card, @NonNull Owner owner) {
			this.card = card;
			this.owner = owner;
			slop = ViewConfiguration.get(card.getContext()).getScaledTouchSlop();
			density = card.getResources().getDisplayMetrics().density;
		}

		/** sup: the card's super.dispatchTouchEvent (its children and click). */
		boolean dispatch(@NonNull MotionEvent event, @NonNull Predicate<MotionEvent> sup) {
			int action = event.getActionMasked();
			boolean end = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
			if (action == MotionEvent.ACTION_DOWN) {
				ignoring = false;
				tracking = owner.swipeable();
				dragging = false;
				if (!tracking) return false;
				this.sup = sup;
				downX = event.getRawX();
				downY = event.getRawY();
				recycle();
				velocity = VelocityTracker.obtain();
			}
			// Started leaving since DOWN (timeout, removed, hidden) and the owner didn't say: end the gesture now.
			if (tracking && !owner.swipeable()) cancelGesture();
			if (ignoring) {
				if (end) ignoring = false;
				return true;
			}
			if (!tracking) return false;
			float x = event.getRawX(), y = event.getRawY();
			if (velocity != null) {
				// Screen coordinates: the card itself moves with the finger.
				MotionEvent raw = MotionEvent.obtain(event);
				raw.setLocation(x, y);
				velocity.addMovement(raw);
				raw.recycle();
			}
			float dx = x - downX;
			if (!dragging && action == MotionEvent.ACTION_MOVE && Math.abs(dx) > slop
					&& Math.abs(dx) > Math.abs(y - downY)) {
				// Cancel the original click, including one that started on a chip.
				MotionEvent cancel = MotionEvent.obtain(event);
				cancel.setAction(MotionEvent.ACTION_CANCEL);
				sup.test(cancel);
				cancel.recycle();
				dragging = true;
				startDrag(dx);
			}
			if (!dragging) {
				boolean handled = sup.test(event);
				if (end) finish();
				return handled;
			}
			if (end) {
				dragging = false;
				release(action == MotionEvent.ACTION_UP);
				finish();
			} else {
				drag(dx + offset);
			}
			return true;
		}

		/**
		 * The card starts leaving (or hides): the gesture in progress ends here. Its children get a CANCEL (no click,
		 * no pressed state), the velocity tracker is dropped and the gesture's remaining events are swallowed, so a
		 * later MOVE can't cancel the exit animation and leave the card in place.
		 */
		void cancelGesture() {
			if (!tracking) return;
			tracking = false;
			boolean childrenHaveIt = !dragging;
			dragging = false;
			ignoring = true;
			recycle();
			Predicate<MotionEvent> s = sup;
			sup = null;
			if (childrenHaveIt && s != null) {
				long now = SystemClock.uptimeMillis();
				MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
				s.test(cancel);
				cancel.recycle();
			}
		}

		private void startDrag(float dx) {
			// Grabbed mid-animation (pop-in, snap-back): continue from where it is, at rest otherwise.
			card.animate().cancel();
			XfMotion.cancelSprings(card);
			card.setTranslationY(0f);
			card.setScaleX(1f);
			card.setScaleY(1f);
			offset = card.getTranslationX() - dx;
			owner.onDragStart();
		}

		private void drag(float tx) {
			card.setTranslationX(tx);
			card.setAlpha(alphaAt(tx));
		}

		private float alphaAt(float tx) {
			return 1f - Math.min(.55f, Math.abs(tx) / Math.max(1, card.getWidth()) * .7f);
		}

		private void release(boolean up) {
			float tx = card.getTranslationX();
			int w = Math.max(1, card.getWidth());
			float v = 0f;
			if (velocity != null) {
				velocity.computeCurrentVelocity(1000);
				v = velocity.getXVelocity();
			}
			boolean fling = up && (tx != 0f) && Math.abs(v) > 600 * density && Math.signum(v) == Math.signum(tx);
			if (up && (fling || Math.abs(tx) > w * .3f)) {
				tracking = false;
				owner.onSwipeOut();
				if (XfMotion.reduced(card.getContext())) {
					card.animate().alpha(0f).setDuration(XfMotion.REDUCED_MS).setInterpolator(XfMotion.STANDARD)
							.withLayer().withEndAction(owner::onSwipedAway).start();
					return;
				}
				float dir = Math.signum(fling ? v : tx), to = dir * (w + 60 * density);
				float remaining = Math.abs(to - tx);
				long ms = (long) (remaining / Math.max(Math.abs(v), 900 * density) * 1000);
				ms = Math.max(120, Math.min(240, ms));
				card.animate().translationX(to).alpha(0f).setDuration(ms).setInterpolator(XfMotion.DECEL).withLayer()
						.withEndAction(owner::onSwipedAway).start();
			} else {
				XfMotion.spring(card, DynamicAnimation.TRANSLATION_X, 0f, up ? v : 0f, XfMotion.SPRING_SNAPBACK);
				card.animate().alpha(1f).setDuration(XfMotion.dur(card.getContext(), 200))
						.setInterpolator(XfMotion.STANDARD).start();
				owner.onSnapBack();
			}
		}

		/** The gesture ended normally (UP / CANCEL). */
		private void finish() {
			tracking = false;
			sup = null;
			recycle();
		}

		private void recycle() {
			if (velocity != null) {
				velocity.recycle();
				velocity = null;
			}
		}
	}
}
