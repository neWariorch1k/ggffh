package com.multiwaypoints.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.multiwaypoints.PingType;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/** WebSocket connection to the relay server. Independent of the Minecraft server and its version. */
public final class RelayClient {
	private static final HttpClient HTTP = HttpClient.newHttpClient();
	private static volatile WebSocket socket;
	private static volatile boolean connecting;
	private static volatile long nextAttempt;
	private static volatile String connectedKey = "";
	/** java.net.http.WebSocket allows only ONE pending send, so every send is chained behind the previous one. */
	private static CompletableFuture<Void> sendChain = CompletableFuture.completedFuture(null);

	private RelayClient() {
	}

	public static boolean isConnected() {
		return socket != null;
	}

	/** Called every client tick: connects while in a world, disconnects outside of one. */
	public static void tick(Minecraft mc) {
		boolean inWorld = mc.player != null && mc.level != null;
		if (!inWorld) {
			disconnect();
			return;
		}
		if (socket == null && !connecting && System.currentTimeMillis() >= nextAttempt) {
			connect(mc);
		}
	}

	/** Call when a menu opens: applies edits of config/multiwaypoints.json. */
	public static void reloadIfConfigChanged() {
		if (!key(Config.load()).equals(connectedKey)) {
			disconnect();
			nextAttempt = 0;
		}
	}

	/** Drops the connection; tick() reconnects right away. */
	public static void reconnect() {
		disconnect();
		nextAttempt = 0;
	}

	// ---------------------------------------------------------------- outgoing

	public static boolean sendPing(PingType type, Vec3 pos, String dim, boolean toParty) {
		JsonObject o;
		if (toParty) {
			o = msg("marker");
			o.addProperty("a", "set");
			o.addProperty("id", UUID.randomUUID().toString().substring(0, 12));
		} else {
			o = msg("ping");
			o.addProperty("scope", "all");
		}
		o.addProperty("kind", type.ordinal());
		o.addProperty("x", pos.x);
		o.addProperty("y", pos.y);
		o.addProperty("z", pos.z);
		o.addProperty("dim", dim);
		return send(o);
	}

	public static boolean removeMarker(String id) {
		JsonObject o = msg("marker");
		o.addProperty("a", "remove");
		o.addProperty("id", id);
		return send(o);
	}

	/** Party leader only: removes every party marker at once. */
	public static boolean clearMarkers() {
		JsonObject o = msg("marker");
		o.addProperty("a", "clear");
		return send(o);
	}

	public static boolean sendPartyCreate(String name) {
		JsonObject o = party("create");
		o.addProperty("name", name);
		return send(o);
	}

	public static boolean sendPartyInvite(String playerUuid) {
		return sendPartyTargetAction("invite", playerUuid);
	}

	public static boolean sendPartyRespond(String partyId, boolean accept) {
		JsonObject o = party("respond");
		o.addProperty("partyId", partyId);
		o.addProperty("accept", accept);
		return send(o);
	}

	/** kick / transfer / invite. */
	public static boolean sendPartyTargetAction(String action, String playerUuid) {
		JsonObject o = party(action);
		o.addProperty("target", playerUuid);
		return send(o);
	}

	public static boolean sendPartyLeave() {
		return send(party("leave"));
	}

	public static boolean sendPartyDisband() {
		return send(party("disband"));
	}

	public static boolean requestPartyState() {
		return send(party("list"));
	}

	private static JsonObject msg(String t) {
		JsonObject o = new JsonObject();
		o.addProperty("t", t);
		return o;
	}

	private static JsonObject party(String action) {
		JsonObject o = msg("party");
		o.addProperty("a", action);
		return o;
	}

	private static synchronized boolean send(JsonObject o) {
		WebSocket ws = socket;
		if (ws == null) {
			return false;
		}
		String text = o.toString();
		sendChain = sendChain
				.handle((r, e) -> (Void) null)
				.thenCompose(v -> ws.sendText(text, true))
				.handle((r, e) -> (Void) null);
		return true;
	}

	private static synchronized void resetSendChain() {
		sendChain = CompletableFuture.completedFuture(null);
	}

	// ---------------------------------------------------------------- connection

	private static String key(Config c) {
		return c.relayUrl + "|" + c.channel + "|" + c.token;
	}

	private static void disconnect() {
		WebSocket ws = socket;
		socket = null;
		connecting = false;
		if (ws != null) {
			ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
		}
	}

