package wiki.ica.xiaomiao.mcluaide.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import wiki.ica.xiaomiao.mcluaide.network.ManagedFiles;

import static wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer.*;

/** Runs binary transfers against the integrated Fabric server in the isolated block probe world. */
final class LuaFileTransferProbe {
	static void verify(Minecraft client) throws Exception {
		ClientPacketListener connection = client.getConnection();
		Path game = client.gameDirectory.toPath().toRealPath();
		Path fixture = Files.createTempDirectory(game, "file-transfer-probe-");
		String script = fixture.getFileName().toString(), pack = script.replace('-', '_');
		Path source = fixture.resolve("source.bin");
		Path remote = fixture.resolve("服务器文件.bin");
		Path received = fixture.resolve("received.bin");
		Path lua = fixture.resolve("source.lua");
		Path localPack = fixture.resolve("workspace.png");
		String datapack = pack + "/binary.nbt";
		boolean createdPack = false;
		try {
			byte[] bytes = new byte[2 * CHUNK_BYTES + 217];
			new Random(73).nextBytes(bytes);
			Files.write(source, bytes);
			Directory home = list(connection, "");
			require(Path.of(home.path()).equals(game) && !home.roots().isEmpty(), "wrong default directory or drives");
			Directory directory = list(connection, fixture.toString());
			require(directory.parent().equals(game.toString())
					&& directory.entries().stream().anyMatch(entry -> entry.name().equals("source.bin") && entry.bytes() == bytes.length),
					"wrong directory entries or parent");
			IdeFileTransfers.sendFile(connection, Scope.HOST, fixture.toString(), remote.getFileName().toString(), source, ignored -> { });
			IdeFileTransfers.fetchFile(connection, Scope.HOST, remote.toString(), received, ignored -> { });
			require(Arrays.equals(bytes, Files.readAllBytes(received)), "host binary round trip");
			try {
				IdeFileTransfers.sendFile(connection, Scope.HOST, fixture.toString(), remote.getFileName().toString(), source, ignored -> { });
				throw new AssertionError("upload replaced an existing file");
			} catch (ExecutionException expected) { }
			verifyFileOperations(connection, fixture, remote, received);
			verifyFormats(fixture);
			verifyNativeEditor(client, connection, fixture);

			String code = "print('文件传输')\n";
			Files.writeString(lua, code);
			IdeFileTransfers.sendFile(connection, Scope.LUA, script + ".lua", "source.lua", lua, ignored -> { });
			IdeFileTransfers.fetchFile(connection, Scope.LUA, script + ".lua", received, ignored -> { });
			require(Files.readString(received).equals(code), "Lua workspace UTF-8 round trip");
			try {
				await(ScriptManager.fileTransfer(connection, "download", Request.path(Scope.LUA, "../source.lua")));
				throw new AssertionError("script directory traversal was allowed");
			} catch (ExecutionException expected) { }

			await(onClient(client, () -> ScriptManager.createDatapack(pack)));
			createdPack = true;
			IdeFileTransfers.sendFile(connection, Scope.DATAPACK, datapack, "binary.nbt", source, ignored -> { });
			IdeFileTransfers.fetchFile(connection, Scope.DATAPACK, datapack, received, ignored -> { });
			require(Arrays.equals(bytes, Files.readAllBytes(received)), "datapack binary round trip");
			IdeFileTransfers.copy(source, localPack, false);
			IdeFileTransfers.copy(localPack, received, true);
			require(Arrays.equals(bytes, Files.readAllBytes(received)), "resource pack local copy");

			var begin = new Request(Scope.HOST, fixture.toString(), 0, "cancelled.bin", bytes.length, "", "");
			var transfer = JSON.fromJson(await(ScriptManager.fileTransfer(connection, "upload", begin)), Transfer.class);
			await(ScriptManager.fileTransfer(connection, "close", Request.transfer(transfer.id(), "")));
			try (var files = Files.list(fixture)) {
				require(files.noneMatch(path -> path.getFileName().toString().contains("transfer-") || path.endsWith("cancelled.bin")),
						"cancelled upload left a file behind");
			}
			System.out.println("Server file manager probe passed: directory, binary transfers, checked edits, copy/move/rename, clipboard, formats and cancellation");
		} finally {
			await(onClient(client, () -> ScriptManager.delete(script)));
			if (createdPack) await(onClient(client, () -> ScriptManager.deleteDatapackPath(pack)));
			for (Path file : java.util.List.of(received, remote, lua, source, localPack)) Files.deleteIfExists(file);
			Files.deleteIfExists(fixture);
		}
	}

