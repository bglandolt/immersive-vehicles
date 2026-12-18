package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteRidersTest {

    @Test
    public void firstPacketSnapsThenGlidesInThreeTicks() {
        RemoteRiders r = new RemoteRiders();
        r.receive(new int[]{7}, new float[]{1, 1, 1});
        assertEquals(1, r.tracks().get(7).local().x, 1e-9);
        r.receive(new int[]{7}, new float[]{4, 1, 1});
        r.tick();
        assertEquals(2, r.tracks().get(7).local().x, 1e-6);
        r.tick();
        assertEquals(3, r.tracks().get(7).local().x, 1e-6);
        r.tick();
        assertEquals(4, r.tracks().get(7).local().x, 1e-6);
        r.tick();
        assertEquals(4, r.tracks().get(7).local().x, 1e-6); // stays put after arriving
    }

    @Test
    public void latestPacketReplacesTheRiderList() {
        RemoteRiders r = new RemoteRiders();
        r.receive(new int[]{1, 2}, new float[]{0, 1, 0, 2, 1, 2});
        r.receive(new int[]{2}, new float[]{2, 1, 2});
        assertFalse(r.tracks().containsKey(1));
        assertTrue(r.tracks().containsKey(2));
    }

    @Test
    public void ridersDropAfterTimeout() {
        RemoteRiders r = new RemoteRiders();
        r.receive(new int[]{3}, new float[]{0, 1, 0});
        for (int i = 0; i < RemoteRiders.TIMEOUT_TICKS; i++) assertTrue(r.tick());
        assertFalse(r.tick());
        assertTrue(r.isEmpty());
    }

    @Test
    public void clampKeepsReportsNearTheDeck() {
        Box b = new Box(0, 0, 0, 5, 1, 5);
        Vec3 c = RemoteRiders.clamp(b, new Vec3(100, 50, -30), 2, 4);
        assertEquals(7, c.x, 1e-9);
        assertEquals(5, c.y, 1e-9);
        assertEquals(-2, c.z, 1e-9);
        Vec3 inside = RemoteRiders.clamp(b, new Vec3(2.5, 1, 3), 2, 4);
        assertEquals(2.5, inside.x, 1e-9);
    }
}