	private static void connect(Minecraft mc) {
		Config cfg = Config.load();
		connectedKey = key(cfg);
		String name = mc.player.getName().getString();
		String uuid = mc.player.getUUID().toString();
		connecting = true;
		resetSendChain();
		try {
			HTTP.newWebSocketBuilder()
					.connectTimeout(Duration.ofSeconds(8))
					.buildAsync(URI.create(cfg.relayUrl), new Listener(cfg, name, uuid))
					.whenComplete((ws, err) -> {
						if (err != null) {
							connecting = false;
							nextAttempt = System.currentTimeMillis() + 10_000;
						}
					});
		} catch (RuntimeException e) { // bad URL etc.
			connecting = false;
			nextAttempt = System.currentTimeMillis() + 30_000;
		}
	}

	private static void lost(WebSocket ws) {
		if (socket == ws) {
			socket = null;
		}
		connecting = false;
		nextAttempt = Math.max(nextAttempt, System.currentTimeMillis() + 5_000);
	}

	// ---------------------------------------------------------------- incoming

	private static String str(JsonObject o, String k, String def) {
		JsonElement e = o.get(k);
		return e == null || !e.isJsonPrimitive() ? def : e.getAsString();
	}

	private static double dbl(JsonObject o, String k) {
		JsonElement e = o.get(k);
		return e == null || !e.isJsonPrimitive() ? 0.0 : e.getAsDouble();
	}

	private static int intv(JsonObject o, String k, int def) {
		JsonElement e = o.get(k);
		return e == null || !e.isJsonPrimitive() ? def : e.getAsInt();
	}

	private static ClientMarkers.Marker parseShared(JsonObject m) {
		PingType type = PingType.byId(intv(m, "kind", -1));
		if (type == null) {
			return null;
		}
		return new ClientMarkers.Marker(str(m, "id", ""), str(m, "owner", ""), str(m, "ownerName", "?"), type,
				new Vec3(dbl(m, "x"), dbl(m, "y"), dbl(m, "z")), str(m, "dim", ""), Long.MAX_VALUE, true);
	}

	private static void refreshScreen(Minecraft mc) {
		if (ClientCompat.currentScreen(mc) instanceof PartyScreen screen) {
			screen.refresh();
		}
	}

	private static void actionBar(Minecraft mc, Component text) {
		if (mc.player != null) {
			mc.player.displayClientMessage(text, true);
		}
	}

