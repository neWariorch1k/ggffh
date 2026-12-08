package com.multiwaypoints.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.multiwaypoints.MultiWaypoints;
import net.fabricmc.api.ClientModInitializer;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public class MultiWaypointsClient implements ClientModInitializer {
	private static KeyMapping openWheelKey;
	private static KeyMapping openPartyKey;
	/** Work queued by a chat command; run on the next tick, after the chat screen has closed itself. */
	private static volatile Consumer<Minecraft> pending;

	@Override
	public void onInitializeClient() {
		Config.load(); // creates config/multiwaypoints.json on first start

		KeyMapping.Category category = KeyMapping.Category.register(
				Identifier.fromNamespaceAndPath(MultiWaypoints.MOD_ID, "main"));
		openWheelKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.multiwaypoints.open_wheel", InputConstants.Type.KEYBOARD, InputConstants.KEY_V, category));
		openPartyKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.multiwaypoints.open_party", InputConstants.Type.KEYBOARD, InputConstants.KEY_P, category));

		// /mwp = party menu, /mwp wheel = ping wheel, /mwp keys = how to change the keys
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
				dispatcher.register(ClientCommands.literal("mwp")
						.executes(ctx -> {
							pending = MultiWaypointsClient::openParty;
							return 1;
						})
						.then(ClientCommands.literal("party").executes(ctx -> {
							pending = MultiWaypointsClient::openParty;
							return 1;
						}))
						.then(ClientCommands.literal("wheel").executes(ctx -> {
							pending = MultiWaypointsClient::openWheel;
							return 1;
						}))
						.then(ClientCommands.literal("keys").executes(ctx -> {
							ctx.getSource().sendFeedback(Component.translatable("multiwaypoints.cmd.keys"));
							return 1;
						}))));

		HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
				Identifier.fromNamespaceAndPath(MultiWaypoints.MOD_ID, "markers"),
				MarkerRenderer::extract);

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			RelayClient.tick(mc);
			if (mc.player == null) {
				ClientMarkers.clear();
				ClientState.reset();
			}
			Consumer<Minecraft> queued = pending;
			if (queued != null) {
				pending = null;
				queued.accept(mc);
			}
			while (openPartyKey.consumeClick()) {
				openParty(mc);
			}
			while (openWheelKey.consumeClick()) {
				openWheel(mc);
			}
		});
	}

	private static void openParty(Minecraft mc) {
		if (mc.player == null || ClientCompat.currentScreen(mc) != null) {
			return;
		}
		RelayClient.reloadIfConfigChanged();
		RelayClient.requestPartyState();
		ClientCompat.openScreen(mc, new PartyScreen());
	}

	private static void openWheel(Minecraft mc) {
		if (mc.player == null || ClientCompat.currentScreen(mc) != null) {
			return;
		}
		Vec3 target = findTarget(mc);
		if (target == null) {
			mc.player.displayClientMessage(Component.translatable("multiwaypoints.no_target"), true);
			return;
		}
		RelayClient.reloadIfConfigChanged();
		ClientCompat.openScreen(mc, new PingWheelScreen(target));
	}

	/** Entity under the crosshair, otherwise the block/fluid the player looks at (up to 256 blocks). */
	private static Vec3 findTarget(Minecraft mc) {
		HitResult current = mc.hitResult;
		if (current instanceof EntityHitResult entityHit) {
			Entity entity = entityHit.getEntity();
			return entity.position().add(0.0, entity.getBbHeight() + 0.5, 0.0);
		}
		HitResult picked = mc.player.pick(256.0, 1.0F, false);
		if (picked.getType() == HitResult.Type.MISS) {
			return null;
		}
		return picked.getLocation().add(0.0, 0.5, 0.0);
	}
}
