package com.multiwaypoints.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/**
 * Calls that moved between Minecraft versions live here, so a fix for a future version
 * only touches this file. (Since 26.2 the current screen lives on Minecraft.gui.)
 */
public final class ClientCompat {
	private ClientCompat() {
	}

	public static Screen currentScreen(Minecraft mc) {
		return mc.gui.screen();
	}

	public static void openScreen(Minecraft mc, Screen screen) {
		mc.gui.setScreen(screen);
	}

	/** Any stable string that identifies the current dimension (only used for equality). */
	public static String dimensionId(Minecraft mc) {
		return mc.level == null ? "" : mc.level.dimension().toString();
	}
}