	private static void verifyFileOperations(ClientPacketListener connection, Path fixture, Path remote, Path saved)
			throws Exception {
		Path subdirectory = Files.createDirectory(fixture.resolve("clipboard-target"));
		Path renamed = subdirectory.resolve("renamed.bin");
		Path moved = fixture.resolve("renamed.bin");
		try {
			FileManagerActions.operation(connection, "copy", remote.toString(), subdirectory.toString(), "");
			Path copy = subdirectory.resolve(remote.getFileName());
			require(Files.mismatch(remote, copy) == -1, "copy bytes changed");
			FileManagerActions.operation(connection, "rename", copy.toString(), "renamed.bin", "");
			require(!Files.exists(copy) && Files.exists(renamed), "rename did not move file");
			FileManagerActions.operation(connection, "move", renamed.toString(), fixture.toString(), "");
			require(!Files.exists(renamed) && Files.exists(moved), "cut and paste did not move file");
			String original = ManagedFiles.hash(moved);
			Files.writeString(saved, "编辑后的内容");
			IdeFileTransfers.replaceFile(connection, moved.toString(), saved, original);
			require(Files.readString(moved).equals("编辑后的内容"), "checked edit did not save");
			try {
				IdeFileTransfers.replaceFile(connection, moved.toString(), saved, original);
				throw new AssertionError("stale edit was accepted");
			} catch (ExecutionException expected) { }
			try {
				FileManagerActions.operation(connection, "remove_checked", moved.toString(), "", original);
				throw new AssertionError("changed clipboard source was removed");
			} catch (ExecutionException expected) { }
			FileManagerActions.operation(connection, "remove_checked", moved.toString(), "", ManagedFiles.hash(moved));
			require(!Files.exists(moved), "confirmed cut source still exists");
		} finally {
			Files.deleteIfExists(moved);
			Files.deleteIfExists(renamed);
			Files.deleteIfExists(subdirectory.resolve(remote.getFileName()));
			Files.deleteIfExists(subdirectory);
		}
	}

