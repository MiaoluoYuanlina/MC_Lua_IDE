package wiki.ica.xiaomiao.mcluaide.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer.*;

final class IdeFileTransfers {
	private static final AtomicBoolean BUSY = new AtomicBoolean();

	private IdeFileTransfers() { }

	/** A null scope selects the client-local resource pack workspace. */
	static void upload(Scope scope, String directory, Consumer<String> status, Runnable refresh) {
		run(status, (client, connection) -> {
			String selected = TinyFileDialogs.tinyfd_openFileDialog(text("选择上传文件", "Choose a file to upload"),
					client.gameDirectory.getAbsolutePath() + File.separator, null, null, false);
			if (selected == null) return false;
			Path source = Path.of(selected);
			String name = source.getFileName().toString();
			String target = directory.isEmpty() ? name : directory + "/" + name;
			if (scope == null) copy(source, LuaResourcePackWorkspace.transferPath(target), false);
			else sendFile(connection, scope, scope == Scope.HOST ? directory : target, name, source, status);
			client.execute(refresh);
			return true;
		}, text("上传完成", "Upload complete"));
	}

	static void download(Scope scope, String path, String name, Consumer<String> status) {
		run(status, (client, connection) -> {
			String selected = TinyFileDialogs.tinyfd_saveFileDialog(text("保存下载文件", "Save downloaded file"),
					new File(client.gameDirectory, name).getAbsolutePath(), null, null);
			if (selected == null) return false;
			Path target = Path.of(selected).toAbsolutePath();
			if (scope == null) copy(LuaResourcePackWorkspace.transferPath(path), target, true);
			else fetchFile(connection, scope, path, target, status);
			return true;
		}, text("下载完成", "Download complete"));
	}

	static void sendFile(ClientPacketListener connection, Scope scope, String target,
			String name, Path source, Consumer<String> status) throws Exception {
		sendFile(connection, "upload", scope, target, name, source, "", status);
	}

	static void replaceFile(ClientPacketListener connection, String target, Path source, String hash) throws Exception {
		sendFile(connection, "edit", Scope.HOST, target, "", source, hash, ignored -> { });
	}

	private static synchronized void sendFile(ClientPacketListener connection, String operation, Scope scope, String target,
			String name, Path source, String hash, Consumer<String> status) throws Exception {
		long size = fileSize(source);
		Transfer transfer = open(connection, operation, new Request(scope, target, 0, name, size, "", hash));
		try (var input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
			byte[] chunk = new byte[CHUNK_BYTES];
			var progress = new Progress(status, size);
			long sent = 0;
			while (sent < size) {
				int count = input.readNBytes(chunk, 0, (int) Math.min(chunk.length, size - sent));
				if (count == 0) throw new IOException("上传期间本地文件大小发生变化");
				byte[] bytes = count == chunk.length ? chunk : Arrays.copyOf(chunk, count);
				sent += count;
				long confirmed = Long.parseLong(call(connection, "write",
						Request.transfer(transfer.id(), Base64.getEncoder().encodeToString(bytes))));
				if (confirmed != sent) throw new IOException("上传进度不一致");
				progress.update(sent);
			}
			if (input.read() != -1) throw new IOException("上传期间本地文件大小发生变化");
			call(connection, "finish", Request.transfer(transfer.id(), ""));
		} finally { close(connection, transfer); }
	}

	static synchronized void fetchFile(ClientPacketListener connection, Scope scope, String path,
			Path target, Consumer<String> status) throws Exception {
		Transfer transfer = open(connection, "download", Request.path(scope, path));
		try {
			Path temporary = Files.createTempFile(target.getParent(), ".mc-lua-ide-download-", ".part");
			try {
				var progress = new Progress(status, transfer.bytes());
				try (var output = Files.newOutputStream(temporary)) {
					long received = 0;
					while (received < transfer.bytes()) {
						byte[] bytes = Base64.getDecoder().decode(call(connection, "read", Request.transfer(transfer.id(), "")));
						if (bytes.length == 0 || bytes.length > CHUNK_BYTES || bytes.length > transfer.bytes() - received)
							throw new IOException("下载数据大小无效");
						output.write(bytes);
						received += bytes.length;
						progress.update(received);
					}
				}
				replaceDownload(temporary, target);
			} finally { Files.deleteIfExists(temporary); }
		} finally { close(connection, transfer); }
	}

