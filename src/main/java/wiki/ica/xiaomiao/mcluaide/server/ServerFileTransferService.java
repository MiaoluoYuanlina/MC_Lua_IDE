package wiki.ica.xiaomiao.mcluaide.server;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import wiki.ica.xiaomiao.mcluaide.McLuaIdeMod;
import wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer;
import wiki.ica.xiaomiao.mcluaide.network.LuaProtocol;
import wiki.ica.xiaomiao.mcluaide.network.ManagedFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;

import static wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer.*;

final class ServerFileTransferService {
	private static final String TEMP_PREFIX = ".mc-lua-ide-transfer-";
	private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().daemon().name("mc-lua-ide-files").factory());
	private static final Map<ServerPlayer, Integer> PENDING = new ConcurrentHashMap<>();
	private static final Map<ServerPlayer, Session> SESSIONS = new HashMap<>(); // I/O thread only
	private static final Set<MinecraftServer> HOST_ACCESS = ConcurrentHashMap.newKeySet();
	private static final Comparator<Entry> ENTRY_ORDER = Comparator.comparing(Entry::directory).reversed()
			.thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::name);

	static {
		IO.scheduleWithFixedDelay(() -> closeSessions((player, session) ->
				System.nanoTime() - session.touched > TimeUnit.MINUTES.toNanos(2)), 30, 30, TimeUnit.SECONDS);
	}

	private ServerFileTransferService() { }

	static void started(MinecraftServer server) {
		if (!server.isDedicatedServer()) return;
		Path config = FabricLoader.getInstance().getConfigDir().resolve("mc_lua_ide/server-files.properties");
		try {
			Files.createDirectories(config.getParent());
			try {
				Files.writeString(config, "# Allow OP-level-4 IDE users to access the server host's disks\nenabled=false\n",
						StandardOpenOption.CREATE_NEW);
			} catch (FileAlreadyExistsException ignored) { }
			var settings = new Properties();
			try (var input = Files.newBufferedReader(config)) { settings.load(input); }
			if (Boolean.parseBoolean(settings.getProperty("enabled", "false"))) HOST_ACCESS.add(server);
		} catch (IOException | IllegalArgumentException error) {
			McLuaIdeMod.LOGGER.warn("Could not read the server file manager settings", error);
		}
	}

	static void stopped(MinecraftServer server) {
		HOST_ACCESS.remove(server);
		IO.execute(() -> closeSessions((player, session) -> session.server == server));
	}

	static void disconnected(ServerPlayer player) {
		IO.execute(() -> close(SESSIONS.remove(player)));
	}

	static CompletableFuture<String> execute(MinecraftServer server, ServerPlayer player, LuaProtocol.Request payload) {
		if (server.getPlayerList().getPlayer(player.getUUID()) != player)
			return CompletableFuture.failedFuture(new IOException("已与服务器断开连接"));
		if (PENDING.merge(player, 1, Integer::sum) > 8) {
			release(player);
			return CompletableFuture.failedFuture(new IOException("文件请求过多，请稍后重试"));
		}
		boolean hostAllowed = hostAllowed(server, player);
		return CompletableFuture.supplyAsync(() -> {
			try {
				var request = JSON.fromJson(payload.body(), LuaFileTransfer.Request.class);
				if (request == null) throw new IOException("文件请求无效");
				return handle(server, player, hostAllowed, payload.name(), request);
			} catch (IOException | RuntimeException error) {
				throw new CompletionException(error);
			} finally { release(player); }
		}, IO);
	}

	static boolean hostAllowed(MinecraftServer server, ServerPlayer player) {
		return HOST_ACCESS.contains(server) || server.isSingleplayerOwner(player.nameAndId());
	}

	private static void release(ServerPlayer player) {
		PENDING.computeIfPresent(player, (key, count) -> count == 1 ? null : count - 1);
	}

	private static String handle(MinecraftServer server, ServerPlayer player, boolean hostAllowed,
			String operation, LuaFileTransfer.Request request) throws IOException {
		return switch (operation) {
			case "list" -> {
				requireHostAccess(hostAllowed);
				yield JSON.toJson(list(home(), request.path(), request.page(), request.query()));
			}
			case "fingerprint", "rename", "copy", "move", "remove_checked" -> {
				requireHostAccess(hostAllowed);
				Path source = ManagedFiles.entry(hostPath(request.path()));
				if (operation.equals("fingerprint")) yield ManagedFiles.hash(source);
				if (operation.equals("remove_checked")) {
					ManagedFiles.requireHash(source, request.data());
					Files.delete(source);
				} else {
					Path target = operation.equals("rename") ? ManagedFiles.child(source.getParent(), request.query())
							: ManagedFiles.child(hostPath(request.query()), source.getFileName().toString());
					if (operation.equals("copy")) ManagedFiles.copy(source, target);
					else if (!source.equals(target)) {
						if (target.startsWith(source)) throw new IOException("无法移动到自身的子目录");
						Files.move(source, target);
					}
				}
				audit(player, operation, source);
				yield "";
			}
			case "upload", "download", "edit" -> {
				if (request.scope() == Scope.HOST) requireHostAccess(hostAllowed);
				if (SESSIONS.containsKey(player)) throw new IOException("请等待当前文件传输结束");
				boolean upload = !operation.equals("download");
				Scope scope = Objects.requireNonNull(request.scope(), "Missing file scope");
				boolean edit = operation.equals("edit");
				if (edit && (scope != Scope.HOST || request.data() == null || !request.data().matches("[0-9a-f]{64}")))
					throw new IOException("无效的文件编辑请求");
				String requested = request.path();
				if (upload && !edit && scope == Scope.HOST) {
					String name = request.query();
					if (name == null || name.isBlank() || name.equals(".") || name.equals("..")
							|| name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0)
						throw new IOException("文件名无效");
					requested = hostPath(requested).resolve(name).toString();
				}
				Path path = resolve(server, scope, requested);
				Session session = upload ? Session.upload(server, scope, requested, path, request.size(), edit ? request.data() : null)
						: Session.download(server, scope, requested, path);
				SESSIONS.put(player, session);
				audit(player, operation, path);
				yield JSON.toJson(new Transfer(session.id, session.size));
			}
			case "write", "read", "finish", "close" -> {
				Session session = SESSIONS.get(player);
				if (session == null || !session.id.equals(request.id())) {
					if (operation.equals("close")) yield "";
					throw new IOException("文件传输已结束或超时");
				}
				session.touched = System.nanoTime();
				yield switch (operation) {
					case "write" -> { session.write(request.data()); yield Long.toString(session.position); }
					case "read" -> session.read();
					case "finish" -> {
						try {
							session.finish();
							audit(player, "uploaded", session.path);
							if (session.editHash != null)
								server.execute(() -> LuaCollaborationService.hostChanged(server, player, session.path));
						} finally { close(SESSIONS.remove(player)); }
						yield "";
					}
					default -> { close(SESSIONS.remove(player)); yield ""; }
				};
			}
			default -> throw new IOException("未知文件操作");
		};
	}

	private static void audit(ServerPlayer player, String operation, Path path) {
		LuaAuditLog.record(player.getName().getString(), player.getUUID(), "FILE_TRANSFER", path.toString(), operation);
	}

	private static void requireHostAccess(boolean allowed) throws IOException {
		if (!allowed) throw new IOException("服务器文件管理器未启用。请在 config/mc_lua_ide/server-files.properties 设置 enabled=true 并重启服务器。");
	}

	private static Path home() { return FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize(); }

	static Directory list(Path home, String value, int page, String query) throws IOException {
		if (page < 0 || page > 100 || (query != null && query.length() > 256) || (value != null && value.length() > 4096))
			throw new IOException("无效的目录路径、分页或筛选条件");
		Path directory = (value == null || value.isEmpty() ? home : hostPath(value)).toRealPath();
		String filter = query == null ? "" : query.toLowerCase(Locale.ROOT);
		int limit = (page + 1) * PAGE_SIZE + 1;
		var entries = new PriorityQueue<>(ENTRY_ORDER.reversed());
		try (var children = Files.newDirectoryStream(directory)) {
			for (Path path : children) {
				String name = path.getFileName().toString();
				if (name.startsWith(TEMP_PREFIX) || !name.toLowerCase(Locale.ROOT).contains(filter)) continue;
				BasicFileAttributes attributes;
				try { attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
				catch (NoSuchFileException | AccessDeniedException ignored) { continue; }
				entries.add(new Entry(name, attributes.isDirectory(), attributes.isRegularFile(),
						attributes.size(), attributes.lastModifiedTime().toMillis()));
				if (entries.size() > limit) entries.remove();
			}
		}
		var roots = new ArrayList<String>();
		FileSystems.getDefault().getRootDirectories().forEach(root -> roots.add(root.toString()));
		for (String mount : List.of("/mnt", "/media", "/run/media")) {
			Path path = Path.of(mount);
			if (path.isAbsolute() && Files.isDirectory(path)) roots.add(path.toString());
		}
		var result = entries.stream().sorted(ENTRY_ORDER).skip((long) page * PAGE_SIZE).limit(PAGE_SIZE).toList();
		Path parent = directory.getParent();
		return new Directory(directory.toString(), parent == null ? "" : parent.toString(),
				home.toString(), directory.getFileSystem().getSeparator(), roots, result, page,
				page < 100 && entries.size() >= limit);
	}

	private static Path hostPath(String value) throws IOException {
		Path path = Path.of(value);
		if (!path.isAbsolute()) throw new IOException("请输入服务器上的绝对路径");
		return path;
	}

	private static Path resolve(MinecraftServer server, Scope scope, String value) throws IOException {
		if (value == null || value.isBlank() || value.length() > 4096) throw new IOException("文件路径无效");
		if (scope != Scope.HOST && GitWorkspaceService.restoring()) throw new IOException("Git 正在恢复工作区");
		return switch (scope) {
			case LUA -> ServerScriptManager.transferPath(value);
			case DATAPACK -> DatapackWorkspaceManager.transferPath(server, value);
			case HOST -> {
				Path path = hostPath(value);
				if (path.getParent() == null || path.getFileName() == null) throw new IOException("请选择普通文件");
				yield path.getParent().toRealPath().resolve(path.getFileName());
			}
		};
	}

	private static void closeSessions(java.util.function.BiPredicate<ServerPlayer, Session> predicate) {
		SESSIONS.entrySet().removeIf(entry -> {
			if (!predicate.test(entry.getKey(), entry.getValue())) return false;
			close(entry.getValue());
			return true;
		});
	}

	private static void close(Session session) {
		if (session == null) return;
		try { session.channel.close(); }
		catch (IOException error) { McLuaIdeMod.LOGGER.warn("Could not close a file transfer", error); }
		if (session.temp != null) try { Files.deleteIfExists(session.temp); }
		catch (IOException error) { McLuaIdeMod.LOGGER.warn("Could not remove a partial upload", error); }
	}

	static final class Session {
		private final String id = UUID.randomUUID().toString();
		private final MinecraftServer server;
		private final Scope scope;
		private final String requestPath;
		private final Path path;
		private final Path temp;
		private final FileChannel channel;
		private final BasicFileAttributes downloadedFile;
		private final String editHash;
		private final long size;
		private long position;
		private long touched = System.nanoTime();

		private Session(MinecraftServer server, Scope scope, String requestPath, Path path,
				Path temp, FileChannel channel, long size, BasicFileAttributes downloadedFile, String editHash) {
			this.server = server; this.scope = scope; this.requestPath = requestPath; this.path = path;
			this.temp = temp; this.channel = channel; this.size = size;
			this.downloadedFile = downloadedFile;
			this.editHash = editHash;
		}

		static Session upload(MinecraftServer server, Scope scope, String requestPath, Path path, long size, String editHash) throws IOException {
			checkSize(size);
			if (editHash != null) ManagedFiles.requireHash(path, editHash);
			else if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(path.toString());
			Path temp = Files.createTempFile(path.getParent(), TEMP_PREFIX, ".part");
			try {
				return new Session(server, scope, requestPath, path, temp,
						FileChannel.open(temp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS), size, null, editHash);
			} catch (IOException | RuntimeException error) {
				Files.deleteIfExists(temp);
				throw error;
			}
		}

		static Session download(MinecraftServer server, Scope scope, String requestPath, Path path) throws IOException {
			var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			if (!attributes.isRegularFile()) throw new IOException("请选择普通文件");
			FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
			try {
				long size = channel.size();
				checkSize(size);
				if (size != attributes.size()) throw new IOException("下载期间文件发生变化");
				return new Session(server, scope, requestPath, path, null, channel, size, attributes, null);
			} catch (IOException | RuntimeException error) {
				channel.close();
				throw error;
			}
		}

		void write(String encoded) throws IOException {
			if (temp == null || encoded == null || encoded.length() > CHUNK_BYTES / 3 * 4) throw new IOException("无效的上传数据");
			byte[] bytes = Base64.getDecoder().decode(encoded);
			if (bytes.length == 0 || bytes.length > size - position) throw new IOException("上传数据超出范围");
			ByteBuffer buffer = ByteBuffer.wrap(bytes);
			while (buffer.hasRemaining()) channel.write(buffer);
			position += bytes.length;
		}

		String read() throws IOException {
			if (temp != null) throw new IOException("无效的下载请求");
			int length = (int) Math.min(CHUNK_BYTES, size - position);
			ByteBuffer buffer = ByteBuffer.allocate(length);
			while (buffer.hasRemaining()) if (channel.read(buffer) <= 0) throw new IOException("下载期间文件大小发生变化");
			position += length;
			if (position == size) {
				var current = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
				if (current.size() != size || !current.lastModifiedTime().equals(downloadedFile.lastModifiedTime())
						|| !Objects.equals(current.fileKey(), downloadedFile.fileKey()))
					throw new IOException("下载期间文件发生变化，请重新下载");
			}
			return Base64.getEncoder().encodeToString(buffer.array());
		}

		void finish() throws IOException {
			if (temp == null || position != size) throw new IOException("上传尚未完成");
			if (!path.equals(resolve(server, scope, requestPath))) throw new IOException("上传目标目录已变化");
			channel.close();
			if (editHash == null) Files.move(temp, path);
			else {
				synchronized (LuaCollaborationService.CHECKED_WRITES) {
					ManagedFiles.requireHash(path, editHash);
					ManagedFiles.replace(temp, path);
				}
			}
		}

		private static void checkSize(long size) throws IOException {
			if (size < 0 || size > MAX_BYTES) throw new IOException("单个文件大小上限为 512 MiB");
		}
	}
}
