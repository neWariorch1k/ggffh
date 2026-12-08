package com.multiwaypoints.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/** Four-tab manager: Party, Players (invite), Waypoints (delete) and Settings/status. */
public final class PartyScreen extends Screen {
	private enum Tab { PARTY, PLAYERS, WAYPOINTS, SETTINGS }

	private record Label(int x, int y, Component text, int color) {}

	private Tab tab = Tab.PARTY;
	private int page;
	private boolean confirmClear;
	private int left;
	private final List<Label> labels = new ArrayList<>();

	public PartyScreen() {
		super(Component.literal("MultiWaypoints+"));
	}

	/** Called when new data arrives from the relay: rebuilds the widgets in place (no screen flicker). */
	public void refresh() {
		if (this.minecraft == null) {
			return;
		}
		this.clearWidgets();
		this.init();
	}

	private void switchTab(Tab next) {
		tab = next;
		page = 0;
		confirmClear = false;
		RelayClient.requestPartyState();
		refresh();
	}

	// ---------------------------------------------------------------- helpers

	private static Component tr(String key, Object... args) {
		return Component.translatable("multiwaypoints.gui." + key, args);
	}

	private void label(int x, int y, Component text, int color) {
		labels.add(new Label(x, y, text, color));
	}

	private void button(Component text, int x, int y, int w, Runnable action) {
		this.addRenderableWidget(Button.builder(text, b -> action.run()).bounds(x, y, w, 20).build());
	}

	private String myUuid() {
		return this.minecraft != null && this.minecraft.player != null
				? this.minecraft.player.getUUID().toString() : "";
	}

	private boolean isLeader() {
		return ClientState.party != null && ClientState.party.leader().equals(myUuid());
	}

	private int rows(int top, int bottomReserve, int rowHeight) {
		return Math.max(2, (this.height - top - bottomReserve) / rowHeight);
	}

	/** Draws "< page >" buttons when needed and returns {firstIndex, endIndexExclusive} of the current page. */
	private int[] pager(int total, int perPage) {
		int pages = Math.max(1, (total + perPage - 1) / perPage);
		if (page >= pages) {
			page = pages - 1;
		}
		if (page < 0) {
			page = 0;
		}
		if (pages > 1) {
			int y = this.height - 50;
			button(Component.literal("<"), left, y, 20, () -> {
				page = Math.max(0, page - 1);
				refresh();
			});
			button(Component.literal(">"), left + 280, y, 20, () -> {
				page = page + 1;
				refresh();
			});
			label(left + 135, y + 6, tr("page", page + 1, pages), 0xFFBBBBBB);
		}
		return new int[] { page * perPage, Math.min(total, page * perPage + perPage) };
	}

	// ---------------------------------------------------------------- layout

	@Override
	protected void init() {
		labels.clear();
		left = this.width / 2 - 150;

		Tab[] tabs = Tab.values();
		for (int i = 0; i < tabs.length; i++) {
			final Tab selected = tabs[i];
			Component name = tr("tab." + selected.name().toLowerCase(Locale.ROOT));
			Component text = selected == tab ? Component.literal("[ ").append(name).append(Component.literal(" ]")) : name;
			this.addRenderableWidget(Button.builder(text, b -> switchTab(selected))
					.bounds(left + i * 76, 34, 72, 20).build());
		}
		button(tr("refresh"), left + 206, 8, 94, () -> RelayClient.requestPartyState());
		button(tr("close"), this.width / 2 - 45, this.height - 26, 90, () -> this.onClose());

		switch (tab) {
			case PARTY -> buildParty();
			case PLAYERS -> buildPlayers();
			case WAYPOINTS -> buildWaypoints();
			case SETTINGS -> buildSettings();
		}
	}

	private void buildParty() {
		ClientState.Party p = ClientState.party;
		boolean leader = isLeader();
		if (p == null) {
			label(left, 66, tr("no_party"), 0xFFE0E0E0);
			String name = this.minecraft != null && this.minecraft.player != null
					? this.minecraft.player.getName().getString() + "'s party" : "My party";
			button(tr("create"), left, 84, 300, () -> {
				RelayClient.sendPartyCreate(name);
				RelayClient.requestPartyState();
			});
		} else {
			String leaderName = "?";
			for (ClientState.Member m : p.members()) {
				if (m.leader()) {
					leaderName = m.name();
				}
			}
			label(left, 62, tr("party_info", p.name(), p.members().size(), ClientState.MAX_PARTY), 0xFFFFFFFF);
			label(left, 74, tr("leader", leaderName), 0xFFBBBBBB);
			button(tr("leave"), left, 86, leader ? 145 : 300, () -> {
				RelayClient.sendPartyLeave();
				ClientState.party = null;
				ClientMarkers.clearShared();
				refresh();
			});
			if (leader) {
				button(tr("disband"), left + 155, 86, 145, () -> {
					RelayClient.sendPartyDisband();
					ClientState.party = null;
					ClientMarkers.clearShared();
					refresh();
				});
			}
			int[] range = pager(p.members().size(), rows(112, 96, 20));
			for (int i = range[0]; i < range[1]; i++) {
				ClientState.Member m = p.members().get(i);
				int y = 112 + (i - range[0]) * 20;
				label(left + 4, y + 6, Component.literal((m.leader() ? "* " : "- ") + m.name()),
						m.leader() ? 0xFFFFD83C : 0xFFE0E0E0);
				if (leader && !m.leader()) {
					button(tr("promote"), left + 160, y, 68, () -> {
						RelayClient.sendPartyTargetAction("transfer", m.uuid());
						RelayClient.requestPartyState();
					});
					button(tr("kick"), left + 232, y, 68, () -> {
						RelayClient.sendPartyTargetAction("kick", m.uuid());
						RelayClient.requestPartyState();
					});
				}
			}
		}

		List<ClientState.Invite> invites = ClientState.invites;
		if (!invites.isEmpty()) {
			ClientState.Invite inv = invites.get(0);
			label(left, this.height - 92, tr("invite_line", inv.partyName(), inv.fromName(), invites.size() - 1),
					0xFFFFD83C);
			button(tr("accept"), left, this.height - 80, 145, () -> {
				RelayClient.sendPartyRespond(inv.partyId(), true);
				RelayClient.requestPartyState();
			});
			button(tr("reject"), left + 155, this.height - 80, 145, () -> {
				RelayClient.sendPartyRespond(inv.partyId(), false);
				RelayClient.requestPartyState();
			});
		}
	}

