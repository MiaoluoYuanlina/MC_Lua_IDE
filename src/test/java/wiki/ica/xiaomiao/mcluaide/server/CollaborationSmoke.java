package wiki.ica.xiaomiao.mcluaide.server;

import com.google.gson.JsonParser;
import wiki.ica.xiaomiao.mcluaide.network.LuaBreakpoints;
import wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration;
import wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Audit log (record, rotate, read newest first) and multi-administrator editing (presence, conflict-checked saves). */
public final class CollaborationSmoke {
	private static int checks;

	public static void main(String[] args) throws Exception {
		audit(); presence(); checkedSaves(); liveSaves(); snapshots();
		System.out.println("Collaboration smoke passed: " + checks + " checks; audit log, presence, conflict-checked saves and workspace snapshots");
	}

	private static void liveSaves() {
		String base = LuaTextChanges.hash("");
		var edit = new LuaCollaboration.Save(LuaCollaboration.Kind.LUA, base, "中文\nreturn true\n");
		require(LuaCollaboration.Save.decode(edit.encode()).equals(edit), "live save retains exact UTF-8 source");
		var empty = new LuaCollaboration.Save(LuaCollaboration.Kind.DATAPACK, base, "");
		require(LuaCollaboration.Save.decode(empty.encode()).equals(empty), "live save can remove all text");
		LuaCollaborationService.checkBase("", base);
		LuaCollaborationService.checkBase(null, base);
		try {
			LuaCollaborationService.checkBase("different", base);
			throw new AssertionError("stale live save was accepted");
		} catch (IllegalStateException conflict) {
			require(conflict.getMessage().startsWith(LuaEditPresence.CONFLICT), "stale live save reports the editor conflict");
		}
	}

	private static void require(boolean condition, String message) { checks++; if (!condition) throw new AssertionError(message); }

	private static void audit() throws Exception {
		Path directory = Files.createTempDirectory("mc-lua-ide-audit");
		LuaAuditLog.useDirectoryForTests(directory);
		UUID alex = UUID.randomUUID();
		LuaAuditLog.record("Alex", alex, "SAVE", "shop/main", "requested");
		LuaAuditLog.record("Alex", alex, "RUN", "shop/main\nwith a newline", "failed: boom");
		LuaAuditLog.record("console", null, "COMMAND_STOP", "", "ok");
		var entries = JsonParser.parseString(LuaAuditLog.recent(10)).getAsJsonArray();
		require(entries.size() == 3, "three entries");
		require(entries.get(0).getAsJsonObject().get("action").getAsString().equals("COMMAND_STOP"), "newest first");
		require(entries.get(1).getAsJsonObject().get("target").getAsString().equals("shop/main with a newline"), "one line per entry");
		require(entries.get(2).getAsJsonObject().get("uuid").getAsString().equals(alex.toString()), "player id kept");
		require(JsonParser.parseString(LuaAuditLog.recent(2)).getAsJsonArray().size() == 2, "limit respected");
		String long_ = "x".repeat(2000);
		for (int i = 0; i < 3000; i++) LuaAuditLog.record("Alex", alex, "SAVE", long_, "ok");
		require(Files.size(directory.resolve("audit.log")) <= 1_048_576, "the current file stays under 1 MB");
		require(Files.exists(directory.resolve("audit.log.1")), "full files are rotated");
		require(JsonParser.parseString(LuaAuditLog.recent(300)).getAsJsonArray().size() == 300, "reading continues into rotated files");
		require(JsonParser.parseString(LuaAuditLog.recent(1)).getAsJsonArray().get(0).getAsJsonObject().get("target").getAsString().length() <= 301, "long text is clipped");
	}

	private static void presence() {
		UUID a = UUID.randomUUID(), b = UUID.randomUUID();
		LuaEditPresence.report(a, "Alex", "{\"files\":[{\"kind\":\"lua\",\"path\":\"shop/main\",\"dirty\":true},{\"kind\":\"evil\",\"path\":\"x\"}]}");
		var seenByB = JsonParser.parseString(LuaEditPresence.report(b, "Bo", "{\"files\":[]}")).getAsJsonObject().getAsJsonArray("others");
		require(seenByB.size() == 1, "Bo sees Alex's one valid file (unknown kinds are dropped)");
		var file = seenByB.get(0).getAsJsonObject();
		require(file.get("player").getAsString().equals("Alex") && file.get("path").getAsString().equals("shop/main") && file.get("dirty").getAsBoolean(), "file, player and unsaved flag");
		var seenByA = JsonParser.parseString(LuaEditPresence.report(a, "Alex", "{\"files\":[]}")).getAsJsonObject().getAsJsonArray("others");
		require(seenByA.isEmpty(), "Bo has nothing open, and Alex never sees himself");
		LuaEditPresence.disconnected(a);
		require(JsonParser.parseString(LuaEditPresence.report(b, "Bo", "{}")).getAsJsonObject().getAsJsonArray("others").isEmpty(), "a disconnected player disappears");
		String base = LuaTextChanges.hash("hello");
		String live = "{\"live\":true,\"files\":[{\"kind\":\"lua\",\"path\":\"shop/main\",\"dirty\":false}]}";
		LuaEditPresence.report(a, "Alex", live.replace("\"dirty\":false", "\"dirty\":false,\"cursor\":4,\"base\":\"" + base + "\""),
				true, ignored -> true);
		var cursors = JsonParser.parseString(LuaEditPresence.report(b, "Bo", live, true, ignored -> true))
				.getAsJsonObject().getAsJsonArray("others");
		require(cursors.size() == 1 && cursors.get(0).getAsJsonObject().get("cursor").getAsInt() == 4
				&& cursors.get(0).getAsJsonObject().get("base").getAsString().equals(base), "same-file caret and version reach another administrator");
		require(JsonParser.parseString(LuaEditPresence.report(b, "Bo", live.replace("shop/main", "different"), true, ignored -> true))
				.getAsJsonObject().getAsJsonArray("others").isEmpty(), "live reports are scoped to open files");
		require(JsonParser.parseString(LuaEditPresence.report(b, "Bo", live, true, ignored -> false))
				.getAsJsonObject().getAsJsonArray("others").isEmpty(), "revoked editors are excluded");
		require(!JsonParser.parseString(LuaEditPresence.report(b, "Bo", live, false, ignored -> true))
				.getAsJsonObject().getAsJsonArray("others").get(0).getAsJsonObject().has("cursor"),
				"legacy presence carries no caret position");
		LuaEditPresence.disconnected(a);
		LuaEditPresence.disconnected(b);
	}

