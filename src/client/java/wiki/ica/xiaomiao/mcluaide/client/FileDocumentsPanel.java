package wiki.ica.xiaomiao.mcluaide.client;

import imgui.ImGui;
import imgui.extension.texteditor.TextEditor;
import imgui.extension.texteditor.TextEditorLanguage;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiTabItemFlags;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.lwjgl.glfw.GLFW;
import wiki.ica.xiaomiao.mcluaide.network.ManagedFiles;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static wiki.ica.xiaomiao.mcluaide.client.FileDocumentFormats.*;
import static wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer.Scope;
import static wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Kind.HOST;

final class FileDocumentsPanel implements AutoCloseable {
	static final String ID = "NATIVE_FILE_EDITOR";
	private final Map<String, Document> documents = new LinkedHashMap<>();
	private final Runnable show;
	private final FileMediaPreview media = new FileMediaPreview();
	private final FileVideoPreview video = new FileVideoPreview();
	private final ExecutorService jobs = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("mc-lua-file-editor").factory());
	private Document active, select, closePending;
	private Document collaborationHovered;
	private boolean closed;
	private long collaborationStateRevision = -1;
	private String status = "";

	FileDocumentsPanel(Runnable show) { this.show = show; }

	void open(ClientPacketListener connection, String path, String name, boolean choose) {
		if (closed) return;
		show.run();
		var old = documents.get(path);
		if (old != null) { select = old; old.choose |= choose; return; }
		if (documents.size() >= 16) { status = "请先关闭部分文件标签"; return; }
		var document = new Document(connection, path, name);
		document.choose = choose || kind(name) == Kind.UNKNOWN;
		documents.put(path, document);
		select = document;
		prepare(document, () -> {
			Path root = Files.createDirectories(Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath()
					.resolve("mc-lua-ide-transfers"));
			Path directory = Files.createTempDirectory(root, "document-");
			Path file = ManagedFiles.child(directory, name);
			try {
				IdeFileTransfers.fetchFile(connection, Scope.HOST, path, file, ignored -> { });
				return new Download(file, ManagedFiles.hash(file));
			} catch (Exception error) {
				ManagedFiles.deleteStaging(directory);
				throw error;
			}
		}, result -> {
			document.local = result.file();
			document.hash = result.hash();
			if (document.choose) return;
			openAs(document, kind(name), null);
		});
	}

	void beginFrame() { collaborationHovered = null; }

	boolean dismissCollaboration() {
		if (collaborationHovered == null || collaborationHovered.collaborationHighlight == null) return false;
		CollaborationClient.dismiss(HOST, collaborationHovered.path, collaborationHovered.collaborationRevision);
		collaborationHovered.collaborationHighlight = null;
		collaborationHovered = null;
		return true;
	}

	void draw(LuaPersonalizationSettings personalization) {
		if (documents.isEmpty()) { ImGui.textDisabled(status.isEmpty() ? "在服务器文件管理器中双击文件打开" : status); return; }
		if (!status.isEmpty()) ImGui.textWrapped(status);
		if (ImGui.beginTabBar("managed-file-tabs")) {
			for (Document document : List.copyOf(documents.values())) {
				var open = new ImBoolean(true);
				int flags = document.dirty() ? ImGuiTabItemFlags.UnsavedDocument : 0;
				if (select == document) flags |= ImGuiTabItemFlags.SetSelected;
				if (ImGui.beginTabItem(document.name.replace("##", "#\u200b#") + "###" + document.path, open, flags)) {
					if (active != document) stopMedia();
					active = document;
					if (select == document) select = null;
					drawDocument(document, personalization);
					ImGui.endTabItem();
				}
				if (!open.get() && !document.saving) {
					if (document.dirty()) closePending = document;
					else remove(document);
				}
			}
			ImGui.endTabBar();
		}
		if (closePending != null) ImGui.openPopup("关闭未保存文件");
		if (ImGui.beginPopupModal("关闭未保存文件")) {
			Document document = closePending;
			ImGui.textWrapped("是否保存 " + document.name + " 的更改？");
			if (ImGui.button("保存并关闭")) { closePending = null; ImGui.closeCurrentPopup(); save(document, true); }
			ImGui.sameLine();
			if (ImGui.button("放弃更改")) { closePending = null; ImGui.closeCurrentPopup(); remove(document); }
			ImGui.sameLine();
			if (ImGui.button("取消")) { closePending = null; ImGui.closeCurrentPopup(); }
			ImGui.endPopup();
		}
	}

	private void drawDocument(Document document, LuaPersonalizationSettings personalization) {
		if (document.local == null) { ImGui.textWrapped(document.status); return; }
		if (ImGui.button("打开方式…") && !document.dirty() && !document.remoteLoading) document.choose = !document.choose;
		ImGui.sameLine();
		ImGui.beginDisabled(document.saving || document.remoteLoading || document.conflict != null || !document.dirty());
		if (ImGui.button("保存")) save(document, false);
		ImGui.endDisabled();
		if (!document.status.isEmpty()) ImGui.textWrapped(document.status);
		if (document.choose) {
			chooser(document);
			return;
		}
		switch (document.type) {
			case TEXT -> {
				if (document.editor == null) break;
				if (document.conflict != null) {
					ImGui.textWrapped(LuaUiText.text("服务器与本地修改重叠，已保留本地草稿。", "Local and server edits overlap. Your draft has been kept."));
					if (ImGui.smallButton(LuaUiText.text("采用服务器版本", "Use server version")))
						applyRemote(document, document.conflict, document.conflict.source(), document.conflictAuthor, document.saved);
					ImGui.sameLine();
					if (ImGui.smallButton(LuaUiText.text("保留我的版本", "Keep my version")))
						applyRemote(document, document.conflict, document.current, "", document.current);
				}
				ImGui.textDisabled(document.text.encoding().displayName());
				ImGuiIdeRuntime.pushEditorFont(17);
				ImGui.beginChild("collaboration_file_text", 0, Math.max(32, ImGui.getContentRegionAvailY()));
				int color = document.collaborationHighlight == null ? personalization.collaborationColor
						: CollaborationColors.background(document.collaborationHighlight.author(), personalization.collaborationColor);
				document.syncCollaborationMarkers(NativeUi.rgba(color));
				document.editor.render("file-text", -1, -1, false);
				if (document.collaborationHighlight != null && ImGui.isWindowHovered(ImGuiHoveredFlags.ChildWindows))
					collaborationHovered = document;
				ImGui.endChild();
				ImGui.popFont();
				document.capture();
			}
			case IMAGE -> image(document);
			case AUDIO, VIDEO -> media(document);
			case ARCHIVE -> archive(document);
			case HEX -> ImGui.textUnformatted(document.hex);
			case UNKNOWN -> { }
		}
	}

	private void chooser(Document document) {
		ImGui.textUnformatted("选择打开方式");
		if (ImGui.button("文本 · 自动编码")) openAs(document, Kind.TEXT, null);
		ImGui.sameLine();
		if (ImGui.button("GB18030")) openAs(document, Kind.TEXT, Charset.forName("GB18030"));
		ImGui.sameLine();
		if (ImGui.button("UTF-16 LE")) openAs(document, Kind.TEXT, StandardCharsets.UTF_16LE);
		ImGui.sameLine();
		if (ImGui.button("UTF-16 BE")) openAs(document, Kind.TEXT, StandardCharsets.UTF_16BE);
		if (ImGui.button("图片")) openAs(document, Kind.IMAGE, null);
		ImGui.sameLine();
		if (ImGui.button("音频")) openAs(document, Kind.AUDIO, null);
		ImGui.sameLine();
		if (ImGui.button("视频")) openAs(document, Kind.VIDEO, null);
		ImGui.sameLine();
		if (ImGui.button("压缩包")) openAs(document, Kind.ARCHIVE, null);
		ImGui.sameLine();
		if (ImGui.button("十六进制")) openAs(document, Kind.HEX, null);
		if (ImGui.button("用系统应用打开")) launchSystem(document);
	}

	private void image(Document document) {
		if (document.canvas == null) return;
		if (document.image.editable()) {
			for (var tool : LuaPngLayerDocument.Tool.values()) {
				if (ImGui.button(switch (tool) {
					case PENCIL -> "铅笔"; case BRUSH -> "画笔"; case ERASER -> "橡皮"; case FILL -> "填充"; case PICKER -> "取色";
				})) document.canvas.setTool(tool);
				ImGui.sameLine();
			}
			if (ImGui.button("撤销")) document.canvas.undo();
			ImGui.sameLine();
			if (ImGui.button("重做")) document.canvas.redo();
			float[] color = document.color;
			int argb = document.canvas.color();
			for (int channel = 0; channel < 3; channel++) color[channel] = (argb >> ((2 - channel) * 8) & 255) / 255f;
			color[3] = (argb >>> 24) / 255f;
			if (ImGui.colorEdit4("颜色", color)) document.canvas.setColor(Math.round(color[3] * 255) << 24
					| Math.round(color[0] * 255) << 16 | Math.round(color[1] * 255) << 8 | Math.round(color[2] * 255));
		} else ImGui.textDisabled("此图片只预览，保留原始格式和帧。");
		ImGui.beginDisabled(!document.image.editable());
		document.canvas.renderImGui();
		ImGui.endDisabled();
	}

	private void media(Document document) {
		if (ImGui.button("播放预览")) {
			if (document.type == Kind.VIDEO) {
				try {
					video.play(document.local, document.seconds.get());
					document.videoPlaying = true;
					document.status = "";
				} catch (Exception error) { document.status = "无法启动 FFmpeg，可用系统播放器打开"; }
			} else prepare(document, () -> { media.play(document.local, document.type); return "播放预览"; },
					status -> document.status = status);
		}
		ImGui.sameLine();
		if (ImGui.button("停止")) stopMedia();
		ImGui.sameLine();
		if (ImGui.button("用系统播放器打开")) launchSystem(document);
		if (document.type == Kind.VIDEO) {
			ImGui.setNextItemWidth(130);
			ImGui.inputFloat("时间（秒）", document.seconds);
			ImGui.sameLine();
			if (ImGui.button("预览该帧")) {
				stopMedia();
				float seconds = document.seconds.get();
				prepare(document, () -> FileMediaPreview.frame(document.local, seconds), result -> canvas(document, result, false));
			}
			ImGui.textDisabled("游戏内视频画面预览使用 FFmpeg。带声音的播放可用系统播放器。");
			if (document.videoPlaying) video.draw();
			else if (document.canvas != null) {
				ImGui.beginDisabled(true);
				document.canvas.renderImGui();
				ImGui.endDisabled();
			}
		}
	}

	private void archive(Document document) {
		if (document.archive == null) return;
		ImGui.textDisabled(document.archive.rows().size() + " 项" + (document.archive.truncated() ? "，已截断" : ""));
		ImGui.beginChild("archive-entries", 0, 0, true);
		for (ArchiveRow row : document.archive.rows())
			ImGui.textUnformatted(row.name() + (row.size() < 0 ? "" : "   " + row.size() + " B"));
		ImGui.endChild();
	}

	private void openAs(Document document, Kind type, Charset encoding) {
		document.choose = false;
		document.clearViewer();
		stopMedia();
		document.type = type;
		switch (type) {
			case TEXT -> prepare(document, () -> text(document.local, encoding), value -> {
				document.text = value;
				document.editor = new TextEditor();
				switch (extension(document.name)) {
					case "lua" -> document.editor.setLanguage(TextEditorLanguage.Lua());
					case "json", "mcmeta" -> document.editor.setLanguage(TextEditorLanguage.Json());
					case "md" -> document.editor.setLanguage(TextEditorLanguage.Markdown());
					case "py" -> document.editor.setLanguage(TextEditorLanguage.Python());
					default -> { }
				}
				document.editor.setText(value.source());
				document.saved = document.current = value.source();
				document.undo = document.editor.getUndoIndex();
			});
			case IMAGE -> prepare(document, () -> FileDocumentFormats.image(document.local, document.name), result -> canvas(document, result, true));
			case ARCHIVE -> prepare(document, () -> FileDocumentFormats.archive(document.local, document.name), result -> document.archive = result);
			case HEX -> prepare(document, () -> hex(document.local), result -> document.hex = result);
			case VIDEO, AUDIO, UNKNOWN -> document.status = "";
		}
	}

	private void canvas(Document document, Image image, boolean edit) {
		try {
			if (document.canvas != null) document.canvas.close();
			document.canvas = new LuaResourcePngCanvas(Minecraft.getInstance(), document.local, image.pixels());
			document.image = edit ? image : null;
			document.savedImage = document.canvas.document().recoveryRevision();
		} catch (Exception error) { document.status = ScriptManager.message(error); }
	}

	private CompletableFuture<Void> save(Document document, boolean close) {
		document.capture();
		if (document.saving) return document.saveTask.thenCompose(ignored -> save(document, close));
		if (document.remoteLoading || document.conflict != null)
			return CompletableFuture.failedFuture(new IllegalStateException("请先处理协作更新"));
		if (!document.dirty()) return CompletableFuture.completedFuture(null);
		document.saving = true;
		document.collaborationAttempt = document.textRevision;
		document.nextCollaborationSave = System.nanoTime() + CollaborationClient.SAVE_INTERVAL;
		String copy = document.current;
		var pixels = document.image != null && document.image.editable() ? document.canvas.document().composite() : null;
		long revision = pixels == null ? -1 : document.canvas.document().recoveryRevision();
		document.saveTask = prepare(document, () -> {
			Path temporary = Files.createTempFile(document.local.getParent(), "save-", ".part");
			try {
				if (pixels == null) document.text.write(temporary, copy);
				else imageWrite(temporary, pixels, document.image.writer());
				String hash = ManagedFiles.hash(temporary);
				IdeFileTransfers.replaceFile(document.connection, document.path, temporary, document.hash);
				ManagedFiles.replace(temporary, document.local);
				return hash;
			} finally { Files.deleteIfExists(temporary); }
		}, hash -> {
			document.hash = hash;
			document.saved = copy;
			document.savedImage = revision;
			document.status = "已保存";
			document.capture();
			if (close && !document.dirty()) remove(document);
		});
		return document.saveTask;
	}

	void tickCollaboration() {
		if (!CollaborationClient.enabled()) return;
		if (collaborationStateRevision != CollaborationClient.stateRevision()) {
			collaborationStateRevision = CollaborationClient.stateRevision();
			for (var document : documents.values()) document.collaborationAttempt = -1;
		}
		long now = System.nanoTime();
		for (Document document : List.copyOf(documents.values())) {
			if (document.editor == null || document.saving || document.remoteLoading || document.choose) continue;
			document.capture();
			var update = CollaborationClient.latest(HOST, document.path);
			if (update != null && update.revision() > document.collaborationRevision) {
				if (update.revision() != document.lastFetchRevision || now >= document.nextCollaborationFetch)
					fetchRemote(document, update);
				continue;
			}
			if (document.conflict == null && document.dirty() && now >= document.nextCollaborationSave
					&& document.collaborationAttempt != document.textRevision) save(document, false);
		}
	}

	private void fetchRemote(Document document, CollaborationClient.Update update) {
		document.remoteLoading = true;
		if (document.lastFetchRevision != update.revision()) document.failedFetches = 0;
		document.lastFetchRevision = update.revision();
		var encoding = document.text.encoding();
		prepare(document, () -> {
			Path temporary = Files.createTempFile(document.local.getParent(), "remote-", ".part");
			try {
				IdeFileTransfers.fetchFile(document.connection, Scope.HOST, document.path, temporary, ignored -> { });
				var snapshot = text(temporary, encoding);
				var hash = ManagedFiles.hash(temporary);
				ManagedFiles.replace(temporary, document.local);
				return new RemoteText(snapshot, hash);
			} finally { Files.deleteIfExists(temporary); }
		}, remote -> {
			document.capture();
			String author = update.authorAfter(document.collaborationRevision);
			var latest = CollaborationClient.latest(HOST, document.path);
			if (latest != null && latest.revision() > update.revision()) author = "";
			document.collaborationRevision = update.revision();
			String merged = CollaborationClient.merge(document.saved, document.current, remote.text().source());
			document.text = remote.text();
			document.hash = remote.hash();
			if (merged == null) {
				document.conflict = remote.text();
				document.conflictAuthor = author;
			} else applyRemote(document, remote.text(), merged, author, document.current);
		}).whenComplete((ignored, error) -> {
			document.remoteLoading = false;
			if (error != null) {
				document.nextCollaborationFetch = System.nanoTime() + CollaborationClient.SAVE_INTERVAL * 3;
				if (++document.failedFetches >= 3) document.collaborationRevision = update.revision();
			}
		});
	}

	private static void applyRemote(Document document, Text base, String next, String author, String beforeHighlight) {
		if (!next.equals(document.current)) {
			var cursor = document.editor.getMainCursorPosition();
			document.editor.setText(next);
			document.editor.setCursor(cursor.line, cursor.column);
			document.undo = document.editor.getUndoIndex();
		}
		document.saved = base.source();
		document.current = next;
		if (!beforeHighlight.equals(next))
			document.collaborationHighlight = CollaborationHighlight.between(author, beforeHighlight, next);
		document.conflict = null;
		document.collaborationAttempt = -1;
	}

	boolean hasUnsaved() {
		documents.values().forEach(Document::capture);
		return documents.values().stream().anyMatch(doc -> doc.saving || doc.dirty());
	}

	CompletableFuture<Void> saveAll() {
		return CompletableFuture.allOf(documents.values().stream()
				.map(doc -> save(doc, false)).toArray(CompletableFuture[]::new));
	}

	void discardAll() {
		for (var document : documents.values()) {
			document.saved = document.current;
			if (document.canvas != null) document.savedImage = document.canvas.document().recoveryRevision();
		}
	}

	boolean key(KeyEvent event) {
		if (active == null) return false;
		if (event.hasControlDown() && event.key() == GLFW.GLFW_KEY_S) { save(active, false); return true; }
		// The embedded text editor consumes normal typing/navigation via ImGui.
		return false;
	}

	TextEditor probeText(String path) {
		var document = documents.get(path);
		return document == null ? null : document.editor;
	}

	private void launchSystem(Document document) {
		prepare(document, () -> { FileMediaPreview.openSystem(document.local); return "已交给系统应用"; },
				value -> { document.keepLocal = true; document.status = value; });
	}

	private <T> CompletableFuture<Void> prepare(Document document, Job<T> job, Consumer<T> complete) {
		int token = ++document.generation;
		document.status = "正在处理…";
		var completion = new CompletableFuture<Void>();
		jobs.execute(() -> {
			T result;
			try { result = job.run(); }
			catch (Exception | LinkageError error) {
				Minecraft.getInstance().execute(() -> {
					if (document.generation != token) { completion.completeExceptionally(new CancellationException()); return; }
					boolean saving = document.saving;
					document.saving = false;
					document.status = ScriptManager.message(error);
					if (!saving && document.local != null && document.editor == null && document.canvas == null
							&& document.type != Kind.VIDEO && document.type != Kind.AUDIO)
						document.choose = true;
					completion.completeExceptionally(error);
				});
				return;
			}
			Minecraft.getInstance().execute(() -> {
				if (closed || token != document.generation) {
					if (result instanceof Download download) cleanup(download.file());
					completion.completeExceptionally(new CancellationException());
					return;
				}
				document.saving = false;
				document.status = "";
				try { complete.accept(result); completion.complete(null); }
				catch (RuntimeException error) {
					document.status = ScriptManager.message(error);
					completion.completeExceptionally(error);
				}
			});
		});
		return completion;
	}

	private void remove(Document document) {
		documents.remove(document.path);
		document.generation++;
		document.clearViewer();
		if (active == document) { stopMedia(); active = null; }
		if (document.local != null && !document.keepLocal) cleanup(document.local);
	}

	private static void cleanup(Path file) {
		Thread.ofVirtual().start(() -> {
			try { ManagedFiles.deleteStaging(file.getParent()); } catch (Exception ignored) { }
		});
	}

	@Override public void close() {
		closed = true;
		stopMedia();
		video.close();
		for (var document : documents.values()) {
			document.capture();
			if (document.local == null || !document.dirty()) continue;
			// Forced screen changes still leave an editable copy in the transfer directory.
			var text = document.text;
			var source = document.current;
			var image = document.image;
			var pixels = image == null ? null : document.canvas.document().composite();
			Path draft = document.local.resolveSibling("unsaved-" + document.name);
			document.keepLocal = true;
			jobs.execute(() -> {
				try {
					if (pixels == null) text.write(draft, source);
					else imageWrite(draft, pixels, image.writer());
				} catch (Exception error) {
					wiki.ica.xiaomiao.mcluaide.McLuaIdeMod.LOGGER.warn("Could not preserve unsaved file {}", draft, error);
				}
			});
		}
		List.copyOf(documents.values()).forEach(this::remove);
		jobs.shutdown();
	}

	private void stopMedia() {
		media.stop();
		video.close();
		if (active != null) active.videoPlaying = false;
	}

	private record Download(Path file, String hash) { }
	@FunctionalInterface private interface Job<T> { T run() throws Exception; }

	private static final class Document {
		final ClientPacketListener connection;
		final String path, name;
		final ImFloat seconds = new ImFloat(0);
		final float[] color = new float[4];
		Path local;
		String hash, status = "", current = "", saved = "", hex = "";
		String conflictAuthor = "";
		CollaborationHighlight collaborationHighlight, displayedHighlight;
		int displayedCollaborationColor;
		Kind type = Kind.UNKNOWN;
		Text text;
		Text conflict;
		TextEditor editor;
		long undo, savedImage;
		long textRevision, collaborationRevision, nextCollaborationSave, collaborationAttempt = -1;
		long nextCollaborationFetch, lastFetchRevision;
		int failedFetches;
		Image image;
		LuaResourcePngCanvas canvas;
		Archive archive;
		int generation;
		boolean choose, saving, keepLocal, videoPlaying, remoteLoading;
		CompletableFuture<Void> saveTask;

		Document(ClientPacketListener connection, String path, String name) {
			this.connection = connection; this.path = path; this.name = name;
		}
		void capture() {
			if (editor != null && undo != editor.getUndoIndex()) {
				undo = editor.getUndoIndex();
				String next = editor.getText();
				if (!next.equals(current)) {
					textRevision++;
					collaborationHighlight = null;
				}
				current = next;
			}
		}
		void syncCollaborationMarkers(int color) {
			if (displayedHighlight == collaborationHighlight
					&& (collaborationHighlight == null || displayedCollaborationColor == color)) return;
			editor.clearMarkers();
			displayedHighlight = collaborationHighlight;
			displayedCollaborationColor = color;
			if (displayedHighlight == null) return;
			String tooltip = CollaborationClient.tooltip(displayedHighlight.author());
			for (int line = displayedHighlight.nextLine(0); line >= 0; line = displayedHighlight.nextLine(line + 1))
				editor.addMarker(line, color, color, tooltip, tooltip);
		}
		boolean dirty() {
			return !current.equals(saved) || image != null && image.editable() && canvas != null
					&& canvas.document().recoveryRevision() != savedImage;
		}
		void clearViewer() {
			if (editor != null) editor.destroy();
			if (canvas != null) canvas.close();
			canvas = null; editor = null; image = null; text = null; archive = null; hex = "";
			conflict = null;
			collaborationHighlight = displayedHighlight = null;
			current = saved = "";
		}
	}

	private record RemoteText(Text text, String hash) { }
}
