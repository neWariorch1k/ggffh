package com.multiwaypoints.client;

import java.util.List;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * Draws markers on the HUD by projecting their world position to the screen
 * (no world-renderer hooks, so it survives rendering refactors much better).
 * Markers are visible through walls, like pings in a shooter.
 */
public final class MarkerRenderer {
	private static final int EDGE_MARGIN = 18;

	private MarkerRenderer() {
	}

	public static void extract(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null) {
			return;
		}
		List<ClientMarkers.Marker> markers = ClientMarkers.active();
		if (markers.isEmpty()) {
			return;
		}

		float pt = deltaTracker.getGameTimeDeltaPartialTick(false);
		Vec3 eye = player.getEyePosition(pt);
		double yaw = Math.toRadians(player.getViewYRot(pt));
		double pitch = Math.toRadians(player.getViewXRot(pt));
		double cosP = Math.cos(pitch);
		Vec3 forward = new Vec3(-Math.sin(yaw) * cosP, -Math.sin(pitch), Math.cos(yaw) * cosP);
		Vec3 right = new Vec3(-Math.cos(yaw), 0.0, -Math.sin(yaw));
		Vec3 up = right.cross(forward);

		int w = mc.getWindow().getGuiScaledWidth();
		int h = mc.getWindow().getGuiScaledHeight();
		double fov = mc.options.fov().get();
		double scale = (h / 2.0) / Math.tan(Math.toRadians(fov) / 2.0);
		String dim = ClientCompat.dimensionId(mc);

		for (ClientMarkers.Marker m : markers) {
			if (!m.dim().equals(dim)) {
				continue;
			}
			Vec3 d = m.pos().subtract(eye);
			double cx = d.dot(right);
			double cy = d.dot(up);
			double cz = d.dot(forward);

			double dx;
			double dy;
			if (cz > 0.1) {
				dx = cx / cz * scale;
				dy = -cy / cz * scale;
			} else {
				// behind us: point to the side where it is
				double len = Math.hypot(cx, cy);
				if (len < 1e-6) {
					dx = 0;
					dy = h;
				} else {
					dx = cx / len * 100000.0;
					dy = -cy / len * 100000.0;
				}
			}

			double halfW = w / 2.0 - EDGE_MARGIN;
			double halfH = h / 2.0 - EDGE_MARGIN;
			boolean clamped = false;
			if (Math.abs(dx) > halfW || Math.abs(dy) > halfH) {
				double kx = Math.abs(dx) < 1e-6 ? Double.MAX_VALUE : halfW / Math.abs(dx);
				double ky = Math.abs(dy) < 1e-6 ? Double.MAX_VALUE : halfH / Math.abs(dy);
				double k = Math.min(kx, ky);
				dx *= k;
				dy *= k;
				clamped = true;
			}

			int sx = (int) Math.round(w / 2.0 + dx);
			int sy = (int) Math.round(h / 2.0 + dy);
			drawMarker(g, mc, m, sx, sy, d.length(), clamped);
		}
	}

	private static void drawMarker(GuiGraphicsExtractor g, Minecraft mc, ClientMarkers.Marker m,
			int x, int y, double distance, boolean clamped) {
		int color = m.type().color();

		// 8x8 pixel icon, drawn at 2x with a dark outline
		Icons.draw(g, m.type(), x - 8, y - 8, 2, true);

		if (!clamped) {
			Component name = Component.translatable(m.type().translationKey());
			int nameWidth = mc.font.width(name);
			g.text(mc.font, name, x - nameWidth / 2, y - 21, color, true);
		}
		String info = m.owner() + "  " + Math.round(distance) + "m";
		int infoWidth = mc.font.width(info);
		g.text(mc.font, info, x - infoWidth / 2, y + 11, 0xFFDDDDDD, true);
	}
}