	private static void checkedSaves() throws Exception {
		Map<String, String> disk = new HashMap<>();
		LuaEditPresence.Reader reader = name -> disk.getOrDefault(name, "");
		LuaEditPresence.Writer writer = disk::put;
		LuaEditPresence.saveChecked("new", "Alex", body("", "print(1)"), reader, writer);
		require(disk.get("new").equals("print(1)"), "a new file saves with an empty base");
		String v1 = LuaBreakpoints.hash("print(1)");
		LuaEditPresence.saveChecked("new", "Alex", body(v1, "print(2)"), reader, writer);
		require(disk.get("new").equals("print(2)"), "a save based on the current version succeeds");
		boolean refused = false;
		try { LuaEditPresence.saveChecked("new", "Bo", body(v1, "print(3)"), reader, writer); }
		catch (IllegalStateException conflict) { refused = conflict.getMessage().startsWith(LuaEditPresence.CONFLICT) && conflict.getMessage().contains("Alex"); }
		require(refused, "a save based on an older version is refused and names who saved last");
		require(disk.get("new").equals("print(2)"), "the refused save changed nothing");
		LuaEditPresence.saveChecked("new", "Bo", body(v1, "print(2)"), reader, writer);
		require(disk.get("new").equals("print(2)"), "saving the same text as on disk is not a conflict");
		refused = false;
		try { LuaEditPresence.saveChecked("new", "Bo", body("", "other"), reader, writer); } catch (IllegalStateException conflict) { refused = true; }
		require(refused, "claiming a new file that already exists is refused");
	}

	private static void snapshots() throws Exception {
		Path root = Files.createTempDirectory("mc-lua-ide-snapshots");
		LuaWorkspaceSnapshots.useDirectoryForTests(root);
		Path scripts = root.resolve("scripts");
		Files.createDirectories(scripts.resolve("lib"));
		Files.writeString(scripts.resolve("main.lua"), "print('v1')");
		Files.writeString(scripts.resolve("lib/util.lua"), "return {}");
		Files.writeString(root.resolve("snapshots.properties"), "enabled=true\nintervalMinutes=30\nkeep=4\n");

		String first = LuaWorkspaceSnapshots.create("auto", false);
		require(!first.isEmpty(), "the first automatic snapshot is taken");
		require(LuaWorkspaceSnapshots.create("auto", false).isEmpty(), "an unchanged workspace is not snapshotted again");
		String manual = LuaWorkspaceSnapshots.create("manual", true);
		require(manual.endsWith("-manual.zip") && !manual.equals(first), "a manual snapshot is always taken: " + manual);

		Files.writeString(scripts.resolve("main.lua"), "print('v2, broken')");
		Files.writeString(scripts.resolve("extra.lua"), "-- added later");
		String backup = LuaWorkspaceSnapshots.restore(first);
		require(backup.endsWith("-before-restore.zip"), "restoring first snapshots the current scripts");
		require(Files.readString(scripts.resolve("main.lua")).equals("print('v1')") && Files.exists(scripts.resolve("lib/util.lua")), "the snapshot content is back");
		require(!Files.exists(scripts.resolve("extra.lua")), "files added after the snapshot are gone after a restore");
		LuaWorkspaceSnapshots.restore(backup);
		require(Files.readString(scripts.resolve("main.lua")).equals("print('v2, broken')") && Files.exists(scripts.resolve("extra.lua")), "a restore can be undone");

		var listed = JsonParser.parseString(LuaWorkspaceSnapshots.list()).getAsJsonObject();
		require(listed.get("keep").getAsInt() == 4 && listed.getAsJsonArray("snapshots").size() <= 4, "only the configured number of snapshots is kept");
		require(listed.getAsJsonArray("snapshots").get(0).getAsJsonObject().get("kind").getAsString().equals("before-restore"), "newest first");

		boolean refused = false;
		try { LuaWorkspaceSnapshots.restore("../../etc/passwd"); } catch (IllegalArgumentException invalid) { refused = true; }
		require(refused, "snapshot names are validated");
		Path evil = root.resolve("snapshots").resolve("scripts-2000-01-01_00-00-00.zip");
		try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(evil))) {
			zip.putNextEntry(new java.util.zip.ZipEntry("../escaped.lua")); zip.write("x".getBytes()); zip.closeEntry();
		}
		refused = false;
		try { LuaWorkspaceSnapshots.restore(evil.getFileName().toString()); } catch (java.io.IOException invalid) { refused = invalid.getMessage().contains("无效路径"); }
		require(refused && !Files.exists(root.resolve("escaped.lua")), "entries that would leave the folder are refused");
		require(Files.readString(scripts.resolve("main.lua")).equals("print('v2, broken')"), "a refused restore leaves the scripts alone");
	}

	private static String body(String base, String source) {
		var json = new com.google.gson.JsonObject();
		json.addProperty("base", base); json.addProperty("source", source);
		return json.toString();
	}
}
