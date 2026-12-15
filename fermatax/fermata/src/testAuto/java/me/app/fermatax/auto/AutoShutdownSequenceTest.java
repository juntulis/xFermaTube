package me.app.fermatax.auto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class AutoShutdownSequenceTest {
	@Test
	public void participantFailureDoesNotBlockLaterCleanup() {
		List<String> calls = new ArrayList<>();
		List<String> failures = AutoShutdownSequence.run(
				new AutoShutdownSequence.Step("first", () -> calls.add("first")),
				new AutoShutdownSequence.Step("broken", () -> {
					calls.add("broken");
					throw new IllegalStateException("expected");
				}),
				new AutoShutdownSequence.Step("last", () -> calls.add("last")));

		assertEquals(List.of("first", "broken", "last"), calls);
		assertEquals(1, failures.size());
		assertTrue(failures.get(0).startsWith("broken:"));
	}

	@Test
	public void stepsRunInDeclaredOrder() {
		List<String> executed = new ArrayList<>();
		AutoShutdownSequence.run(
				new AutoShutdownSequence.Step("media", () -> executed.add("media")),
				new AutoShutdownSequence.Step("car_display", () -> executed.add("car_display")),
				new AutoShutdownSequence.Step("addons", () -> executed.add("addons")),
				new AutoShutdownSequence.Step("media_service", () -> executed.add("media_service")));

		assertEquals(List.of("media", "car_display", "addons", "media_service"), executed);
	}
}
