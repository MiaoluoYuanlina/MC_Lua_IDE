package wiki.ica.xiaomiao.mcluaide.client;

import imgui.ImGui;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiPopupFlags;
import imgui.flag.ImGuiSelectableFlags;
import imgui.flag.ImGuiTableFlags;
import imgui.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Locale;

import static wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer.*;

final class ServerFileManagerPanel {
	static final String ID = "NATIVE_SERVER_FILES";
	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
			.withZone(ZoneId.systemDefault());
	private final ImString address = new ImString(4097);
	private final ImString search = new ImString(257);
	private final ArrayList<String> history = new ArrayList<>();
	private int historyIndex = -1;
	private Directory directory;
	private String selected = "";
	private String status = "";
	private boolean loaded;
	private boolean loading;
	private ClientPacketListener connection;
	private final FileDocumentsPanel documents;
	private final FileManagerActions actions = new FileManagerActions(this::setStatus, this::refresh);
	private final ImString rename = new ImString(512);
	private String renamePath = "";
	private boolean renamePending;

	ServerFileManagerPanel(FileDocumentsPanel documents) { this.documents = documents; }

	void draw() {
		var activeConnection = Minecraft.getInstance().getConnection();
		if (connection != activeConnection) {
			connection = activeConnection;
			loaded = loading = false;
			directory = null;
			history.clear();
			historyIndex = -1;
			selected = status = "";
			address.set("");
			search.set("");
		}
		if (!loaded) {
			loaded = true;
			load("", 0, "", -1, true);
		}
		toolbar();
		if (directory == null) {
			ImGui.textWrapped(status);
			return;
		}
		ImGui.beginChild("places", 140, -48, true);
		if (ImGui.selectable(text("服务器目录", "Server directory"), directory.path().equals(directory.home())))
			navigate(directory.home());
		ImGui.separator();
		ImGui.textDisabled(text("磁盘和挂载点", "Drives and mounts"));
		for (String root : directory.roots()) {
			if (ImGui.selectable(root, directory.path().equals(root))) navigate(root);
		}
		ImGui.endChild();
		ImGui.sameLine();
		ImGui.beginChild("entries", 0, -48, true);
		entries();
		if (ImGui.beginPopupContextWindow("directory-menu", 1 | ImGuiPopupFlags.NoOpenOverItems)) {
			if (ImGui.menuItem(text("上传文件…", "Upload file…"))) upload(directory.path());
			if (ImGui.menuItem(text("粘贴", "Paste"), fileShortcut("V"))) actions.paste(connection, directory.path());
			if (SystemFileClipboard.mac() && ImGui.menuItem(text("移动到这里", "Move Here"), "Option+Cmd+V"))
				actions.paste(connection, directory.path(), true);
			if (ImGui.menuItem(text("刷新", "Refresh"))) refresh();
			ImGui.endPopup();
		}
		ImGui.endChild();
		pagination();
		ImGui.textWrapped(status);
		drawRename();
	}

	private void toolbar() {
		if (button("‹", text("后退", "Back"), historyIndex > 0)) travel(historyIndex - 1);
		ImGui.sameLine();
		if (button("›", text("前进", "Forward"), historyIndex + 1 < history.size())) travel(historyIndex + 1);
		ImGui.sameLine();
		if (button("↑", text("上一级", "Up"), directory != null && !directory.parent().isEmpty())) navigate(directory.parent());
		ImGui.sameLine();
		if (button("↻", text("刷新", "Refresh"), true)) refresh();
		ImGui.sameLine();
		ImGui.setNextItemWidth(-1);
		if (ImGui.inputTextWithHint("##address", text("服务器绝对路径", "Absolute server path"), address,
				ImGuiInputTextFlags.EnterReturnsTrue)) navigate(address.get());
		if (directory == null) return;
		if (ImGui.button(text("上传文件…", "Upload file…"))) upload(directory.path());
		ImGui.sameLine();
		if (ImGui.button(text("系统文件管理器", "System File Manager"))) actions.explorer(directory.path());
		ImGui.sameLine();
		ImGui.setNextItemWidth(-1);
		if (ImGui.inputTextWithHint("##search", text("筛选文件名，按 Enter", "Filter by name, then press Enter"), search,
				ImGuiInputTextFlags.EnterReturnsTrue)) load(directory.path(), 0, search.get(), historyIndex, false);
	}

