package com.multiwaypoints.client;

import com.multiwaypoints.PingType;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/** Markers currently known to this client. Only touched from the client thread. */
public final class ClientMarkers {
	/** Transient pings ("to everyone") disappear after this long. */
	public static final long LIFETIME_MS = 30_000;
	public static final int MAX_PER_OWNER = 3;

	/** shared = party marker kept by the relay (has id + ownerUuid); otherwise a transient ping. */
	public record Marker(String id, String ownerUuid, String owner, PingType type, Vec3 pos, String dim,
			long expiresAt, boolean shared) {}

	private static final List<Marker> MARKERS = new ArrayList<>();

	private ClientMarkers() {}

	public static void add(String owner, PingType type, Vec3 pos, String dim) {
		prune();
		MARKERS.add(new Marker("", "", owner, type, pos, dim, System.currentTimeMillis() + LIFETIME_MS, false));
		int count = 0;
		for (int i = MARKERS.size() - 1; i >= 0; i--) {
			Marker m = MARKERS.get(i);
			if (!m.shared() && m.owner().equals(owner) && ++count > MAX_PER_OWNER) {
				MARKERS.remove(i);
			}
		}
	}

	public static void putShared(Marker marker) {
		removeShared(marker.id());
		MARKERS.add(marker);
	}

	public static void removeShared(String id) {
		MARKERS.removeIf(m -> m.shared() && m.id().equals(id));
	}

	public static void clearShared() {
		MARKERS.removeIf(Marker::shared);
	}

	public static List<Marker> sharedMarkers() {
		List<Marker> out = new ArrayList<>();
		for (Marker m : MARKERS) {
			if (m.shared()) out.add(m);
		}
		return out;
	}

	public static List<Marker> active() {
		prune();
		return MARKERS;
	}

	public static void clear() {
		MARKERS.clear();
	}

	private static void prune() {
		long now = System.currentTimeMillis();
		MARKERS.removeIf(m -> !m.shared() && m.expiresAt() <= now);
	}
}
