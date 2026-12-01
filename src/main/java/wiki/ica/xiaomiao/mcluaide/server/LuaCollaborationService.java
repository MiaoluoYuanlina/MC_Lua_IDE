package wiki.ica.xiaomiao.mcluaide.server;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration;
import wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Kind;
import wiki.ica.xiaomiao.mcluaide.network.LuaProtocol;
import wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges;
import wiki.ica.xiaomiao.mcluaide.network.ManagedFiles;

import java.io.IOException;
import java.nio.file.*;
import java.util.WeakHashMap;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Runs on the server thread. A successful, checked write precedes any notification. */
final class LuaCollaborationService {
	private static final WeakHashMap<MinecraftServer, Boolean> ENABLED = new WeakHashMap<>();
	static final Object CHECKED_WRITES = new Object();

	private LuaCollaborationService() { }

	private static Path root(MinecraftServer server) {
		return server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().resolve("mc_lua_ide_collaboration");
	}

	static boolean enabled(MinecraftServer server) {
		return ENABLED.computeIfAbsent(server, world -> Files.isRegularFile(root(world).resolve("enabled"), NOFOLLOW_LINKS));
	}

	static void configure(MinecraftServer server, boolean enabled) throws IOException {
		Path root = root(server);
		if (Files.isSymbolicLink(root)) throw new IOException("协作目录不能是符号链接");
		if (enabled) {
			Files.createDirectories(root);
			Files.writeString(root.resolve("enabled"), "", StandardOpenOption.CREATE, NOFOLLOW_LINKS);
		} else Files.deleteIfExists(root.resolve("enabled"));
		ENABLED.put(server, enabled);
		for (var player : server.getPlayerList().getPlayers()) state(server, player);
	}

	static void state(MinecraftServer server, ServerPlayer player) {
		if (LuaServerNetworking.isAdministrator(server, player))
			send(player, new LuaCollaboration.State(enabled(server)));
	}

	static void save(MinecraftServer server, ServerPlayer player, String name, LuaCollaboration.Save edit) throws IOException {
		requireEnabled(server);
		synchronized (CHECKED_WRITES) {
			if (!saveChecked(server, name, edit)) return;
		}
		if (edit.kind() == Kind.LUA) LuaEditPresence.saved(name, player.getName().getString());
		changed(server, player, edit.kind(), name, edit.source());
	}

	private static boolean saveChecked(MinecraftServer server, String name, LuaCollaboration.Save edit) throws IOException {
		Path target;
		String current;
		switch (edit.kind()) {
			case LUA -> {
				target = ServerScriptManager.transferPath(name + ".lua");
				current = ServerScriptManager.read(name);
			}
			case DATAPACK -> {
				target = DatapackWorkspaceManager.transferPath(server, name);
				current = DatapackWorkspaceManager.read(server, name);
			}
			case RESOURCEPACK -> {
				target = resourcePath(server, name);
				current = readTextIfPresent(target);
			}
			default -> throw new IOException("此文件使用文件编辑器保存");
		}
		if (edit.source().equals(current)) return false;
		checkBase(current, edit.base());
		writeText(target, edit.source());
		return true;
	}

	static void checkBase(String current, String base) {
		if (current != null && !LuaTextChanges.hash(current).equals(base))
			throw new IllegalStateException(LuaEditPresence.CONFLICT + "服务器已有较新版本，已保留本地草稿");
	}

	static void changed(MinecraftServer server, ServerPlayer author, Kind kind, String path, String source) {
		if (!enabled(server)) return;
		broadcast(server, author, kind, path, source);
		// The same workspace file may also be open through the server file manager.
		try {
			Path target = switch (kind) {
				case LUA -> ServerScriptManager.transferPath(path + ".lua");
				case DATAPACK -> DatapackWorkspaceManager.transferPath(server, path);
				case RESOURCEPACK -> resourcePath(server, path);
				default -> null;
			};
			if (target != null) broadcast(server, author, Kind.HOST, ManagedFiles.entry(target).toString(), "");
		} catch (IOException ignored) { /* Workspace subscribers already received the saved text. */ }
	}

