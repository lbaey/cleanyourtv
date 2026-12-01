package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class NowPlayingActivityTest {
    @Test
    public void clockShowsMinutesThenHours() {
        assertEquals("0:00", NowPlayingActivity.clock(0));
        assertEquals("3:38", NowPlayingActivity.clock(218_787));
        assertEquals("1:02:03", NowPlayingActivity.clock(3_723_000));
    }

    @Test
    public void waveGoesThereAndBack() {
        assertEquals(0f, NowPlayingActivity.wave(0f, 45f), 1e-4f);
        assertEquals(1f, NowPlayingActivity.wave(45f, 45f), 1e-4f);
        assertEquals(0f, NowPlayingActivity.wave(90f, 45f), 1e-4f);
    }
}
