package wiki.ica.xiaomiao.mcluaide.network;

import com.google.gson.Gson;

import java.util.List;

/** Shared values for the administrator file browser and bounded binary transfers. */
public final class LuaFileTransfer {
	public static final Gson JSON = new Gson();
	public static final int CHUNK_BYTES = 48 * 1024;
	public static final long MAX_BYTES = 512L * 1024 * 1024;
	public static final int PAGE_SIZE = 128;

	public enum Scope { HOST, LUA, DATAPACK }
	public record Request(Scope scope, String path, int page, String query, long size, String id, String data) {
		public static Request path(Scope scope, String path) {
			return new Request(scope, path, 0, "", 0, "", "");
		}
		public static Request transfer(String id, String data) {
			return new Request(null, "", 0, "", 0, id, data);
		}
	}
	public record Entry(String name, boolean directory, boolean file, long bytes, long modified) { }
	public record Directory(String path, String parent, String home, String separator, List<String> roots,
			List<Entry> entries, int page, boolean more) {
		public String child(Entry entry) { return path + (path.endsWith(separator) ? "" : separator) + entry.name(); }
	}
	public record Transfer(String id, long bytes) { }

	private LuaFileTransfer() { }
}
