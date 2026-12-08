package com.multiwaypoints.client;

import com.multiwaypoints.PingType;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/** Radial ping menu: one button per marker type on a ring, send-mode toggle in the middle. */
public class PingWheelScreen extends Screen {
	private static final int BUTTON_W = 84;
	private static final int BUTTON_H = 20;
	private static final int RADIUS_X = 110;
	private static final int RADIUS_Y = 80;

	private final Vec3 target;
	private final int[] buttonX = new int[PingType.values().length];
	private final int[] buttonY = new int[PingType.values().length];

	public PingWheelScreen(Vec3 target) {
		super(Component.translatable("multiwaypoints.wheel.title"));
		this.target = target;
		if (ClientState.party == null) {
			ClientState.toParty = false; // nobody to send to otherwise
		}
	}

	@Override
	protected void init() {
		int cx = this.width / 2;
		int cy = this.height / 2;
		PingType[] types = PingType.values();

		for (int i = 0; i < types.length; i++) {
			double angle = -Math.PI / 2 + i * (2 * Math.PI / types.length);
			int bx = cx + (int) Math.round(Math.cos(angle) * RADIUS_X) - BUTTON_W / 2;
			int by = cy + (int) Math.round(Math.sin(angle) * RADIUS_Y) - BUTTON_H / 2;
			buttonX[i] = bx;
			buttonY[i] = by;
			PingType type = types[i];
			this.addRenderableWidget(Button.builder(Component.translatable(type.translationKey()), b -> choose(type))
					.bounds(bx, by, BUTTON_W, BUTTON_H).build());
		}

		this.addRenderableWidget(Button.builder(modeLabel(), b -> {
			ClientState.toParty = !ClientState.toParty;
			b.setMessage(modeLabel());
		}).bounds(cx - 50, cy - 10, 100, BUTTON_H).build());
	}

	private static Component modeLabel() {
		return Component.translatable(ClientState.toParty
				? "multiwaypoints.wheel.mode_party"
				: "multiwaypoints.wheel.mode_all");
	}

	private void choose(PingType type) {
		String errorKey = null;
		if (!RelayClient.isConnected()) {
			errorKey = "multiwaypoints.relay_offline";
		} else if (ClientState.toParty && ClientState.party == null) {
			errorKey = "multiwaypoints.no_party";
		} else if (!RelayClient.sendPing(type, target, ClientCompat.dimensionId(this.minecraft), ClientState.toParty)) {
			errorKey = "multiwaypoints.relay_offline";
		}
		if (errorKey != null && this.minecraft.player != null) {
			this.minecraft.player.displayClientMessage(Component.translatable(errorKey), true);
		}
		this.onClose();
	}

	private boolean insideButton(int px, int py) {
		for (int i = 0; i < buttonX.length; i++) {
			if (px >= buttonX[i] - 2 && px <= buttonX[i] + BUTTON_W + 2
					&& py >= buttonY[i] - 2 && py <= buttonY[i] + BUTTON_H + 2) {
				return true;
			}
		}
		return false;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);

		int cx = this.width / 2;
		int cy = this.height / 2;

		// the ring that connects the buttons (dots are skipped where a button is)
		for (int deg = 0; deg < 360; deg += 3) {
			double a = Math.toRadians(deg);
			int px = cx + (int) Math.round(Math.cos(a) * RADIUS_X);
			int py = cy + (int) Math.round(Math.sin(a) * RADIUS_Y);
			if (!insideButton(px, py)) {
				graphics.fill(px - 1, py - 1, px + 1, py + 1, 0xA0FFFFFF);
			}
		}

		// pixel icon on each button so types are recognizable at a glance
		PingType[] types = PingType.values();
		for (int i = 0; i < types.length; i++) {
			Icons.draw(graphics, types[i], buttonX[i] + 4, buttonY[i] + 6, 1, true);
		}

		int titleWidth = this.font.width(this.title);
		graphics.text(this.font, this.title, cx - titleWidth / 2, cy - RADIUS_Y - 32, 0xFFFFFFFF, true);
		String coords = Math.round(target.x) + "  " + Math.round(target.y) + "  " + Math.round(target.z);
		graphics.text(this.font, coords, cx - this.font.width(coords) / 2, cy + RADIUS_Y + 24, 0xFFBBBBBB, true);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
