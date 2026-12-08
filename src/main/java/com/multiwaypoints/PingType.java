package com.multiwaypoints;

/** All marker kinds shown in the wheel. The ordinal is the id sent over the network. */
public enum PingType {
	ENEMY("enemy", 0xFFFF4040),
	HELP("help", 0xFF40C8FF),
	BOX("box", 0xFFC8963C),
	LOOT("loot", 0xFFFFD83C),
	GO("go", 0xFF50E060),
	DANGER("danger", 0xFFFF9A2E),
	BASE("base", 0xFFB060FF),
	WAIT("wait", 0xFFFFFFFF);

	private final String name;
	private final int color;

	PingType(String name, int color) {
		this.name = name;
		this.color = color;
	}

	/** Translation key, see lang files. */
	public String translationKey() {
		return "multiwaypoints.type." + name;
	}

	/** ARGB color. */
	public int color() {
		return color;
	}

	public static PingType byId(int id) {
		PingType[] all = values();
		return id >= 0 && id < all.length ? all[id] : null;
	}
}