	private void entries() {
		if (!ImGui.beginTable("listing", 4, ImGuiTableFlags.RowBg | ImGuiTableFlags.Resizable
				| ImGuiTableFlags.BordersInnerV | ImGuiTableFlags.ScrollY)) return;
		ImGui.tableSetupColumn(text("名称", "Name"));
		ImGui.tableSetupColumn(text("修改日期", "Date modified"));
		ImGui.tableSetupColumn(text("类型", "Type"));
		ImGui.tableSetupColumn(text("大小", "Size"));
		ImGui.tableSetupScrollFreeze(0, 1);
		ImGui.tableHeadersRow();
		for (Entry entry : directory.entries()) {
			String path = directory.child(entry);
			ImGui.pushID(path);
			ImGui.tableNextRow();
			ImGui.tableSetColumnIndex(0);
			String name = entry.name().replace("##", "#\u200b#").replace('\n', ' ').replace('\r', ' ');
			String label = (entry.directory() ? "▸ " : "") + name + "###entry";
			if (ImGui.selectable(label, selected.equals(path),
					ImGuiSelectableFlags.SpanAllColumns | ImGuiSelectableFlags.AllowDoubleClick)) {
				selected = path;
				if (ImGui.isMouseDoubleClicked(0)) open(entry, path);
			}
			if (ImGui.beginPopupContextItem("file-menu")) {
				selected = path;
				if ((entry.directory() || entry.file()) && ImGui.menuItem(text("打开", "Open"), "Enter")) open(entry, path);
				if (entry.file() && ImGui.menuItem(text("打开方式…", "Open with…")))
					documents.open(connection, path, entry.name(), true);
				ImGui.separator();
				if (entry.directory() || entry.file()) {
					if (ImGui.menuItem(text("复制", "Copy"), fileShortcut("C"))) copy(entry, path, false);
					if (ImGui.menuItem(text("剪切", "Cut"), fileShortcut("X"))) copy(entry, path, true);
					if (ImGui.menuItem(text("重命名…", "Rename…"), "F2")) beginRename(entry, path);
				}
				if (ImGui.menuItem(text("粘贴", "Paste"), fileShortcut("V"))) actions.paste(connection, entry.directory() ? path : directory.path());
				if (SystemFileClipboard.mac() && ImGui.menuItem(text("移动到这里", "Move Here"), "Option+Cmd+V"))
					actions.paste(connection, entry.directory() ? path : directory.path(), true);
				ImGui.separator();
				if (ImGui.menuItem(text("上传文件…", "Upload file…"))) upload(entry.directory() ? path : directory.path());
				if (entry.file() && ImGui.menuItem(text("下载文件…", "Download file…")))
					IdeFileTransfers.download(Scope.HOST, path, entry.name(), this::setStatus);
				ImGui.endPopup();
			}
			ImGui.tableSetColumnIndex(1);
			ImGui.textUnformatted(DATE.format(Instant.ofEpochMilli(entry.modified())));
			ImGui.tableSetColumnIndex(2);
			ImGui.textUnformatted(entry.directory() ? text("文件夹", "Folder") : entry.file() ? text("文件", "File") : text("其他", "Other"));
			ImGui.tableSetColumnIndex(3);
			if (entry.file()) ImGui.textUnformatted(size(entry.bytes()));
			ImGui.popID();
		}
		ImGui.endTable();
	}

	private void pagination() {
		if (button("«", text("上一页", "Previous page"), directory.page() > 0)) changePage(-1);
		ImGui.sameLine();
		ImGui.textUnformatted(Integer.toString(directory.page() + 1));
		ImGui.sameLine();
		if (button("»", text("下一页", "Next page"), directory.more())) changePage(1);
		if (actions.canFinishCut(connection)) {
			ImGui.sameLine();
			if (ImGui.smallButton(text("完成系统剪切…", "Complete system cut…"))) actions.finishCut(connection);
		}
	}

	boolean key(KeyEvent event) {
		if (directory == null) return false;
		int key = event.key();
		if (key == GLFW.GLFW_KEY_F5) { refresh(); return true; }
		if (ImGui.getIO().getWantTextInput()) return false;
		boolean command = (event.modifiers() & GLFW.GLFW_MOD_SUPER) != 0 && SystemFileClipboard.mac();
		boolean shortcut = command || event.hasControlDown();
		if (shortcut && key == GLFW.GLFW_KEY_V) {
			actions.paste(connection, directory.path(), command && (event.modifiers() & GLFW.GLFW_MOD_ALT) != 0);
			return true;
		}
		for (Entry entry : directory.entries()) {
			if (!directory.child(entry).equals(selected) || !entry.directory() && !entry.file()) continue;
			if (shortcut && (key == GLFW.GLFW_KEY_C || key == GLFW.GLFW_KEY_X)) {
				copy(entry, selected, key == GLFW.GLFW_KEY_X); return true;
			}
			if (key == GLFW.GLFW_KEY_F2) { beginRename(entry, selected); return true; }
			if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { open(entry, selected); return true; }
		}
		return false;
	}