	private void buildPlayers() {
		ClientState.Party p = ClientState.party;
		if (p == null) {
			label(left, 66, tr("need_party"), 0xFFE0E0E0);
			return;
		}
		if (!isLeader()) {
			label(left, 66, tr("leader_only"), 0xFFE0E0E0);
			return;
		}
		label(left, 62, tr("players_hint"), 0xFFE0E0E0);
		String me = myUuid();
		List<ClientState.Player> list = new ArrayList<>();
		for (ClientState.Player pl : ClientState.players) {
			if (pl.uuid().equals(me)) {
				continue;
			}
			boolean member = false;
			for (ClientState.Member m : p.members()) {
				if (m.uuid().equals(pl.uuid())) {
					member = true;
				}
			}
			if (!member) {
				list.add(pl);
			}
		}
		if (list.isEmpty()) {
			label(left, 84, tr("no_players"), 0xFFBBBBBB);
			return;
		}
		int[] range = pager(list.size(), rows(80, 60, 22));
		for (int i = range[0]; i < range[1]; i++) {
			ClientState.Player pl = list.get(i);
			button(tr("invite", pl.name()), left, 80 + (i - range[0]) * 22, 300, () -> {
				RelayClient.sendPartyInvite(pl.uuid());
				RelayClient.requestPartyState();
			});
		}
	}

	private void buildWaypoints() {
		ClientState.Party p = ClientState.party;
		if (p == null) {
			label(left, 66, tr("need_party"), 0xFFE0E0E0);
			return;
		}
		List<ClientMarkers.Marker> list = ClientMarkers.sharedMarkers();
		boolean leader = isLeader();
		label(left, 62, tr("markers_hint", list.size()), 0xFFE0E0E0);
		int top = 76;
		if (leader) {
			Component text = confirmClear ? tr("delete_all_confirm") : tr("delete_all");
			button(text, left, 74, 300, () -> {
				if (!confirmClear) {
					confirmClear = true;
					refresh();
					return;
				}
				confirmClear = false;
				RelayClient.clearMarkers();
				ClientMarkers.clearShared();
				refresh();
			});
			top = 100;
		}
		if (list.isEmpty()) {
			label(left, top + 4, tr("no_markers"), 0xFFBBBBBB);
			return;
		}
		String me = myUuid();
		Vec3 here = this.minecraft != null && this.minecraft.player != null ? this.minecraft.player.position() : null;
		int[] range = pager(list.size(), rows(top, 60, 20));
		for (int i = range[0]; i < range[1]; i++) {
			ClientMarkers.Marker m = list.get(i);
			int y = top + (i - range[0]) * 20;
			String dist = here == null ? "" : "  " + Math.round(m.pos().distanceTo(here)) + "m";
			label(left + 4, y + 6,
					Component.translatable(m.type().translationKey()).append(Component.literal(" - " + m.owner() + dist)),
					m.type().color());
			if (leader || m.ownerUuid().equals(me)) {
				button(tr("remove"), left + 240, y, 60, () -> {
					if (RelayClient.removeMarker(m.id())) {
						ClientMarkers.removeShared(m.id());
					}
					refresh();
				});
			}
		}
	}

	private void buildSettings() {
		Config cfg = Config.load();
		boolean connected = RelayClient.isConnected();
		label(left, 66, connected ? tr("status_connected") : tr("status_offline"), connected ? 0xFF50E060 : 0xFFFF4040);
		label(left, 82, tr("relay", cfg.relayUrl), 0xFFE0E0E0);
		label(left, 94, tr("channel", cfg.channel), 0xFFE0E0E0);
		label(left, 112, tr("config_hint"), 0xFFBBBBBB);
		label(left, 124, tr("keys_hint"), 0xFFBBBBBB);
		label(left, 136, tr("keys_hint2"), 0xFFBBBBBB);
		label(left, 148, tr("cmd_hint"), 0xFFBBBBBB);
		button(tr("reconnect"), left, 168, 300, () -> {
			RelayClient.reconnect();
			refresh();
		});
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		super.extractRenderState(g, mouseX, mouseY, delta);
		g.text(this.font, this.title, left, 14, 0xFFFFFFFF, true);
		for (Label l : labels) {
			g.text(this.font, l.text(), l.x(), l.y(), l.color(), true);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