	private static void verifyFormats(Path fixture) throws Exception {
		Path text = fixture.resolve("format.ini");
		Path output = fixture.resolve("reencoded.ini");
		Path image = fixture.resolve("format.bmp");
		Path zip = fixture.resolve("archive.unknown");
		Path sevenZip = fixture.resolve("archive.7z");
		try {
			var encoding = Charset.forName("GB18030");
			Files.writeString(text, "测试\r\n值\r\n", encoding);
			var input = FileDocumentFormats.text(text, encoding);
			require(input.source().equals("测试\n值\n"), "legacy Chinese text or line endings not decoded");
			input.write(output, input.source());
			require(Files.mismatch(text, output) == -1, "text save changed the original encoding or line endings");
			Files.write(text, new byte[] {(byte) 0xff, (byte) 0xfe, 65, 0, 13, 0, 10, 0});
			var utf16 = FileDocumentFormats.text(text, null);
			require(utf16.encoding().equals(StandardCharsets.UTF_16LE), "UTF-16 BOM was ignored");
			utf16.write(output, utf16.source());
			require(Files.mismatch(text, output) == -1, "UTF-16 BOM was lost during save");
			var pixels = new BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB);
			pixels.setRGB(1, 1, 0xffabcdef);
			FileDocumentFormats.imageWrite(image, pixels, "bmp");
			var bitmap = FileDocumentFormats.image(image, "format.bmp");
			require(bitmap.editable() && bitmap.pixels().getRGB(1, 1) == 0xffabcdef, "image edit codec did not round trip");
			try (var archive = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip))) {
				archive.putNextEntry(new java.util.zip.ZipEntry("目录/文件.txt"));
				archive.write(new byte[] {1, 2, 3});
			}
			require(FileDocumentFormats.archive(zip, "archive.unknown").rows().equals(
					List.of(new FileDocumentFormats.ArchiveRow("目录/文件.txt", 3))), "archive detection or index");
			try (var archive = new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(sevenZip.toFile())) {
				archive.putArchiveEntry(archive.createArchiveEntry(image.toFile(), "测试.bmp"));
				archive.write(Files.readAllBytes(image));
				archive.closeArchiveEntry();
			}
			require(FileDocumentFormats.archive(sevenZip, "archive.7z").rows().equals(
					List.of(new FileDocumentFormats.ArchiveRow("测试.bmp", Files.size(image)))), "7z archive index");
			var clipboard = new SystemFileClipboard.Files(List.of(text, image), true);
			require(SystemFileClipboard.decode(new SystemFileClipboard.Export(clipboard)).equals(clipboard),
					"desktop file paths or move intent did not round trip");
			if (Boolean.parseBoolean(System.getenv("MC_LUA_IDE_FILE_PREVIEW_FFMPEG_TEST"))) verifyVideo(fixture);
		} finally {
			for (Path path : List.of(text, output, image, zip, sevenZip)) Files.deleteIfExists(path);
		}
	}

	private static void verifyVideo(Path fixture) throws Exception {
		Path path = fixture.resolve("video-test.mp4");
		try {
			var process = new ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
					"-f", "lavfi", "-i", "color=c=blue:s=160x90:d=2", "-c:v", "mpeg4", path.toString())
					.redirectError(ProcessBuilder.Redirect.INHERIT).start();
			require(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0, "could not generate MP4 fixture");
			require(FileMediaPreview.frame(path, 0.3f).pixels().getWidth() > 0, "no video still frame");
			Process decoder;
			try (var video = new FileVideoPreview()) {
				decoder = video.play(path, 0);
				awaitCondition(video::probeHasFrame, "no streamed video frames");
			}
			require(decoder.waitFor(10, TimeUnit.SECONDS), "FFmpeg did not stop after closing the preview");
			System.out.println("File editor MP4 still-frame and streaming preview passed");
		} finally {
			awaitCondition(() -> {
				try { Files.deleteIfExists(path); return true; }
				catch (java.nio.file.FileSystemException retry) { return false; }
			}, "video decoder did not release the test file");
		}
	}

	private static void verifyNativeEditor(Minecraft client, ClientPacketListener connection, Path fixture) throws Exception {
		Path path = fixture.resolve("editor.txt");
		Files.writeString(path, "Minecraft\n");
		var previous = await(client.submit(() -> client.screen));
		await(client.submit(() -> net.minecraft.client.KeyMapping.click(com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM
				.getOrCreate(org.lwjgl.glfw.GLFW.GLFW_KEY_U))));
		awaitCondition(() -> await(client.submit(() -> client.screen instanceof ImGuiIdeScreen screen
				&& screen.renderedFrames() > 2)), "U did not open and render the ImGui IDE");
		var ide = await(client.submit(() -> (ImGuiIdeScreen) client.screen));
		try {
			System.out.println("U key opened and rendered the ImGui IDE");
			await(client.submit(() -> ide.probeWorkspace().fileDocuments.open(connection, path.toString(), "editor.txt", false)));
			awaitCondition(() -> await(client.submit(() -> ide.probeWorkspace().fileDocuments.probeText(path.toString()) != null
					&& ide.probeWorkspace().frames(FileDocumentsPanel.ID) > 2)), "text editor tab did not open");
			await(client.submit(() -> ImGuiIdeRuntime.inContext(() -> {
				var editor = ide.probeWorkspace().fileDocuments.probeText(path.toString());
				require(editor.getText().startsWith("Minecraft"), "editor did not load remote text");
				editor.setCursor(0, 0);
				editor.replaceTextInCurrentCursor("中文");
				ide.keyPressed(new net.minecraft.client.input.KeyEvent(org.lwjgl.glfw.GLFW.GLFW_KEY_S, 0,
						org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL));
			})));
			awaitCondition(() -> Files.readString(path).startsWith("中文Minecraft"), "Ctrl+S did not save the file editor tab");
			System.out.println("File editor game UI probe passed: remote text opened and Ctrl+S wrote the edited file");
			verifyLiveCollaboration(client, ide, fixture, path);
			verifyWorkspace(client, ide, fixture);
		} finally {
			await(client.submit(() -> client.setScreen(previous)));
			Files.deleteIfExists(path);
		}
	}

	private static void verifyWorkspace(Minecraft client, ImGuiIdeScreen ide, Path fixture) throws Exception {
		String path = fixture.getFileName().toString().replace("file-transfer-probe-", "workspace-");
		String initial = "return '工作区'\n";
		String updated = "return '重新打开后从服务器读取'\n";
		await(onClient(client, () -> ScriptManager.overwrite(path, initial)));
		try {
			await(client.submit(() -> ide.open(ImGuiIdeDocument.Kind.LUA, path, true)));
			awaitCondition(() -> await(client.submit(() -> ide.probeCurrent() != null
					&& ide.probeCurrent().path.equals(path) && ide.probeCurrent().source.equals(initial))),
					"workspace fixture Lua tab did not open");
			var saved = await(client.submit(() -> {
				var snapshot = new java.util.concurrent.atomic.AtomicReference<IdeWorkspaces.Workspace>();
				ImGuiIdeRuntime.inContext(() -> {
					try {
						ide.saveWorkspace("游戏内测试");
						snapshot.set(ide.loadWorkspace("游戏内测试"));
					} catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
				});
				return snapshot.get();
			}));
			require(saved.tabs().active().equals("lua:" + path), "workspace did not save the active Lua tab");
			var remaining = saved.tabs().documents().stream().filter(doc -> !doc.name().equals(path)).toList();
			var hidden = new IdeWorkspaces.Workspace("游戏内测试（隐藏脚本）", saved.layout(), saved.windows(),
					new LuaIdeSession.State(remaining, ""));
			await(client.submit(() -> ide.queueWorkspaceRestore(hidden)));
			awaitCondition(() -> await(client.submit(() -> ide.openDocuments().stream().noneMatch(doc -> doc.path.equals(path)))),
					"workspace did not close the excluded Lua tab");
			await(onClient(client, () -> ScriptManager.overwrite(path, updated)));
			await(client.submit(() -> ide.queueWorkspaceRestore(saved)));
			awaitCondition(() -> await(client.submit(() -> ide.probeCurrent() != null
					&& ide.probeCurrent().path.equals(path) && ide.probeCurrent().source.equals(updated))),
					"workspace did not reopen the tab and read the current Lua source");
			System.out.println("In-world workspace probe passed: saved the active tab, switched layouts, and reopened the Lua script from the server");
		} finally {
			await(onClient(client, () -> ScriptManager.delete(path)));
		}
	}

	private static void verifyLiveCollaboration(Minecraft client, ImGuiIdeScreen ide, Path fixture, Path host) throws Exception {
		String name = fixture.getFileName() + "-collab";
		var lua = wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Kind.LUA;
		String original = "return 1\n", automatic = "-- 自动保存\n" + original;
		await(onClient(client, () -> ScriptManager.overwrite(name, original)));
		try {
			require(!await(client.submit(CollaborationClient::enabled)), "collaboration default is off");
			try {
				await(onClient(client, () -> ScriptManager.collaborationSave(lua, name, original, automatic)));
				throw new AssertionError("server accepted a live save while disabled");
			} catch (ExecutionException expected) { }
			await(onClient(client, () -> ScriptManager.collaborationConfig(true)));
			awaitCondition(() -> await(client.submit(CollaborationClient::enabled)), "server toggle did not reach client");
			await(client.submit(() -> ide.open(ImGuiIdeDocument.Kind.LUA, name, true)));
			awaitCondition(() -> await(client.submit(() -> ide.openDocuments().stream()
					.anyMatch(doc -> doc.path.equals(name) && doc.backend != null))), "Lua collaboration tab did not open");
			var document = await(client.submit(() -> ide.openDocuments().stream()
					.filter(doc -> doc.path.equals(name)).findFirst().orElseThrow()));
			await(client.submit(() -> ImGuiIdeRuntime.inContext(() -> document.insert("-- 自动保存\n"))));
			awaitCondition(() -> automatic.equals(wiki.ica.xiaomiao.mcluaide.server.ServerScriptManager.read(name)),
					"Lua was not saved without Ctrl+S");
			awaitCondition(() -> await(client.submit(() -> document.saved.equals(automatic))), "Lua save acknowledgement not applied");
			require(await(client.submit(() -> CollaborationClient.latest(lua, name) == null)), "the editing player received their own hint");
			try {
				await(onClient(client, () -> ScriptManager.collaborationSave(lua, name, original, "stale draft")));
				throw new AssertionError("stale collaboration save changed the file");
			} catch (ExecutionException expected) {
				require(ScriptManager.isConflict(expected), "server did not identify the stale save");
			}
			String fromPeer = automatic.replace("return 1", "return 2");
			await(onClient(client, () -> ScriptManager.collaborationSave(lua, name, automatic, fromPeer)));
			await(client.submit(() -> CollaborationClient.receive(
					new wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Change(lua, name, "Peer", fromPeer))));
			awaitCondition(() -> await(client.submit(() -> document.source.equals(fromPeer) && document.collaborationHighlight != null
					&& "Peer".equals(document.collaborationHighlight.author()))),
					"an incoming edit did not update the editor and author");
			require(await(client.submit(() -> document.collaborationHighlight.nextLine(0) == 1
					&& document.collaborationHighlight.nextLine(2) == -1)), "a peer edit should highlight only its changed line");
			await(client.submit(() -> {
				String peer = document.collaborationHighlight.author();
				int fallback = ide.collaborationDefaultColor(), custom = 0x705588CC;
				try {
					require(CollaborationColors.save(peer, custom)
							&& CollaborationColors.background(peer, fallback) == custom, "peer color did not apply to an existing highlight");
					require(CollaborationColors.cursor(custom) == 0xFFAA7733, "custom peer caret does not use the inverse color");
				} finally {
					require(CollaborationColors.save(peer, null)
							&& CollaborationColors.background(peer, fallback) == fallback, "peer color reset did not restore the default");
				}
				String hash = wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges.hash(document.saved);
				for (int offset : new int[] {2, 7}) {
					EditPresenceClient.receive("{\"others\":[{\"kind\":\"lua\",\"path\":\"" + name
							+ "\",\"player\":\"Peer\",\"dirty\":false,\"cursor\":" + offset + ",\"base\":\"" + hash + "\"}]}");
					require(EditPresenceClient.carets("lua", name, document.source, document.saved)
							.equals(List.of(new EditPresenceClient.RemoteCaret("Peer", offset))),
							"incoming caret did not move to the new position");
				}
			}));
			var hovered = NativeCodeArea.class.getDeclaredField("collaborationHovered");
			hovered.setAccessible(true);
			await(client.submit(() -> ImGuiIdeRuntime.inContext(() -> {
				try { hovered.set(ide.probeWorkspace().codeArea, document); }
				catch (IllegalAccessException failure) { throw new AssertionError(failure); }
				require(ide.keyPressed(new net.minecraft.client.input.KeyEvent(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0)),
						"ESC did not consume the collaboration hint");
				require(document.collaborationHighlight == null && CollaborationClient.latest(lua, name).dismissed()
						&& client.screen == ide, "ESC should dismiss only the current highlight");
			})));
			await(client.submit(() -> ImGuiIdeRuntime.inContext(() -> {
				var editor = ide.probeWorkspace().fileDocuments.probeText(host.toString());
				editor.setCursor(0, 0);
				editor.replaceTextInCurrentCursor("自动");
			})));
			awaitCondition(() -> Files.readString(host).startsWith("自动中文Minecraft"),
					"server file editor was not saved without Ctrl+S");
			verifyCollaborationPackFiles(client, fixture.getFileName().toString().replace('-', '_'));
			System.out.println("Live collaboration probe passed: off by default, replicated toggle, Lua and host autosave, stale save, and incoming source/author");
		} finally {
			await(onClient(client, () -> ScriptManager.collaborationConfig(false)));
			await(onClient(client, () -> ScriptManager.delete(name)));
		}
	}

	private static void verifyCollaborationPackFiles(Minecraft client, String name) throws Exception {
		var datapack = wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Kind.DATAPACK;
		var resourcepack = wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Kind.RESOURCEPACK;
		await(onClient(client, () -> ScriptManager.createDatapack(name)));
		String dataJson = name + "/data/" + name + "/tags/item/collab.json";
		try {
			await(onClient(client, () -> ScriptManager.createDatapackFile(dataJson, "{}")));
			await(onClient(client, () -> ScriptManager.collaborationSave(datapack, dataJson, "{}", "{\n")));
			require(await(onClient(client, () -> ScriptManager.readDatapackFile(dataJson))).equals("{\n"),
					"datapack collaborative edits must preserve in-progress text");
		} finally {
			await(onClient(client, () -> ScriptManager.deleteDatapackPath(name)));
		}
		String resource = name + "/assets/" + name + "/lang/test.lang";
		await(onClient(client, () -> ScriptManager.collaborationSave(resourcepack, resource, "", "hello=你好")));
		require(await(onClient(client, () -> ScriptManager.collaborationResource(resource))).equals("hello=你好"),
				"resource source did not persist on the server");
		require(await(onClient(client, ScriptManager::collaborationResources)).stream()
				.anyMatch(file -> !file.directory() && file.path().equals(resource)), "shared resource is absent from the explorer");
	}

	private static void awaitCondition(Checked condition, String error) throws Exception {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!condition.get()) {
			if (System.nanoTime() > end) throw new AssertionError(error);
			Thread.sleep(20);
		}
	}

	@FunctionalInterface private interface Checked { boolean get() throws Exception; }

	private static Directory list(ClientPacketListener connection, String path) throws Exception {
		return JSON.fromJson(await(ScriptManager.fileTransfer(connection, "list", Request.path(Scope.HOST, path))), Directory.class);
	}

	private static <T> CompletableFuture<T> onClient(Minecraft client,
			java.util.function.Supplier<CompletableFuture<T>> action) {
		var result = new CompletableFuture<T>();
		client.execute(() -> {
			try {
				action.get().whenComplete((value, error) -> {
					if (error == null) result.complete(value); else result.completeExceptionally(error);
				});
			} catch (RuntimeException error) { result.completeExceptionally(error); }
		});
		return result;
	}

	private static <T> T await(CompletableFuture<T> future) throws Exception { return future.get(15, TimeUnit.SECONDS); }
	private static void require(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