	private static void handle(String text) {
		try {
			JsonObject o = JsonParser.parseString(text).getAsJsonObject();
			String t = str(o, "t", "");
			Minecraft mc = Minecraft.getInstance();
			switch (t) {
				case "ping" -> {
					PingType type = PingType.byId(intv(o, "kind", -1));
					if (type == null) {
						return;
					}
					String owner = str(o, "owner", "?");
					Vec3 pos = new Vec3(dbl(o, "x"), dbl(o, "y"), dbl(o, "z"));
					String dim = str(o, "dim", "");
					mc.execute(() -> ClientMarkers.add(owner, type, pos, dim));
				}
				case "marker_set" -> {
					ClientMarkers.Marker marker = parseShared(o.getAsJsonObject("marker"));
					if (marker != null) {
						mc.execute(() -> {
							ClientMarkers.putShared(marker);
							refreshScreen(mc);
						});
					}
				}
				case "marker_remove" -> {
					String id = str(o, "id", "");
					mc.execute(() -> {
						ClientMarkers.removeShared(id);
						refreshScreen(mc);
					});
				}
				case "marker_clear" -> mc.execute(() -> {
					ClientMarkers.clearShared();
					refreshScreen(mc);
				});
				case "marker_snapshot" -> {
					List<ClientMarkers.Marker> list = new ArrayList<>();
					JsonArray arr = o.getAsJsonArray("markers");
					for (JsonElement e : arr) {
						ClientMarkers.Marker marker = parseShared(e.getAsJsonObject());
						if (marker != null) {
							list.add(marker);
						}
					}
					mc.execute(() -> {
						ClientMarkers.clearShared();
						for (ClientMarkers.Marker marker : list) {
							ClientMarkers.putShared(marker);
						}
						refreshScreen(mc);
					});
				}
				case "party_state" -> {
					ClientState.Party party = null;
					if (o.has("party") && o.get("party").isJsonObject()) {
						JsonObject p = o.getAsJsonObject("party");
						List<ClientState.Member> members = new ArrayList<>();
						for (JsonElement e : p.getAsJsonArray("members")) {
							JsonObject m = e.getAsJsonObject();
							members.add(new ClientState.Member(str(m, "uuid", ""), str(m, "name", "?"),
									m.has("leader") && m.get("leader").getAsBoolean()));
						}
						party = new ClientState.Party(str(p, "id", ""), str(p, "name", "party"), str(p, "leader", ""),
								List.copyOf(members));
					}
					ClientState.Party result = party;
					mc.execute(() -> {
						ClientState.party = result;
						if (result == null) {
							ClientMarkers.clearShared();
						}
						refreshScreen(mc);
					});
				}
				case "invites" -> {
					List<ClientState.Invite> list = new ArrayList<>();
					for (JsonElement e : o.getAsJsonArray("invites")) {
						JsonObject i = e.getAsJsonObject();
						list.add(new ClientState.Invite(str(i, "partyId", ""), str(i, "partyName", "party"),
								str(i, "fromName", "?")));
					}
					List<ClientState.Invite> result = List.copyOf(list);
					mc.execute(() -> {
						ClientState.invites = result;
						refreshScreen(mc);
					});
				}
				case "party_invite" -> {
					JsonObject i = o.getAsJsonObject("invite");
					ClientState.Invite inv = new ClientState.Invite(str(i, "partyId", ""), str(i, "partyName", "party"),
							str(i, "fromName", "?"));
					mc.execute(() -> {
						List<ClientState.Invite> list = new ArrayList<>(ClientState.invites);
						list.removeIf(x -> x.partyId().equals(inv.partyId()));
						list.add(inv);
						ClientState.invites = List.copyOf(list);
						actionBar(mc, Component.translatable("multiwaypoints.msg.invited", inv.fromName(), inv.partyName()));
						refreshScreen(mc);
					});
				}
				case "invite_sent" -> mc.execute(
						() -> actionBar(mc, Component.translatable("multiwaypoints.msg.invite_sent")));
				case "players" -> {
					List<ClientState.Player> list = new ArrayList<>();
					for (JsonElement e : o.getAsJsonArray("players")) {
						JsonObject p = e.getAsJsonObject();
						list.add(new ClientState.Player(str(p, "uuid", ""), str(p, "name", "?")));
					}
					List<ClientState.Player> result = List.copyOf(list);
					mc.execute(() -> {
						ClientState.players = result;
						refreshScreen(mc);
					});
				}
				case "party_removed", "party_disbanded", "party_left" -> mc.execute(() -> {
					ClientState.party = null;
					ClientMarkers.clearShared();
					if (t.equals("party_removed")) {
						actionBar(mc, Component.translatable("multiwaypoints.msg.kicked"));
					}
					refreshScreen(mc);
				});
				case "err" -> {
					String code = str(o, "code", "unknown");
					if (code.equals("bad_auth") || code.equals("not_allowed")) {
						nextAttempt = System.currentTimeMillis() + 60_000;
					}
					mc.execute(() -> actionBar(mc, Component.translatableWithFallback(
							"multiwaypoints.relay.err." + code, "MultiWaypoints+: " + code)));
				}
				default -> {
				}
			}
		} catch (RuntimeException ignored) {
			// malformed message
		}
	}

	private static final class Listener implements WebSocket.Listener {
		private final Config cfg;
		private final String name;
		private final String uuid;
		private final StringBuilder buffer = new StringBuilder();

		Listener(Config cfg, String name, String uuid) {
			this.cfg = cfg;
			this.name = name;
			this.uuid = uuid;
		}

		@Override
		public void onOpen(WebSocket ws) {
			socket = ws;
			connecting = false;
			JsonObject hello = msg("hello");
			hello.addProperty("name", name);
			hello.addProperty("uuid", uuid);
			hello.addProperty("channel", cfg.channel);
			hello.addProperty("token", cfg.token);
			send(hello);
			requestPartyState();
			ws.request(1);
		}

		@Override
		public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
			buffer.append(data);
			if (last) {
				String message = buffer.toString();
				buffer.setLength(0);
				handle(message);
			}
			ws.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
			lost(ws);
			return null;
		}

		@Override
		public void onError(WebSocket ws, Throwable error) {
			lost(ws);
		}
	}
}