	private static Transfer open(ClientPacketListener connection, String operation, Request request) throws Exception {
		Transfer transfer = JSON.fromJson(call(connection, operation, request), Transfer.class);
		if (transfer == null || transfer.id() == null || transfer.bytes() < 0 || transfer.bytes() > MAX_BYTES)
			throw new IOException("服务器文件传输响应无效");
		return transfer;
	}

	static String call(ClientPacketListener connection, String operation, Request request) throws Exception {
		return ScriptManager.fileTransfer(connection, operation, request).get();
	}

	private static void close(ClientPacketListener connection, Transfer transfer) {
		try { call(connection, "close", Request.transfer(transfer.id(), "")); }
		catch (InterruptedException error) { Thread.currentThread().interrupt(); }
		catch (Exception ignored) { }
	}

	static void copy(Path source, Path destination, boolean replace) throws IOException {
		long size = fileSize(source);
		Path temporary = Files.createTempFile(destination.getParent(), ".mc-lua-ide-copy-", ".part");
		try {
			try (var input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
					var output = Files.newOutputStream(temporary)) {
				long remaining = size;
				byte[] chunk = new byte[CHUNK_BYTES];
				while (remaining > 0) {
					int count = input.readNBytes(chunk, 0, (int) Math.min(chunk.length, remaining));
					if (count == 0) throw new IOException("复制期间文件大小发生变化");
					output.write(chunk, 0, count);
					remaining -= count;
				}
				if (input.read() != -1) throw new IOException("复制期间文件大小发生变化");
			}
			if (replace) replaceDownload(temporary, destination);
			else Files.move(temporary, destination);
		} finally { Files.deleteIfExists(temporary); }
	}

	private static void replaceDownload(Path temporary, Path destination) throws IOException {
		try { Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
		catch (AtomicMoveNotSupportedException ignored) { Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING); }
	}

	private static long fileSize(Path path) throws IOException {
		if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("请选择普通文件");
		long size = Files.size(path);
		if (size > MAX_BYTES) throw new IOException("单个文件大小上限为 512 MiB");
		return size;
	}

	private static void run(Consumer<String> status, Job job, String success) {
		if (!BUSY.compareAndSet(false, true)) {
			status.accept(text("有文件传输正在进行", "A file transfer is already in progress"));
			return;
		}
		Minecraft client = Minecraft.getInstance();
		var connection = client.getConnection();
		Thread.ofVirtual().name("mc-lua-ide-file-transfer").start(() -> {
			try {
				boolean finished = job.run(client, connection);
				client.execute(() -> status.accept(finished ? success : text("已取消", "Cancelled")));
			} catch (Exception | LinkageError error) {
				Throwable cause = error instanceof ExecutionException && error.getCause() != null ? error.getCause() : error;
				client.execute(() -> status.accept(text("文件传输失败：", "File transfer failed: ") + cause.getMessage()));
			} finally { BUSY.set(false); }
		});
	}

	private static String text(String zh, String en) { return LuaUiText.text(zh, en); }

	@FunctionalInterface
	private interface Job {
		boolean run(Minecraft client, ClientPacketListener connection) throws Exception;
	}

	private static final class Progress {
		private final Consumer<String> status;
		private final long size;
		private long last;

		private Progress(Consumer<String> status, long size) { this.status = status; this.size = size; }

		private void update(long bytes) {
			long now = System.nanoTime();
			if (now - last < 250_000_000L) return;
			last = now;
			Minecraft.getInstance().execute(() ->
					status.accept(text("正在传输 ", "Transferring ") + bytes * 100 / size + "%"));
		}
	}
}
