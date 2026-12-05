package moe.feng.wheelplay.projection.desktop

import org.junit.Assert.*
import org.junit.Test

class DesktopIdleTrackerTest {
    @Test fun transientLaunchAndBackTransitionsDoNotShowThePicker() {
        val tracker = DesktopIdleTracker()
        assertFalse(tracker.update(true, 0))
        assertFalse(tracker.update(false, 100))
        assertFalse(tracker.update(false, 499))
        assertFalse(tracker.update(true, 500))
        assertFalse(tracker.update(false, 700))
        assertTrue(tracker.update(false, 1100))
        assertTrue(tracker.update(false, 5000))
        assertFalse(tracker.update(true, 5100))
    }
    @Test fun unknownVisibilityCannotBeTreatedAsAnEmptyDisplay() {
        val tracker = DesktopIdleTracker()
        assertFalse(tracker.update(false, 100))
        assertFalse(tracker.update(null, 500))
        assertFalse(tracker.update(false, 1000))
        assertTrue(tracker.update(false, 1400))
        assertFalse(tracker.update(null, 1500))
    }
}
