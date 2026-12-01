package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class NowPlayingTest {
    @Test
    public void labelJoinsTitleAndArtist() {
        assertEquals("Stuck in It · Mika Oki", NowPlaying.label("Stuck in It", "Mika Oki"));
    }

    @Test
    public void labelDropsMissingOrRepeatedArtist() {
        assertEquals("Stuck in It", NowPlaying.label("Stuck in It", null));
        assertEquals("Stuck in It", NowPlaying.label("Stuck in It", "  "));
        assertEquals("Stuck in It", NowPlaying.label("Stuck in It", "stuck in it"));
    }

    @Test
    public void labelFallsBackToArtist() {
        assertEquals("Mika Oki", NowPlaying.label(null, "Mika Oki"));
    }
}
