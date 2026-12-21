package me.app.fermatax.auto.carapps;

import static android.media.session.PlaybackState.STATE_BUFFERING;
import static android.media.session.PlaybackState.STATE_NONE;
import static android.media.session.PlaybackState.STATE_PAUSED;
import static android.media.session.PlaybackState.STATE_PLAYING;
import static android.media.session.PlaybackState.STATE_STOPPED;
import static android.view.KeyEvent.ACTION_DOWN;
import static android.view.KeyEvent.ACTION_UP;
import static android.view.KeyEvent.KEYCODE_MEDIA_NEXT;
import static android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.view.KeyEvent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = android.app.Application.class)
public class MediaKeyTargetTest {
	private static final String OURS = "our.app";

	private static final class FakePlayer implements MediaKeyTarget.Player {
		final String app;
		int state;
		boolean takes = true;
		RuntimeException dies;
		final List<String> got = new ArrayList<>();

		FakePlayer(String app, int state) {
			this.app = app;
			this.state = state;
		}

		@Override
		public String app() {
			return app;
		}

		@Override
		public int state() {
			return state;
		}

		@Override
		public boolean send(KeyEvent e) {
			if (dies != null) throw dies;
			got.add(e.getAction() + ":" + e.getKeyCode() + ":" + e.getRepeatCount());
			return takes;
		}

		@Override
		public String look() {
			return String.valueOf(state);
		}
	}

	private static KeyEvent key(int action, int code, int repeat) {
		return new KeyEvent(1, 1, action, code, repeat);
	}

	@Test
	public void theOneThatPlaysWinsOverTheOnePausedLast() {
		FakePlayer paused = new FakePlayer("a", STATE_PAUSED), playing = new FakePlayer("b", STATE_PLAYING);
		assertSame(playing, MediaKeyTarget.pick(List.of(paused, playing), OURS));
		assertSame(paused, MediaKeyTarget.pick(List.of(new FakePlayer("c", STATE_STOPPED), paused,
				new FakePlayer("d", STATE_PAUSED)), OURS));
		assertSame(playing, MediaKeyTarget.pick(List.of(new FakePlayer(OURS, STATE_PLAYING), playing), OURS));
		FakePlayer loading = new FakePlayer("e", STATE_BUFFERING);
		assertSame(loading, MediaKeyTarget.pick(List.of(paused, loading), OURS));
		assertNull(MediaKeyTarget.pick(List.of(new FakePlayer(OURS, STATE_PAUSED), new FakePlayer("f", STATE_NONE)), OURS));
	}

	@Test
	public void repeatsAndTheReleaseFollowThePress() {
		MediaKeyTarget t = new MediaKeyTarget();
		FakePlayer first = new FakePlayer("a", STATE_PLAYING), other = new FakePlayer("b", STATE_PLAYING);
		assertEquals(MediaKeyTarget.SENT, t.send(() -> List.of(first), OURS, key(ACTION_DOWN, KEYCODE_MEDIA_NEXT, 0)));
		// Another player came first meanwhile: still the first one's key.
		assertEquals(MediaKeyTarget.SENT, t.send(() -> List.of(other, first), OURS, key(ACTION_DOWN, KEYCODE_MEDIA_NEXT, 1)));
		assertEquals(MediaKeyTarget.NO_PLAYER, t.send(() -> List.of(other), OURS, key(ACTION_UP, KEYCODE_MEDIA_PREVIOUS, 0)));
		assertEquals(MediaKeyTarget.SENT, t.send(() -> List.of(other), OURS, key(ACTION_UP, KEYCODE_MEDIA_NEXT, 0)));
		assertEquals(List.of("0:87:0", "0:87:1", "1:87:0"), first.got);
		// Released: a second release has nobody to go to.
		assertEquals(MediaKeyTarget.NO_PLAYER, t.send(() -> List.of(other), OURS, key(ACTION_UP, KEYCODE_MEDIA_NEXT, 0)));
		assertTrue(other.got.isEmpty());
	}

	@Test
	public void twoKeysHeldAtOnceAreBothReleased() {
		MediaKeyTarget t = new MediaKeyTarget();
		FakePlayer first = new FakePlayer("a", STATE_PLAYING), other = new FakePlayer("b", STATE_PLAYING);
		t.send(() -> List.of(first), OURS, key(ACTION_DOWN, KEYCODE_MEDIA_NEXT, 0));
		t.send(() -> List.of(other), OURS, key(ACTION_DOWN, KEYCODE_MEDIA_PREVIOUS, 0));
		assertEquals(MediaKeyTarget.SENT, t.send(List::of, OURS, key(ACTION_UP, KEYCODE_MEDIA_NEXT, 0)));
		assertEquals(MediaKeyTarget.SENT, t.send(List::of, OURS, key(ACTION_UP, KEYCODE_MEDIA_PREVIOUS, 0)));
		assertEquals(List.of("0:87:0", "1:87:0"), first.got);
		assertEquals(List.of("0:88:0", "1:88:0"), other.got);
	}

	@Test
	public void tellsWhetherThePlayerReacted() {
		MediaKeyTarget t = new MediaKeyTarget();
		assertNull(t.reacted());
		FakePlayer p = new FakePlayer("a", STATE_PLAYING);
		t.send(() -> List.of(p), OURS, key(ACTION_DOWN, KEYCODE_MEDIA_NEXT, 0));
		t.send(() -> List.of(p), OURS, key(ACTION_UP, KEYCODE_MEDIA_NEXT, 0));
		assertEquals(Boolean.FALSE, t.reacted());
		p.state = STATE_BUFFERING;
		assertEquals(Boolean.TRUE, t.reacted());
	}

	@Test
	public void eachFailureHasItsOwnCode() {
		MediaKeyTarget t = new MediaKeyTarget();
		KeyEvent press = key(ACTION_DOWN, KEYCODE_MEDIA_NEXT, 0);
		assertEquals(MediaKeyTarget.NOT_LISTED, t.send(() -> {
			throw new SecurityException("no access");
		}, OURS, press));
		assertEquals(MediaKeyTarget.NO_PLAYER, t.send(List::of, OURS, press));
		FakePlayer p = new FakePlayer("a", STATE_PLAYING);
		p.takes = false;
		assertEquals(MediaKeyTarget.PLAYER_REFUSED, t.send(() -> List.of(p), OURS, press));
		p.dies = new IllegalStateException();
		assertEquals(MediaKeyTarget.FAILED, t.send(() -> List.of(p), OURS, press));
	}
}
