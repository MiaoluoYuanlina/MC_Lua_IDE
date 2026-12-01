package wiki.ica.xiaomiao.mcluaide.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import imgui.ImGui;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges;

/**
 * Tells the server which files this IDE has open (every few seconds) and remembers which files other administrators have open,
 * so the editor can warn before two people edit the same file. Conflicting saves are still caught by the server (see ScriptManager.save).
 */
final class EditPresenceClient {
	/** Another administrator who has a file open. */
	record Viewer(String player, boolean dirty, int cursor, String base) { }
	record File(String kind, String path, boolean dirty) {
		String key() { return kind + ":" + path; }
	}
	record Caret(String key, String source, String saved, int offset) { }
	record RemoteCaret(String player, int offset) { }
	private static final long PRESENCE_INTERVAL = 5_000_000_000L;
	private static final long CARET_INTERVAL = 200_000_000L;
	private static final long CARET_TIMEOUT = 2_000_000_000L;
	private static Map<String, List<Viewer>> others = Map.of();
	private static final LinkedHashMap<String, Projection> projections = new LinkedHashMap<>();
	private static long nextReport, updatedAt, generation;
	private static boolean pending, sentFiles, liveReported;
	private static String colorPlayer = "", colorError = "";
	private static int colorDraft;

	private EditPresenceClient() { }

	static String kind(ImGuiIdeDocument.Kind kind) { return kind.name().toLowerCase(Locale.ROOT); }

	/** Call from the IDE's tick with its open documents. */
	static void tick(Collection<ImGuiIdeDocument> documents, ImGuiIdeDocument active, int cursor) {
		tick(() -> documents.stream().filter(doc -> !doc.binary())
						.map(doc -> new File(kind(doc.kind), doc.path, doc.dirty())).toList(),
				() -> active == null || active.binary() ? null
						: new Caret(kind(active.kind) + ":" + active.path, active.source, active.saved, cursor));
	}

	static void tick(Supplier<List<File>> openFiles, Supplier<Caret> activeCaret) {
		long now = System.nanoTime();
		boolean live = CollaborationClient.enabled();
		if (pending || live == liveReported && now < nextReport || !ScriptManager.isServerAvailable()) return;
		nextReport = now + (live ? CARET_INTERVAL : PRESENCE_INTERVAL);
		liveReported = live;
		JsonArray files = new JsonArray();
		Caret caret = live ? activeCaret.get() : null;
		for (var file : openFiles.get()) {
			if (files.size() >= 64) break;
			JsonObject item = new JsonObject();
			item.addProperty("kind", file.kind());
			item.addProperty("path", file.path());
			item.addProperty("dirty", file.dirty());
			if (caret != null && caret.key().equals(file.key())) {
				Projection projection = projection(caret.key(), caret.source(), caret.saved());
				item.addProperty("base", projection.hash);
				item.addProperty("cursor", projection.toSaved(caret.offset()));
			}
			files.add(item);
		}
		if (files.isEmpty() && !sentFiles) return;
		sentFiles = !files.isEmpty();
		pending = true;
		long requestGeneration = generation;
		JsonObject body = new JsonObject();
		body.add("files", files);
		if (live) body.addProperty("live", true);
		ScriptManager.filePresence(body.toString()).whenComplete((data, error) -> Minecraft.getInstance().execute(() -> {
			if (requestGeneration != generation) return;
			pending = false;
			if (error != null) return;
			receive(data);
		}));
	}

	static void receive(String data) {
		try {
			Map<String, List<Viewer>> next = new HashMap<>();
			for (var element : JsonParser.parseString(data).getAsJsonObject().getAsJsonArray("others")) {
				JsonObject item = element.getAsJsonObject();
				String fileKey = item.get("kind").getAsString() + ":" + item.get("path").getAsString();
				int cursor = item.has("cursor") ? item.get("cursor").getAsInt() : -1;
				String base = item.has("base") ? item.get("base").getAsString() : "";
				next.computeIfAbsent(fileKey, ignored -> new ArrayList<>()).add(new Viewer(
						item.get("player").getAsString(), item.get("dirty").getAsBoolean(), cursor, base));
			}
			others = next;
			updatedAt = System.nanoTime();
		} catch (RuntimeException ignored) { }
	}

