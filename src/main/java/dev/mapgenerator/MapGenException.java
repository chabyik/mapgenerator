package dev.mapgenerator;

/**
 * A user-facing failure. {@code code} maps to the translation key {@code mapgenerator.error.<code>} in game and
 * to a message in the web UI.
 */
public final class MapGenException extends RuntimeException {
	private final String code;
	private final int httpStatus;

	public MapGenException(String code, int httpStatus, String message) {
		super(message);
		this.code = code;
		this.httpStatus = httpStatus;
	}

	public String code() {
		return code;
	}

	public int httpStatus() {
		return httpStatus;
	}
}
