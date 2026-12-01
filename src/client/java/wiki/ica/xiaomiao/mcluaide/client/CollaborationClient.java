package wiki.ica.xiaomiao.mcluaide.client;

import wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration;
import wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Kind;
import wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges;

import java.util.LinkedHashMap;

/** Connection-scoped updates. All access is from the client thread. */
final class CollaborationClient {
	static final long SAVE_INTERVAL = 650_000_000L;
	record Key(Kind kind, String path) { }
	record Update(long revision, LuaCollaboration.Change change, boolean dismissed, long previousOtherAuthor) {
		String authorAfter(long displayedRevision) {
			return dismissed || previousOtherAuthor > displayedRevision ? "" : change.player();
		}
	}
	private static final LinkedHashMap<Key, Update> updates = new LinkedHashMap<>();
	private static Boolean enabled;
	private static long revision, resourceRevision, stateRevision;
	private static int retainedChars;

	private CollaborationClient() { }

	static boolean supported() { return enabled != null; }
	static boolean enabled() { return Boolean.TRUE.equals(enabled); }
	static long revision() { return revision; }
	static long resourceRevision() { return resourceRevision; }
	static long stateRevision() { return stateRevision; }
	static Update latest(Kind kind, String path) { return updates.get(new Key(kind, path)); }
	static Kind kind(ImGuiIdeDocument.Kind kind) { return Kind.valueOf(kind.name()); }

	static void state(boolean state) {
		if (enabled != null && enabled == state) return;
		enabled = state;
		stateRevision++;
		resourceRevision++;
		if (!state) clearUpdates();
	}

	static void receive(LuaCollaboration.Change change) {
		if (!enabled()) return;
		var key = new Key(change.kind(), change.path());
		var previous = updates.remove(key);
		if (previous != null) retainedChars -= previous.change.source().length();
		long previousOtherAuthor = previous == null ? 0 : previous.change.player().equals(change.player())
				? previous.previousOtherAuthor : previous.revision;
		updates.put(key, new Update(++revision, change, false, previousOtherAuthor));
		retainedChars += change.source().length();
		if (change.kind() == Kind.RESOURCEPACK && previous == null) resourceRevision++;
		while (updates.size() > 96 || retainedChars > 16_000_000) {
			var oldest = updates.pollFirstEntry();
			retainedChars -= oldest.getValue().change.source().length();
		}
	}

	static void dismiss(Kind kind, String path, long revision) {
		var key = new Key(kind, path);
		var current = updates.get(key);
		if (current != null && current.revision == revision)
			updates.put(key, new Update(revision, current.change, true, current.previousOtherAuthor));
	}

	static void disconnected() {
		enabled = null;
		stateRevision++;
		clearUpdates();
		resourceRevision++;
	}

	private static void clearUpdates() {
		updates.clear();
		retainedChars = 0;
	}

	static String tooltip(String author) {
		return LuaUiText.text("编辑者：", "Edited by: ") + author + "\n"
				+ LuaUiText.text("按 Esc 清除此提示", "Esc dismisses this highlight");
	}

	/** Three-way merge for disjoint edits. Overlaps stay in the editor for the administrator to resolve. */
	static String merge(String base, String local, String remote) {
		if (local.equals(remote) || base.equals(remote)) return local;
		if (base.equals(local)) return remote;
		var left = LuaTextChanges.between(base, local);
		var right = LuaTextChanges.between(base, remote);
		var result = new StringBuilder(base.length());
		int i = 0, j = 0, copied = 0;
		while (i < left.size() || j < right.size()) {
			var a = i < left.size() ? left.get(i) : null;
			var b = j < right.size() ? right.get(j) : null;
			boolean takeLocal = b == null || a != null && a.oldStart() < b.oldStart();
			if (a != null && b != null && a.oldStart() == b.oldStart()) {
				String replacement = local.substring(a.start(), a.end());
				if (a.oldEnd() != b.oldEnd() || !replacement.equals(remote.substring(b.start(), b.end()))) return null;
				j++;
				takeLocal = true;
			}
			var edit = takeLocal ? a : b;
			if (edit.oldStart() < copied) return null;
			result.append(base, copied, edit.oldStart())
					.append(takeLocal ? local : remote, edit.start(), edit.end());
			copied = edit.oldEnd();
			if (takeLocal) i++; else j++;
		}
		return result.append(base, copied, base.length()).toString();
	}
}
