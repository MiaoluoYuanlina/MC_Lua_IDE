package wiki.ica.xiaomiao.mcluaide.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import wiki.ica.xiaomiao.mcluaide.network.LuaBreakpoints;
import wiki.ica.xiaomiao.mcluaide.network.LuaProtocol;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Several administrators editing the same workspace: who has which file open (and unsaved), and saves that refuse to overwrite a
 * version the editor never saw. Presence is reported by each IDE every few seconds and forgotten when it stops reporting.
 */
public final class LuaEditPresence {
	/** A file an administrator has open. {@code kind} is lua, datapack or resourcepack. */
	private record Cursor(int offset, String base) { }
	record OpenFile(String kind, String path, boolean dirty, Cursor cursor) {
		String key() { return kind + ":" + path; }
	}
	private record Report(String player, List<OpenFile> files, long at) { }
	private record LastSave(String player, long at) { }

	static final long EXPIRE_MILLIS = 30_000;
	private static final int MAX_FILES = 64;
	/** The prefix of a refused save, so the IDE can offer to reload, compare or overwrite. */
	public static final String CONFLICT = "CONFLICT:";
	private static final Map<UUID, Report> REPORTS = new ConcurrentHashMap<>();
	private static final Map<String, LastSave> LAST_SAVES = new ConcurrentHashMap<>();

	private LuaEditPresence() { }

	/** Body: {"files":[{"kind":"lua","path":"a/b","dirty":true}]}. Returns {"others":[{"player","kind","path","dirty","seconds"}]}. */
	static String report(UUID playerId, String playerName, String body) {
		return report(playerId, playerName, body, false, ignored -> true);
	}

	static String report(UUID playerId, String playerName, String body, boolean collaboration,
			java.util.function.Predicate<UUID> authorized) {
		List<OpenFile> files = new ArrayList<>();
		JsonObject request = body == null || body.isBlank() ? new JsonObject() : JsonParser.parseString(body).getAsJsonObject();
		boolean live = collaboration && request.has("live") && request.get("live").getAsBoolean();
		if (request.has("files")) for (var element : request.getAsJsonArray("files")) {
			if (files.size() >= MAX_FILES) break;
			JsonObject item = element.getAsJsonObject();
			String kind = item.get("kind").getAsString(), path = item.get("path").getAsString();
			if (!kind.matches("lua|datapack|resourcepack") || path.isBlank() || path.length() > 512) continue;
			files.add(new OpenFile(kind, path, item.has("dirty") && item.get("dirty").getAsBoolean(),
					live ? readCursor(item) : null));
		}
		long now = System.currentTimeMillis();
		REPORTS.put(playerId, new Report(playerName, List.copyOf(files), now));
		REPORTS.entrySet().removeIf(entry -> now - entry.getValue().at() > EXPIRE_MILLIS);
		JsonArray others = new JsonArray();
		var requested = new java.util.HashSet<String>();
		for (var file : files) requested.add(file.key());
		REPORTS.forEach((id, report) -> {
			if (id.equals(playerId) || !authorized.test(id)) return;
			for (OpenFile file : report.files()) {
				if (live && !requested.contains(file.key())) continue;
				JsonObject item = new JsonObject();
				item.addProperty("player", report.player()); item.addProperty("kind", file.kind());
				item.addProperty("path", file.path()); item.addProperty("dirty", file.dirty());
				item.addProperty("seconds", (now - report.at()) / 1000);
				if (live && file.cursor() != null && now - report.at() < 2_000) {
					item.addProperty("cursor", file.cursor().offset());
					item.addProperty("base", file.cursor().base());
				}
				others.add(item);
			}
		});
		JsonObject reply = new JsonObject();
		reply.add("others", others);
		return reply.toString();
	}

	private static Cursor readCursor(JsonObject item) {
		if (!item.has("cursor") || !item.has("base")) return null;
		try {
			String base = item.get("base").getAsString();
			long offset = item.get("cursor").getAsLong();
			return offset >= 0 && offset <= LuaProtocol.MAX_SCRIPT_CHARS && base.matches("[0-9a-f]{64}")
					? new Cursor((int) offset, base) : null;
		} catch (RuntimeException ignored) { return null; }
	}

	static void disconnected(UUID playerId) { REPORTS.remove(playerId); }

	/** Remembers who saved a script last (also MCP and plain saves), for the conflict message. */
	static void saved(String name, String player) { LAST_SAVES.put(name, new LastSave(player, System.currentTimeMillis())); }

	/**
	 * Body: {"base":"sha256 of the version the editor started from, empty for a new file","source":"..."}. Saves when the file on
	 * disk is still that version; otherwise throws a message starting with {@link #CONFLICT}.
	 */
	static String saveChecked(String name, String playerName, String body) throws IOException {
		return saveChecked(name, playerName, body, ServerScriptManager::readIfPresent, ServerScriptManager::save);
	}

	interface Reader { String read(String name) throws IOException; }
	interface Writer { void write(String name, String source) throws IOException; }

	/** As above with the storage passed in (the smoke test uses a map). */
	static String saveChecked(String name, String playerName, String body, Reader reader, Writer writer) throws IOException {
		JsonObject request = JsonParser.parseString(body).getAsJsonObject();
		String base = request.has("base") ? request.get("base").getAsString() : "";
		String source = request.get("source").getAsString();
		synchronized (LuaEditPresence.class) {
			String current = reader.read(name);
			String currentHash = current.isEmpty() ? "" : LuaBreakpoints.hash(current);
			boolean unchanged = currentHash.equals(base) || current.equals(source);
			if (!unchanged) {
				LastSave last = LAST_SAVES.get(name);
				String who = last == null ? "" : last.player() + "，" + Math.max(0, (System.currentTimeMillis() - last.at()) / 1000) + " 秒前";
				throw new IllegalStateException(CONFLICT + "此文件在你打开后已被修改" + (who.isEmpty() ? "" : "（" + who + "）") + "，保存已取消");
			}
			writer.write(name, source);
			saved(name, playerName);
		}
		return source;
	}
}
