package wiki.ica.xiaomiao.mcluaide.client;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;

/** Explorer's CF_HDROP and Preferred DropEffect formats. Calls run on a single native thread per operation. */
final class WindowsFileClipboard {
	private static final int DROP_FILES = 15;
	private static final int MOVE = 2, COPY = 1;
	private static final int DROPFILES_BYTES = 20;
	private static final int MAX_FILES = 4096;
	private static final User32 USER = Native.load("user32", User32.class);
	private static final Kernel32 KERNEL = Native.load("kernel32", Kernel32.class);
	private static final Shell32 SHELL = Native.load("shell32", Shell32.class);
	private static final int EFFECT = USER.RegisterClipboardFormatW(new WString("Preferred DropEffect"));
	private static final int TOKEN = USER.RegisterClipboardFormatW(new WString("MC Lua IDE File Clipboard"));

	private WindowsFileClipboard() { }

	static SystemFileClipboard.Files read() throws IOException {
		open(null);
		try { return readOpen(); }
		finally { USER.CloseClipboard(); }
	}

	static void write(SystemFileClipboard.Files files, long window) throws IOException {
		if (files.paths().isEmpty()) throw new IOException("没有可导出的文件");
		var paths = new StringBuilder();
		for (Path path : files.paths()) paths.append(path.toAbsolutePath()).append('\0');
		byte[] names = paths.append('\0').toString().getBytes(StandardCharsets.UTF_16LE);
		byte[] drop = ByteBuffer.allocate(DROPFILES_BYTES + names.length).order(ByteOrder.LITTLE_ENDIAN)
				.putInt(DROPFILES_BYTES).putInt(0).putInt(0).putInt(0).putInt(1).put(names).array();
		byte[] effect = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(files.cut() ? MOVE : COPY).array();
		var marker = (files.token() + "\0").getBytes(StandardCharsets.US_ASCII);
		try (var fileData = new ClipboardMemory(drop); var effectData = new ClipboardMemory(effect);
			 var tokenData = new ClipboardMemory(marker)) {
			open(owner(window));
			try {
				if (!USER.EmptyClipboard()) throw failure("无法清空 Windows 剪贴板");
				fileData.publish(DROP_FILES);
				effectData.publish(EFFECT);
				if (!files.token().isEmpty()) tokenData.publish(TOKEN);
			} finally { USER.CloseClipboard(); }
		}
	}

	static void clearIfCurrent(SystemFileClipboard.Files expected, long window) throws IOException {
		open(owner(window));
		try {
			if (readOpen().equals(expected) && !USER.EmptyClipboard()) throw failure("无法清空 Windows 剪贴板");
		} finally { USER.CloseClipboard(); }
	}

	private static Pointer owner(long window) throws IOException {
		if (window == 0) throw new IOException("Windows 游戏窗口不可用");
		return new Pointer(window);
	}

	private static SystemFileClipboard.Files readOpen() throws IOException {
		Pointer drop = USER.GetClipboardData(DROP_FILES);
		if (drop == null) return SystemFileClipboard.Files.empty();
		int count = SHELL.DragQueryFileW(drop, -1, null, 0);
		if (count < 0 || count > MAX_FILES) throw new IOException("Windows 剪贴板文件数量超出范围");
		var paths = new ArrayList<Path>(count);
		for (int index = 0; index < count; index++) {
			int size = SHELL.DragQueryFileW(drop, index, null, 0);
			if (size <= 0 || size > 32767) continue;
			var filename = new char[size + 1];
			if (SHELL.DragQueryFileW(drop, index, filename, filename.length) == 0) continue;
			try {
				Path path = Path.of(Native.toString(filename));
				if (path.isAbsolute()) paths.add(path);
			} catch (InvalidPathException ignored) { }
		}
		int effect = readEffect();
		return new SystemFileClipboard.Files(paths, (effect & MOVE) != 0 && (effect & COPY) == 0, readToken());
	}

	private static int readEffect() {
		Pointer handle = USER.GetClipboardData(EFFECT);
		if (handle == null || KERNEL.GlobalSize(handle) < 4) return COPY;
		Pointer memory = KERNEL.GlobalLock(handle);
		if (memory == null) return COPY;
		try { return memory.getInt(0); }
		finally { KERNEL.GlobalUnlock(handle); }
	}

	private static String readToken() {
		Pointer handle = USER.GetClipboardData(TOKEN);
		if (handle == null) return "";
		long size = KERNEL.GlobalSize(handle);
		if (size < 1 || size > 128) return "";
		Pointer memory = KERNEL.GlobalLock(handle);
		if (memory == null) return "";
		try {
			byte[] bytes = memory.getByteArray(0, (int) size);
			int length = 0;
			while (length < bytes.length && bytes[length] != 0) length++;
			return new String(bytes, 0, length, StandardCharsets.US_ASCII);
		} finally { KERNEL.GlobalUnlock(handle); }
	}

	private static void open(Pointer window) throws IOException {
		for (int retry = 0; retry < 12; retry++) {
			if (USER.OpenClipboard(window)) return;
			try { Thread.sleep(20); }
			catch (InterruptedException error) {
				Thread.currentThread().interrupt();
				throw new IOException("等待 Windows 剪贴板时被中断", error);
			}
		}
		throw failure("Windows 剪贴板正在使用");
	}

	private static IOException failure(String message) {
		return new IOException(message + " (Win32 " + Native.getLastError() + ")");
	}

	private static final class ClipboardMemory implements AutoCloseable {
		private Pointer handle;
		ClipboardMemory(byte[] content) throws IOException {
			handle = KERNEL.GlobalAlloc(2, content.length); // GMEM_MOVEABLE
			if (handle == null) throw failure("无法分配 Windows 剪贴板内存");
			Pointer data = KERNEL.GlobalLock(handle);
			if (data == null) { close(); throw failure("无法访问 Windows 剪贴板内存"); }
			try { data.write(0, content, 0, content.length); }
			finally { KERNEL.GlobalUnlock(handle); }
		}
		void publish(int format) throws IOException {
			if (USER.SetClipboardData(format, handle) == null) throw failure("无法写入 Windows 文件剪贴板");
			handle = null; // Windows owns it now.
		}
		@Override public void close() { if (handle != null) KERNEL.GlobalFree(handle); handle = null; }
	}

	private interface User32 extends StdCallLibrary {
		boolean OpenClipboard(Pointer window);
		boolean CloseClipboard();
		boolean EmptyClipboard();
		Pointer GetClipboardData(int format);
		Pointer SetClipboardData(int format, Pointer data);
		int RegisterClipboardFormatW(WString name);
	}
	private interface Kernel32 extends StdCallLibrary {
		Pointer GlobalAlloc(int flags, long bytes);
		Pointer GlobalLock(Pointer handle);
		boolean GlobalUnlock(Pointer handle);
		Pointer GlobalFree(Pointer handle);
		long GlobalSize(Pointer handle);
	}
	private interface Shell32 extends StdCallLibrary {
		int DragQueryFileW(Pointer drop, int index, char[] filename, int capacity);
	}
}
