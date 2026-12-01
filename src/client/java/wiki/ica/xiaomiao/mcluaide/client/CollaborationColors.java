package wiki.ica.xiaomiao.mcluaide.client;

import net.fabricmc.loader.api.FabricLoader;
import java.util.Locale;

/** Local color overrides shared by the editor views. */
final class CollaborationColors {
	private static final class Preferences {
		private static final java.nio.file.Path FILE = FabricLoader.getInstance().getConfigDir()
				.resolve("mc_lua_ide/collaborator-colors.properties");
		private static final java.util.Properties COLORS = LuaIdeSession.readProperties(FILE);
	}

	private CollaborationColors() { }

	static int background(String player, int fallback) {
		String value = Preferences.COLORS.getProperty(key(player));
		if (value == null) return fallback;
		try { return Integer.parseUnsignedInt(value, 16); }
		catch (NumberFormatException ignored) { return fallback; }
	}

	static int opaque(int color) { return color | 0xFF000000; }

	static int cursor(int background) { return opaque(~background & 0xFFFFFF); }

	static boolean save(String player, Integer color) {
		var next = new java.util.Properties();
		next.putAll(Preferences.COLORS);
		if (color == null) next.remove(key(player));
		else next.setProperty(key(player), Integer.toHexString(color));
		if (!LuaIdeSession.writeProperties(Preferences.FILE, next)) return false;
		Preferences.COLORS.clear();
		Preferences.COLORS.putAll(next);
		return true;
	}

	private static String key(String player) { return player.toLowerCase(Locale.ROOT); }
}
