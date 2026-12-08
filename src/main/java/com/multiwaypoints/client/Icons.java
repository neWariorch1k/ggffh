package com.multiwaypoints.client;

import com.multiwaypoints.PingType;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Minecraft-style 8x8 pixel icons drawn with plain rectangles, so no texture files are needed
 * (and nothing depends on the texture-drawing API, which changes between versions).
 * The order must match {@link PingType}.
 */
public final class Icons {
	private static final String[][] BITS = {
		// ENEMY - cross
		{ "X......X", ".X....X.", "..X..X..", "...XX...", "...XX...", "..X..X..", ".X....X.", "X......X" },
		// HELP - exclamation mark
		{ "...XX...", "...XX...", "...XX...", "...XX...", "...XX...", "........", "...XX...", "...XX..." },
		// BOX - crate
		{ "XXXXXXXX", "XX....XX", "X.X..X.X", "X..XX..X", "X..XX..X", "X.X..X.X", "XX....XX", "XXXXXXXX" },
		// LOOT - gem
		{ "..XXXX..", ".X.XX.X.", "XXXXXXXX", ".XXXXXX.", "..XXXX..", "...XX...", "....X...", "........" },
		// GO - arrow down
		{ "...XX...", "...XX...", "...XX...", "XXXXXXXX", ".XXXXXX.", "..XXXX..", "...XX...", "........" },
		// DANGER - warning triangle
		{ "...XX...", "...XX...", "..XXXX..", "..X..X..", ".X.XX.X.", ".X.XX.X.", "XXXXXXXX", "........" },
		// BASE - house
		{ "...XX...", "..XXXX..", ".XXXXXX.", "XXXXXXXX", ".X....X.", ".X.XX.X.", ".X.XX.X.", ".XXXXXX." },
		// WAIT - hourglass
		{ "XXXXXXXX", ".XXXXXX.", "..XXXX..", "...XX...", "...XX...", "..X..X..", ".X.XX.X.", "XXXXXXXX" },
	};

	private Icons() {
	}

	/** Draws the icon with its top-left corner at (x, y); each icon pixel is {@code scale} gui pixels. */
	public static void draw(GuiGraphicsExtractor g, PingType type, int x, int y, int scale, boolean outline) {
		String[] rows = BITS[Math.min(type.ordinal(), BITS.length - 1)];
		if (outline) {
			int[][] offsets = { { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 } };
			for (int[] o : offsets) {
				pass(g, rows, x + o[0], y + o[1], scale, 0xFF000000);
			}
		}
		pass(g, rows, x, y, scale, type.color());
	}

	private static void pass(GuiGraphicsExtractor g, String[] rows, int x, int y, int scale, int color) {
		for (int r = 0; r < rows.length; r++) {
			String row = rows[r];
			for (int c = 0; c < row.length(); c++) {
				if (row.charAt(c) == 'X') {
					g.fill(x + c * scale, y + r * scale, x + (c + 1) * scale, y + (r + 1) * scale, color);
				}
			}
		}
	}
}