	static void hostChanged(MinecraftServer server, ServerPlayer author, Path path) {
		if (!enabled(server)) return;
		broadcast(server, author, Kind.HOST, path.toString(), "");
		try {
			String name = ServerScriptManager.collaborationName(path);
			if (name != null) {
				broadcast(server, author, Kind.LUA, name, ServerScriptManager.read(name));
				return;
			}
			name = DatapackWorkspaceManager.collaborationName(server, path);
			if (name != null) broadcast(server, author, Kind.DATAPACK, name, DatapackWorkspaceManager.read(server, name));
		} catch (IOException | IllegalArgumentException ignored) { /* The general file editor handles its own encodings. */ }
	}

	private static void broadcast(MinecraftServer server, ServerPlayer author, Kind kind, String path, String source) {
		if (path.length() > LuaCollaboration.MAX_PATH || source.length() > LuaProtocol.MAX_SCRIPT_CHARS) return;
		var update = new LuaCollaboration.Change(kind, path, author.getName().getString(), source);
		for (var player : server.getPlayerList().getPlayers()) {
			if (player.getUUID().equals(author.getUUID()) || !LuaServerNetworking.isAdministrator(server, player)
					|| kind == Kind.HOST && !ServerFileTransferService.hostAllowed(server, player)) continue;
			send(player, update);
		}
	}

	private static void send(ServerPlayer player, CustomPacketPayload packet) {
		if (ServerPlayNetworking.canSend(player, packet.type())) ServerPlayNetworking.send(player, packet);
	}

	static String readResource(MinecraftServer server, String name) throws IOException {
		requireEnabled(server);
		String source = readTextIfPresent(resourcePath(server, name));
		return source == null ? "" : "\n" + source;
	}

	static String listResources(MinecraftServer server) throws IOException {
		requireEnabled(server);
		Path root = resourceRoot(server);
		if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return "";
		StringBuilder result = new StringBuilder();
		try (var entries = Files.walk(root)) {
			var iterator = entries.iterator();
			int count = 0;
			while (iterator.hasNext() && count < 2048) {
				Path entry = iterator.next();
				String name = root.relativize(entry).toString().replace('\\', '/');
				if (name.isEmpty() || name.length() > LuaProtocol.MAX_NAME_CHARS
						|| entry.getFileName().toString().startsWith(".") || Files.isSymbolicLink(entry)) continue;
				if (result.length() + name.length() + 3 > LuaProtocol.MAX_RESPONSE_CHARS) break;
				result.append(Files.isDirectory(entry, NOFOLLOW_LINKS) ? "D:" : "F:").append(name).append('\n');
				count++;
			}
		}
		return result.toString();
	}

	private static void requireEnabled(MinecraftServer server) throws IOException {
		if (!enabled(server)) throw new IOException("多人协作模式未开启");
	}

	private static Path resourceRoot(MinecraftServer server) throws IOException {
		Path storage = root(server), resources = storage.resolve("resourcepacks");
		if (Files.isSymbolicLink(storage) || Files.isSymbolicLink(resources)) throw new IOException("协作目录不能是符号链接");
		return resources;
	}

	private static Path resourcePath(MinecraftServer server, String name) throws IOException {
		if (!name.contains("/") || !name.endsWith(".json") && !name.endsWith(".mcmeta") && !name.endsWith(".lang"))
			throw new IOException("请选择资源包内的文本文件");
		Path path = resourceRoot(server);
		for (String part : name.split("/", -1)) {
			if (!part.matches("[a-z0-9_.-]+") || part.equals(".") || part.equals(".."))
				throw new IOException("资源包路径无效");
			path = path.resolve(part);
			if (Files.isSymbolicLink(path)) throw new IOException("无法操作符号链接");
		}
		return path;
	}

	private static String readTextIfPresent(Path path) throws IOException {
		if (Files.notExists(path, NOFOLLOW_LINKS)) return null;
		if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > LuaProtocol.MAX_SCRIPT_CHARS * 4L)
			throw new IOException("协作文件无效或过大");
		String source = Files.readString(path);
		if (source.length() > LuaProtocol.MAX_SCRIPT_CHARS) throw new IOException("协作文件过大");
		return source;
	}

	private static void writeText(Path target, String source) throws IOException {
		Files.createDirectories(target.getParent());
		Path temporary = Files.createTempFile(target.getParent(), ".collab-", ".part");
		try {
			Files.writeString(temporary, source);
			ManagedFiles.replace(temporary, target);
		} finally { Files.deleteIfExists(temporary); }
	}
}
