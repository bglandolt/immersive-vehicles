package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.Test;

/**
 * A model part that reaches past its block needs its picture placed by hand: left out, Minecraft
 * works it out from the position, off the edge of the texture, and draws the neighbouring one (a
 * blue strip on top of the captain's wheel).
 */
public class WheelModelTest {
    @Test
    public void partsPastTheBlockPlaceTheirPicture() {
        for (String name : new String[]{"captains_wheel", "captains_wheel_rim", "captains_wheel_stand"}) {
            JsonObject model = new JsonParser().parse(new InputStreamReader(getClass().getResourceAsStream(
                    "/assets/immersivevehicles/models/block/" + name + ".json"), StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement e : model.getAsJsonArray("elements")) {
                JsonObject part = e.getAsJsonObject();
                if (inside(part.getAsJsonArray("from")) && inside(part.getAsJsonArray("to"))) continue;
                for (Map.Entry<String, JsonElement> face : part.getAsJsonObject("faces").entrySet()) {
                    if (face.getKey().equals("up") || face.getKey().equals("down")) continue; // placed by x and z, which are inside
                    JsonArray uv = face.getValue().getAsJsonObject().getAsJsonArray("uv");
                    assertNotNull(name + " " + face.getKey(), uv);
                    assertTrue(name + " " + face.getKey(), inside(uv));
                }
            }
        }
    }

    private static boolean inside(JsonArray a) {
        for (JsonElement v : a) if (v.getAsDouble() < 0 || v.getAsDouble() > 16) return false;
        return true;
    }
}