	static List<RemoteCaret> carets(String kind, String path, String source, String saved) {
		if (!CollaborationClient.enabled() || System.nanoTime() - updatedAt >= CARET_TIMEOUT) return List.of();
		String key = kind + ":" + path;
		var viewers = others.get(key);
		if (viewers == null || viewers.stream().noneMatch(viewer -> viewer.cursor() >= 0)) return List.of();
		Projection projection = projection(key, source, saved);
		var carets = new ArrayList<RemoteCaret>();
		for (Viewer viewer : viewers) {
			if (viewer.cursor() >= 0 && viewer.cursor() <= saved.length() && projection.hash.equals(viewer.base()))
				carets.add(new RemoteCaret(viewer.player(), projection.fromSaved(viewer.cursor())));
		}
		return carets;
	}

	private static Projection projection(String key, String source, String saved) {
		Projection current = projections.get(key);
		if (current != null && current.source == source && current.saved == saved) return current;
		String hash = current != null && current.saved == saved ? current.hash : LuaTextChanges.hash(saved);
		var projection = new Projection(source, saved, hash);
		projections.put(key, projection);
		while (projections.size() > LuaIdeSession.MAX_DOCUMENTS) projections.pollFirstEntry();
		return projection;
	}

	private static final class Projection {
		final String source, saved, hash;
		private List<LuaTextChanges.Edit> localToSaved, savedToLocal;

		Projection(String source, String saved, String hash) { this.source = source; this.saved = saved; this.hash = hash; }
		int toSaved(int offset) {
			if (localToSaved == null) localToSaved = LuaTextChanges.between(source, saved);
			return LuaTextChanges.mapCursor(localToSaved, Math.clamp(offset, 0, source.length()), saved.length());
		}
		int fromSaved(int offset) {
			if (savedToLocal == null) savedToLocal = LuaTextChanges.between(saved, source);
			int mapped = LuaTextChanges.mapCursor(savedToLocal, offset, source.length());
			return mapped < source.length() && mapped > 0 && Character.isLowSurrogate(source.charAt(mapped)) ? mapped - 1 : mapped;
		}
	}

	static void banner(ImGuiIdeDocument doc, int defaultColor) {
		var viewers = others.getOrDefault(kind(doc.kind) + ":" + doc.path, List.of());
		if (viewers.isEmpty()) return;
		ImGui.textDisabled(LuaUiText.text("也在编辑此文件", "Also editing this file"));
		for (var viewer : viewers) {
			ImGui.sameLine();
			ImGui.pushID(viewer.player());
			int color = CollaborationColors.background(viewer.player(), defaultColor);
			ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, NativeUi.rgba(CollaborationColors.opaque(color)));
			boolean clicked = ImGui.smallButton(viewer.player() + (viewer.dirty() ? "*" : "") + "###collaborator");
			ImGui.popStyleColor();
			if (ImGui.isItemHovered()) ImGui.setTooltip(viewer.dirty()
					? LuaUiText.text("有未保存的改动。点击设置协作颜色。", "Unsaved changes. Click to set collaboration color.")
					: LuaUiText.text("设置协作颜色", "Set collaboration color"));
			if (clicked) {
				colorPlayer = viewer.player();
				colorDraft = color;
				colorError = "";
				ImGui.openPopup("collaborator-color");
			}
			if (ImGui.beginPopup("collaborator-color")) {
				ImGui.textUnformatted(colorPlayer);
				colorDraft = NativeUi.color(LuaUiText.text("改动背景色", "Edit highlight color"), colorDraft);
				if (ImGui.button(LuaUiText.text("应用", "Apply"))) saveColor(colorDraft);
				ImGui.sameLine();
				if (ImGui.button(LuaUiText.text("恢复默认", "Restore default"))) saveColor(null);
				if (!colorError.isEmpty()) ImGui.textWrapped(colorError);
				ImGui.endPopup();
			}
			ImGui.popID();
		}
	}

	private static void saveColor(Integer color) {
		if (CollaborationColors.save(colorPlayer, color)) ImGui.closeCurrentPopup();
		else colorError = LuaUiText.text("无法保存协作颜色", "Could not save collaboration color");
	}

	static void closed() {
		if (sentFiles && ScriptManager.isServerAvailable()) ScriptManager.filePresence("{\"files\":[]}");
		disconnected();
	}

	static void disconnected() {
		generation++;
		others = Map.of();
		projections.clear();
		pending = sentFiles = liveReported = false;
		nextReport = updatedAt = 0;
	}
}
