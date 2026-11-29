package wiki.ica.xiaomiao.mcluaide.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import wiki.ica.xiaomiao.mcluaide.network.ManagedFiles;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer.*;

final class FileManagerActions {
	private record Selection(ClientPacketListener connection, String remote, boolean cut,
			List<Path> exported, String hash, String token, boolean published,
			SystemFileClipboard.Files previousClipboard) { }

	private final Consumer<String> status;
	private final Runnable refresh;
	private volatile Selection selection;
	private boolean busy;

	FileManagerActions(Consumer<String> status, Runnable refresh) {
		this.status = status;
		this.refresh = refresh;
	}

	void copy(ClientPacketListener connection, String path, String name, boolean directory, boolean cut) {
		boolean local = Minecraft.getInstance().getSingleplayerServer() != null;
		long window = clipboardWindow();
		run(() -> {
			String token = UUID.randomUUID().toString();
			SystemFileClipboard.Files previous = SystemFileClipboard.Files.empty();
			try { previous = SystemFileClipboard.read(); }
			catch (Exception | LinkageError | java.awt.AWTError ignored) { }
			selection = new Selection(connection, path, cut, List.of(), null, token, false, previous);
			List<Path> files = List.of();
			String hash = null;
			if (local) files = List.of(ManagedFiles.entry(Path.of(path)));
			else if (!directory) {
				Path staging = Files.createTempDirectory(transferDirectory(), "clipboard-");
				Path target = ManagedFiles.child(staging, name);
				try {
					IdeFileTransfers.fetchFile(connection, Scope.HOST, path, target, ignored -> { });
					hash = ManagedFiles.hash(target);
				} catch (Exception error) {
					ManagedFiles.deleteStaging(staging);
					return "已加入游戏剪贴板。系统导出失败：" + ScriptManager.message(error);
				}
				files = List.of(target);
			}
			if (files.isEmpty()) return "已加入游戏剪贴板。跨设备传输支持单个文件。";
			try {
				SystemFileClipboard.write(new SystemFileClipboard.Files(files, cut, token), window);
				selection = new Selection(connection, path, cut, files, hash, token, true, previous);
				if (cut && SystemFileClipboard.mac())
					return "已复制文件到 Finder 剪贴板。用 Option+Cmd+V 移动文件。";
				return cut && hash != null ? "已剪切到系统剪贴板。系统粘贴后，可在此完成远程剪切。"
						: cut ? "已剪切文件" : "已复制到文件剪贴板";
			} catch (Exception | LinkageError | java.awt.AWTError error) {
				return "已加入游戏剪贴板。系统剪贴板写入失败：" + ScriptManager.message(error);
			}
		}, false);
	}

	void paste(ClientPacketListener connection, String directory) {
		paste(connection, directory, false);
	}

	void paste(ClientPacketListener connection, String directory, boolean moveHere) {
		boolean local = Minecraft.getInstance().getSingleplayerServer() != null;
		long window = clipboardWindow();
		run(() -> {
			var item = selection;
			SystemFileClipboard.Files clipboard;
			try { clipboard = SystemFileClipboard.read(); }
			catch (Exception | LinkageError | java.awt.AWTError error) {
				if (item == null || item.connection() != connection) throw error;
				clipboard = new SystemFileClipboard.Files(item.exported(), item.cut(), item.token());
			}
			if (ownsSelection(item, connection, clipboard)) {
				boolean cut = item.cut() || moveHere;
				if (item.hash() != null && item.cut() && item.exported().stream().noneMatch(Files::exists))
					throw new IOException("请先完成已移到系统的剪切，或重新复制服务器文件");
				operation(connection, cut ? "move" : "copy", item.remote(), directory, "");
				if (cut) {
					selection = null;
					if (item.published()) clearSystemClipboard(clipboard, window);
				}
				return "粘贴完成";
			}
			if (clipboard.paths().isEmpty()) throw new IOException("系统剪贴板没有文件");
			boolean cut = clipboard.cut() || moveHere;
			for (Path source : clipboard.paths()) {
				String name = source.getFileName().toString();
				if (local) {
					Path target = ManagedFiles.child(Path.of(directory), name);
					if (cut) Files.move(ManagedFiles.entry(source), target);
					else ManagedFiles.copy(source, target);
				} else {
					if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
						throw new IOException("跨设备粘贴请选择普通文件");
					String hash = cut ? ManagedFiles.hash(source) : "";
					IdeFileTransfers.sendFile(connection, Scope.HOST, directory, name, source, ignored -> { });
					if (cut) {
						ManagedFiles.requireHash(source, hash);
						Files.delete(source);
					}
				}
			}
			if (cut) clearSystemClipboard(clipboard, window);
			return "粘贴完成";
		}, true);
	}