	private static String fileShortcut(String key) { return (SystemFileClipboard.mac() ? "Cmd+" : "Ctrl+") + key; }

	private void open(Entry entry, String path) {
		if (entry.directory()) navigate(path);
		else if (entry.file()) documents.open(connection, path, entry.name(), false);
	}

	private void copy(Entry entry, String path, boolean cut) {
		actions.copy(connection, path, entry.name(), entry.directory(), cut);
	}

	private void beginRename(Entry entry, String path) {
		rename.set(entry.name());
		renamePath = path;
		renamePending = true;
	}

	private void drawRename() {
		boolean focus = renamePending;
		if (renamePending) { ImGui.openPopup("rename-file"); renamePending = false; }
		if (!ImGui.beginPopup("rename-file")) return;
		if (focus) ImGui.setKeyboardFocusHere();
		boolean submit = ImGui.inputText("##rename", rename, ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll);
		if (ImGui.button(text("重命名", "Rename")) || submit) {
			actions.rename(connection, renamePath, rename.get());
			ImGui.closeCurrentPopup();
		}
		ImGui.sameLine();
		if (ImGui.button(text("取消", "Cancel"))) ImGui.closeCurrentPopup();
		ImGui.endPopup();
	}

	private void changePage(int step) {
		load(directory.path(), directory.page() + step, search.get(), historyIndex, false);
	}

	private boolean button(String label, String hint, boolean enabled) {
		ImGui.beginDisabled(loading || !enabled);
		boolean clicked = ImGui.button(label);
		ImGui.endDisabled();
		NativeUi.hint(hint);
		return clicked;
	}

	private void upload(String path) {
		IdeFileTransfers.upload(Scope.HOST, path, this::setStatus, () -> {
			if (directory != null && directory.path().equals(path)) refresh();
		});
	}

	private void refresh() {
		load(directory == null ? "" : directory.path(), directory == null ? 0 : directory.page(),
				search.get(), historyIndex, directory == null);
	}

	private void travel(int index) {
		load(history.get(index), 0, "", index, false);
	}

	private void navigate(String path) { load(path, 0, "", -1, true); }

	private void load(String path, int page, String query, int destinationIndex, boolean remember) {
		if (loading) return;
		loading = true;
		setStatus(text("正在读取目录…", "Reading directory…"));
		var client = Minecraft.getInstance();
		var requestedConnection = client.getConnection();
		var request = new Request(Scope.HOST, path, page, query, 0, "", "");
		ScriptManager.fileTransfer(requestedConnection, "list", request)
				.thenApply(body -> JSON.fromJson(body, Directory.class))
				.whenComplete((result, error) -> client.execute(() -> {
					if (requestedConnection != client.getConnection()) return;
					loading = false;
					if (error != null || result == null) {
						Throwable cause = error != null && error.getCause() != null ? error.getCause() : error;
						setStatus(cause == null ? text("目录响应无效", "Invalid directory response") : cause.getMessage());
						return;
					}
					if (directory == null || !directory.path().equals(result.path())) selected = "";
					directory = result;
					address.set(result.path());
					search.set(query);
					if (remember) remember(result.path());
					else historyIndex = destinationIndex;
					setStatus("");
				}));
	}

	private void remember(String path) {
		if (historyIndex >= 0 && history.get(historyIndex).equals(path)) return;
		history.subList(historyIndex + 1, history.size()).clear();
		history.add(path);
		if (history.size() > 100) history.removeFirst();
		historyIndex = history.size() - 1;
	}

	private void setStatus(String value) { status = value == null ? "" : value; }
	private static String text(String zh, String en) { return LuaUiText.text(zh, en); }

	private static String size(long bytes) {
		if (bytes < 1024) return bytes + " B";
		if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024d);
		if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024d * 1024));
		return String.format(Locale.ROOT, "%.1f GiB", bytes / (1024d * 1024 * 1024));
	}
}
