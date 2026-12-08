package com.multiwaypoints.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/** config/multiwaypoints.json - re-read when the wheel / party menu opens, no restart needed. */
public final class Config {
	/** wss://... for a hosted relay behind TLS, ws://... for a plain one. */
	public String relayUrl = "ws://localhost:8080";
	/** Everyone on the same relay + channel sees "to all" markers. Use one channel per Minecraft server. */
	public String channel = "global";
	/** Must match RELAY_TOKEN on the relay (leave empty if the relay has no token). */
	public String token = "";

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public static Config load() {
		Path path = FabricLoader.getInstance().getConfigDir().resolve("multiwaypoints.json");
		try {
			if (Files.exists(path)) {
				Config c = GSON.fromJson(Files.readString(path), Config.class);
				if (c != null) {
					return c.sanitized();
				}
			} else {
				Files.writeString(path, GSON.toJson(new Config()));
			}
		} catch (Exception ignored) {
			// broken file -> defaults
		}
		return new Config();
	}

	private Config sanitized() {
		Config d = new Config();
		if (relayUrl == null || relayUrl.isBlank()) relayUrl = d.relayUrl;
		if (channel == null || channel.isBlank()) channel = d.channel;
		if (token == null) token = "";
		relayUrl = relayUrl.trim();
		channel = channel.trim();
		return this;
	}
}
