package com.gathin.tvhome;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RemoteBatteryTest {
    @Test
    public void lowAtOrUnderThreshold() {
        assertTrue(RemoteBattery.low(15, 15));
        assertTrue(RemoteBattery.low(3, 15));
        assertFalse(RemoteBattery.low(16, 15));
    }

    @Test
    public void unknownLevelOrSwitchOffNeverShows() {
        assertFalse(RemoteBattery.low(-1, 15));
        assertFalse(RemoteBattery.low(5, 0));
    }
}
