package wiki.ica.xiaomiao.mcluaide.client;

import wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges;

import java.util.BitSet;

/** Line numbers refer to the text that was shown after the incoming change was applied. */
final class CollaborationHighlight {
	private final String author, source;
	private final BitSet lines;

	private CollaborationHighlight(String author, String source, BitSet lines) {
		this.author = author;
		this.source = source;
		this.lines = lines;
	}

	static CollaborationHighlight between(String author, String before, String after) {
		if (author.isEmpty() || before.equals(after)) return null;
		var lines = new BitSet();
		int offset = 0, line = 0;
		for (var edit : LuaTextChanges.between(before, after)) {
			while (offset < edit.start()) if (after.charAt(offset++) == '\n') line++;
			if (edit.start() == edit.end()) {
				if (!sameLine(before, edit.oldStart(), after, offset) && !sameLine(before, edit.oldEnd(), after, offset))
					lines.set(line);
				continue;
			}
			boolean alignedLines = newlineCount(before, edit.oldStart(), edit.oldEnd())
					== newlineCount(after, edit.start(), edit.end());
			int oldOffset = edit.oldStart();
			while (offset < edit.end()) {
				if (!alignedLines || !sameLine(before, oldOffset, after, offset)) lines.set(line);
				int newline = after.indexOf('\n', offset);
				if (newline < 0 || newline >= edit.end()) {
					offset = edit.end();
				} else {
					offset = newline + 1;
					line++;
					if (alignedLines) oldOffset = before.indexOf('\n', oldOffset) + 1;
				}
			}
		}
		return lines.isEmpty() ? null : new CollaborationHighlight(author, after, lines);
	}

	private static int newlineCount(String text, int start, int end) {
		int count = 0;
		for (int index = start; index < end; index++) if (text.charAt(index) == '\n') count++;
		return count;
	}

	private static boolean sameLine(String oldText, int oldOffset, String newText, int newOffset) {
		int oldStart = oldText.lastIndexOf('\n', oldOffset - 1) + 1;
		int newStart = newText.lastIndexOf('\n', newOffset - 1) + 1;
		int oldEnd = oldText.indexOf('\n', oldOffset), newEnd = newText.indexOf('\n', newOffset);
		int oldLength = (oldEnd < 0 ? oldText.length() : oldEnd) - oldStart;
		int newLength = (newEnd < 0 ? newText.length() : newEnd) - newStart;
		return oldLength == newLength && oldText.regionMatches(oldStart, newText, newStart, newLength);
	}

	String author() { return author; }
	boolean matches(String text) { return source.equals(text); }
	boolean marks(int zeroBasedLine) { return zeroBasedLine >= 0 && lines.get(zeroBasedLine); }
	int nextLine(int from) { return lines.nextSetBit(from); }
}
