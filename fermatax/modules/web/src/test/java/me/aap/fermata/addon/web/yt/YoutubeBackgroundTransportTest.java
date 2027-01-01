package me.aap.fermata.addon.web.yt;

import static org.junit.Assert.*;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import me.aap.fermata.auto.AutomotiveConnectionState;
import me.aap.fermata.auto.AutomotiveNavigationController;
import me.aap.fermata.auto.AutomotiveNavigationController.Navigator;
import me.aap.fermata.auto.AutomotiveNavigationController.OpenResult;
import me.aap.fermata.auto.OpenOnCarMediaRouting.Admission;
import me.aap.fermata.media.lib.MediaLib.PlayableItem;
import me.aap.fermata.media.service.MediaSessionCallback;
import me.aap.fermata.media.service.VideoOutputCoordinator;
import me.aap.fermata.ui.policy.RuntimeHostMode;
import me.aap.utils.async.Completed;

/**
 * Android Auto pauses the app while Waze is in front (also with the app in the mini player or in
 * split screen). The video goes on, so next / previous must still reach its page.
 */
public class YoutubeBackgroundTransportTest {
	private final AutomotiveConnectionState connection = AutomotiveConnectionState.get();
	private final AutomotiveNavigationController controller = AutomotiveNavigationController.get();
	private final Navigator car = (id, guard) -> Completed.completed(OpenResult.OPENED);
	private final PlayableItem next = item(true);
	private final PlayableItem prev = item(true);
	private YoutubeSessionEngine session;
	private Host page;

	@Before
	public void playOnTheCarScreen() throws Exception {
		connection.connectionChanged(true);
		controller.register(car);
		Admission admission = new Admission(RuntimeHostMode.AA_PROJECTION, () -> true);
		assertTrue(admission.commit());
		VideoOutputCoordinator output = new VideoOutputCoordinator();
		field(output, "admission", admission);
		output.selectHost(admission.target(), admission::canAttach,
				admission.hostRegistrationGeneration());
		MediaSessionCallback callback = allocate(MediaSessionCallback.class);
		field(callback, "videoOutput", output);
		session = new YoutubeSessionEngine(null, new YoutubeRuntime(null), callback, null);
		page = allocate(Host.class);
		page.commands = new ArrayList<>();
		assertTrue(session.attach(page, false));
	}

	@After
	public void disconnect() {
		controller.unregister(car);
		connection.connectionChanged(false);
	}

	@Test
	public void nextAndPreviousReachThePageWithTheAppInFront() {
		session.prepare(next);
		session.prepare(prev);
		assertEquals(List.of(next, prev), page.commands);
	}

	@Test
	public void nextAndPreviousReachThePageWithWazeInFront() {
		controller.suspend(car);
		session.prepare(next);
		session.prepare(prev);
		assertEquals(List.of(next, prev), page.commands);
	}

	@Test
	public void aNewVideoStillWaitsForTheAppToComeBack() {
		controller.suspend(car);
		session.prepare(item(false));
		assertTrue(page.commands.isEmpty());
		assertNull(session.getSource());
		assertTrue(session.owns(page));
	}

	@Test
	public void aReplacedCarScreenGetsNoCommands() {
		controller.unregister(car);
		session.prepare(next);
		assertTrue(page.commands.isEmpty());
	}

	@Test
	public void aCommandWithoutAPageOpensNothingBehindWaze() throws Exception {
		field(session, "delegate", null);
		controller.suspend(car);
		session.prepare(next);
		assertTrue(page.commands.isEmpty());
		assertFalse(session.owns(page));
	}

	private static PlayableItem item(boolean transport) {
		return (PlayableItem) Proxy.newProxyInstance(
				YoutubeBackgroundTransportTest.class.getClassLoader(), new Class[]{PlayableItem.class},
				(proxy, method, args) -> switch (method.getName()) {
					case "isPlaybackTransportCommand" -> transport;
					case "equals" -> proxy == args[0];
					case "hashCode" -> System.identityHashCode(proxy);
					case "toString" -> transport ? "command" : "video";
					default -> null;
				});
	}

	private static final class Host extends YoutubeMediaEngine {
		List<PlayableItem> commands;

		Host() {
			super(null, null);
		}

		@Override
		boolean belongsTo(YoutubeAddon addon) {
			return true;
		}

		@Override
		boolean carHost() {
			return true;
		}

		@Override
		public void prepare(PlayableItem item) {
			commands.add(item);
		}
	}

	private static void field(Object target, String name, Object value) throws Exception {
		Field field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	@SuppressWarnings("unchecked")
	private static <T> T allocate(Class<T> type) throws Exception {
		Class<?> unsafe = Class.forName("sun.misc.Unsafe");
		Field field = unsafe.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		return (T) unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), type);
	}
}