	private static boolean ownsSelection(Selection item, ClientPacketListener connection, SystemFileClipboard.Files clipboard) {
		return item != null && item.connection() == connection
				&& (item.token().equals(clipboard.token())
						|| !item.published() && (clipboard.paths().isEmpty() || clipboard.equals(item.previousClipboard())));
	}

	boolean canFinishCut(ClientPacketListener connection) {
		var item = selection;
		return item != null && item.connection() == connection && item.cut() && item.hash() != null;
	}

	void finishCut(ClientPacketListener connection) {
		var item = selection;
		if (!canFinishCut(connection)) return;
		run(() -> {
			String value = TinyFileDialogs.tinyfd_openFileDialog("选择已在系统文件管理器中粘贴的文件",
					transferDirectory().toString() + java.io.File.separator, null, null, false);
			if (value == null) return "已取消";
			Path target = Path.of(value).toRealPath();
			if (target.startsWith(transferDirectory().toRealPath())) throw new IOException("请选择暂存区外粘贴完成的文件");
			if (target.toString().equals(item.remote())) throw new IOException("请选择粘贴目标，源路径和目标路径必须不同");
			ManagedFiles.requireHash(target, item.hash());
			operation(connection, "remove_checked", item.remote(), "", item.hash());
			selection = null;
			return "远程剪切完成";
		}, true);
	}

	void rename(ClientPacketListener connection, String path, String name) {
		run(() -> { operation(connection, "rename", path, name, ""); return "重命名完成"; }, true);
	}

	void explorer(String directory) {
		boolean local = Minecraft.getInstance().getSingleplayerServer() != null;
		run(() -> {
			Path target = local ? Path.of(directory).toRealPath() : transferDirectory();
			try { LocalWorkspaceLauncher.openExplorer(target, true); }
			catch (IOException | RuntimeException error) { FileMediaPreview.openSystem(target); }
			return local ? "已打开系统文件管理器" : "已打开本机传输目录，可通过剪贴板与服务器交换文件";
		}, false);
	}

	private static Path transferDirectory() throws IOException {
		return Files.createDirectories(Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath()
				.resolve("mc-lua-ide-transfers"));
	}

	private static long clipboardWindow() {
		return SystemFileClipboard.windows()
				? GLFWNativeWin32.glfwGetWin32Window(Minecraft.getInstance().getWindow().handle()) : 0;
	}

	private static void clearSystemClipboard(SystemFileClipboard.Files expected, long window) {
		try { SystemFileClipboard.clearIfCurrent(expected, window); }
		catch (Exception | LinkageError | java.awt.AWTError ignored) { }
	}

	static String operation(ClientPacketListener connection, String action, String path, String argument, String data)
			throws Exception {
		return IdeFileTransfers.call(connection, action, new Request(Scope.HOST, path, 0, argument, 0, "", data));
	}

	private void run(Job job, boolean update) {
		if (busy) { status.accept("文件操作正在进行"); return; }
		busy = true;
		status.accept("正在处理文件…");
		Minecraft client = Minecraft.getInstance();
		// OpenClipboard/CloseClipboard must stay on the same Windows thread even when retrying.
		Thread.ofPlatform().daemon().name("mc-lua-file-operation").start(() -> {
			try {
				String result = job.run();
				client.execute(() -> {
					busy = false;
					if (update) refresh.run();
					status.accept(result);
				});
			} catch (Exception | LinkageError | java.awt.AWTError error) {
				client.execute(() -> {
					busy = false;
					if (update) refresh.run();
					status.accept(ScriptManager.message(error));
				});
			}
		});
	}

	@FunctionalInterface private interface Job { String run() throws Exception; }
}
