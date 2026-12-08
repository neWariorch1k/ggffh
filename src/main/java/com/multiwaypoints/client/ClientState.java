package com.multiwaypoints.client;

import java.util.List;

/** Client-side view of authoritative relay state. Updated only on the client thread. */
public final class ClientState {
	public static final int MAX_PARTY = 30;

	/** true = wheel sends to the party, false = to everybody in the channel. */
	public static volatile boolean toParty = false;
	public static volatile Party party;
	public static volatile List<Invite> invites = List.of();
	public static volatile List<Player> players = List.of();

	public record Player(String uuid, String name) {}
	public record Member(String uuid, String name, boolean leader) {}
	public record Invite(String partyId, String partyName, String fromName) {}
	public record Party(String id, String name, String leader, List<Member> members) {}

	private ClientState() {}

	public static void reset() {
		party = null;
		invites = List.of();
		players = List.of();
	}
}
