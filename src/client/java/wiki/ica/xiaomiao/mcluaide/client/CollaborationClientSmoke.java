package wiki.ica.xiaomiao.mcluaide.client;

import wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration;
import wiki.ica.xiaomiao.mcluaide.network.LuaCollaboration.Kind;

final class CollaborationClientSmoke {
	public static void main(String[] args) {
		require("local\nkeep\nremote\n".equals(CollaborationClient.merge("a\nkeep\nb\n",
				"local\nkeep\nb\n", "a\nkeep\nremote\n")), "disjoint edits merge");
		require(CollaborationClient.merge("print(1)", "print(2)", "print(3)") == null, "overlapping edits stay unresolved");
		require("其他\n😃".equals(CollaborationClient.merge("原文\n😃", "原文\n😃", "其他\n😃")), "a clean editor adopts Unicode source");
		require("new".equals(CollaborationClient.merge("old", "new", "new")), "identical edits are applied once");
		String before = "first\n旧值 😃\nlast\n";
		String after = "first\n新值 😃\nlast\n";
		var highlight = CollaborationHighlight.between("Bo", before, after);
		require(highlight != null && highlight.author().equals("Bo") && highlight.matches(after)
				&& highlight.nextLine(0) == 1 && highlight.nextLine(2) == -1, "one Unicode edit marks only its row");
		require(!highlight.matches("prefixed\n" + after), "a mark cannot be drawn on a different text layout");
		var insertion = CollaborationHighlight.between("Bo", "first\nlast\n", "first\nnew\nlast\n");
		require(insertion != null && insertion.nextLine(0) == 1 && insertion.nextLine(2) == -1,
				"adding a line leaves the next unchanged line unmarked");
		require(CollaborationHighlight.between("Bo", "first\nremove\nlast\n", "first\nlast\n") == null,
				"deleting a whole line does not mark its unchanged neighbor");
		var deletion = CollaborationHighlight.between("Bo", "first\nvalue\nlast", "first\nvale\nlast");
		require(deletion != null && deletion.nextLine(0) == 1 && deletion.nextLine(2) == -1,
				"deleting a character marks the changed row");
		var merged = CollaborationClient.merge("local old\nkeep\npeer old\n", "local new\nkeep\npeer old\n",
				"local old\nkeep\npeer new\n");
		var peer = CollaborationHighlight.between("Bo", "local new\nkeep\npeer old\n", merged);
		require(peer != null && peer.nextLine(0) == 2 && peer.nextLine(3) == -1,
				"disjoint merge does not credit local edits to the peer");
		require(CollaborationHighlight.between("Bo", before, before) == null, "unchanged text creates no annotation");
		var repeated = CollaborationHighlight.between("Bo", "a1\nrepeat\nrepeat\nz1", "a2\nrepeat\nrepeat\nz2");
		require(repeated != null && repeated.nextLine(0) == 0 && repeated.nextLine(1) == 3,
				"identical repeated lines are not highlighted between separate edits");
		var first = new LuaCollaboration.Change(Kind.LUA, "a", "Alex", "return 1");
		CollaborationClient.receive(first);
		require(CollaborationClient.latest(Kind.LUA, "a") == null, "off by default");
		CollaborationClient.state(true);
		require(CollaborationColors.cursor(0x70402010) == 0xFFBFDFEF, "caret uses the inverse RGB and remains opaque");
		require(NativeCodeArea.caretOpacity(true, 0) == 1 && NativeCodeArea.caretOpacity(true, 625_000_000L) < 0.2f
				&& NativeCodeArea.caretOpacity(true, 1_250_000_000L) == 1, "caret opacity cycles independently of presence packets");
		require(NativeCodeArea.caretOpacity(false, 625_000_000L) == 1, "disabling blink keeps the caret fully visible");
		String saved = "first\nsecond";
		EditPresenceClient.receive("{\"others\":[{\"kind\":\"lua\",\"path\":\"a\",\"player\":\"Bo\",\"dirty\":true,"
				+ "\"cursor\":7,\"base\":\"" + wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges.hash(saved) + "\"}]}");
		require(EditPresenceClient.carets("lua", "a", "new\n" + saved, saved)
				.equals(java.util.List.of(new EditPresenceClient.RemoteCaret("Bo", 11))),
				"the peer caret shifts when this viewer has inserted a line locally");
		require(EditPresenceClient.carets("lua", "a", "other version", "other version").isEmpty()
				&& EditPresenceClient.carets("lua", "another", saved, saved).isEmpty(),
				"older versions and other files do not display the caret");
		EditPresenceClient.disconnected();
		CollaborationClient.receive(first);
		long revision = CollaborationClient.latest(Kind.LUA, "a").revision();
		CollaborationClient.dismiss(Kind.LUA, "a", revision);
		require(CollaborationClient.latest(Kind.LUA, "a").dismissed(), "dismiss this update");
		CollaborationClient.receive(new LuaCollaboration.Change(Kind.LUA, "a", "Bo", "return 2"));
		require(CollaborationClient.latest(Kind.LUA, "a").authorAfter(0).isEmpty()
				&& CollaborationClient.latest(Kind.LUA, "a").authorAfter(revision).equals("Bo"),
				"batched updates from different editors do not attribute an older edit to the latest author");
		CollaborationClient.dismiss(Kind.LUA, "a", revision);
		require(!CollaborationClient.latest(Kind.LUA, "a").dismissed(), "the next editor's update still shows");
		CollaborationClient.disconnected();
		require(!CollaborationClient.supported() && CollaborationClient.latest(Kind.LUA, "a") == null,
				"another server never sees previous updates");
		System.out.println("Live collaboration client checks passed.");
	}

	private static void require(boolean condition, String name) {
		if (!condition) throw new AssertionError(name);
	}
}
