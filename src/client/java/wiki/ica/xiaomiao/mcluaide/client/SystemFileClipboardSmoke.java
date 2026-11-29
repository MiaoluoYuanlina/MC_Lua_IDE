package wiki.ica.xiaomiao.mcluaide.client;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;

import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class SystemFileClipboardSmoke {
	public static void main(String[] arguments) throws Exception {
		switch (arguments.length == 0 ? "formats" : arguments[0]) {
			case "formats" -> formats();
			case "windows" -> windows();
			case "x11" -> x11();
			case "x11-read" -> {
				var expected = new SystemFileClipboard.Files(List.of(Path.of("/tmp/中文 file.lua")),
						Boolean.parseBoolean(arguments[2]), arguments[3]);
				require(SystemFileClipboard.decode(x11Clipboard(arguments[1]).getContents(null)).equals(expected),
						"File list and cut token from a separate X11 process");
			}
			default -> throw new IllegalArgumentException("Unknown clipboard test mode");
		}
		System.out.println("File clipboard checks passed.");
		System.exit(0);
	}

	private static void formats() throws Exception {
		Path path = Path.of("中文 file.lua").toAbsolutePath();
		String uri = path.toUri().toASCIIString();
		var cut = new SystemFileClipboard.Files(List.of(path), true);
		var copy = new SystemFileClipboard.Files(List.of(path), false);
		require(SystemFileClipboard.decode(nativeData(Map.of("x-special/gnome-copied-files", "cut\n" + uri))).equals(cut),
				"GNOME cut with an encoded Unicode path");
		require(SystemFileClipboard.decode(nativeData(Map.of("x-special/nautilus-clipboard",
				"x-special/nautilus-clipboard\ncopy\n" + uri))).equals(copy), "Nautilus copy");
		require(SystemFileClipboard.decode(nativeData(Map.of("text/uri-list", "# comment\r\n" + uri + "\r\n",
				"application/x-kde-cutselection", "1"))).equals(cut), "KDE cut");
		require(SystemFileClipboard.decode(nativeData(Map.of("text/uri-list", uri,
				"application/x-kde-cutselection", "0"))).equals(copy), "KDE copy of the same path");
		var owned = new SystemFileClipboard.Files(List.of(path), true, "own-token");
		require(SystemFileClipboard.decode(new SystemFileClipboard.Export(owned)).equals(owned), "Game ownership marker");
		require(SystemFileClipboard.decode(nativeData(Map.of("text/uri-list", uri))).token().isEmpty(),
				"Independent copy must discard a previous ownership marker");
	}

	private static Transferable nativeData(Map<String, String> values) {
		var flavors = values.keySet().stream().map(type -> new DataFlavor(type
				+ (type.startsWith("text/") ? ";class=java.lang.String" : ";class=java.io.InputStream"), type))
				.toArray(DataFlavor[]::new);
		return new Transferable() {
			@Override public DataFlavor[] getTransferDataFlavors() { return flavors.clone(); }
			@Override public boolean isDataFlavorSupported(DataFlavor flavor) {
				return values.containsKey(flavor.getPrimaryType() + "/" + flavor.getSubType());
			}
			@Override public Object getTransferData(DataFlavor flavor) {
				String value = values.get(flavor.getPrimaryType() + "/" + flavor.getSubType());
				return flavor.getRepresentationClass() == String.class ? value
						: new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
			}
		};
	}

	private static void x11() throws Exception {
		String atom = "MC_LUA_IDE_TEST_" + ProcessHandle.current().pid();
		var clipboard = x11Clipboard(atom);
		Path path = Path.of("/tmp/中文 file.lua");
		String uri = path.toUri().toASCIIString();
		var files = new SystemFileClipboard.Files(List.of(path), true, "x11-token");
		x11RoundTrip(clipboard, atom, new SystemFileClipboard.Export(files), true, "x11-token");
		x11RoundTrip(clipboard, atom, nativeData(Map.of("text/uri-list", uri + "\r\n",
				"application/x-kde-cutselection", "1")), true, "");
		x11RoundTrip(clipboard, atom, nativeData(Map.of("x-special/nautilus-clipboard",
				"x-special/nautilus-clipboard\ncopy\n" + uri)), false, "");
	}

	private static void x11RoundTrip(Clipboard clipboard, String atom, Transferable contents, boolean cut, String token)
			throws Exception {
		clipboard.setContents(contents, null);
		Process reader = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED", "-cp", System.getProperty("java.class.path"),
				SystemFileClipboardSmoke.class.getName(), "x11-read", atom, Boolean.toString(cut), token)
				.inheritIO().start();
		try {
			require(reader.waitFor(20, TimeUnit.SECONDS) && reader.exitValue() == 0, "X11 clipboard round trip");
		} finally {
			if (reader.isAlive()) reader.destroyForcibly();
		}
	}

	private static Clipboard x11Clipboard(String atom) throws Exception {
		Toolkit.getDefaultToolkit(); // Initialize the X11 event thread before creating the private selection.
		SystemFileClipboard.registerLinuxFlavors();
		return (Clipboard) Class.forName("sun.awt.X11.XClipboard").getConstructor(String.class, String.class)
				.newInstance(atom, atom);
	}

	private static void windows() throws Exception {
		Win32 user = Native.load("user32", Win32.class);
		Kernel32 kernel = Native.load("kernel32", Kernel32.class);
		Shell32 shell = Native.load("shell32", Shell32.class);
		// This only uses the clipboard of a new, private window station.
		String originalStation = stationName(user, user.GetProcessWindowStation());
		Pointer station = user.CreateWindowStationW(null, 0, 0x000F, null);
		require(station != null, "Create private Windows window station");
		require(user.SetProcessWindowStation(station), "Attach to private Windows window station");
		String privateStation = stationName(user, user.GetProcessWindowStation());
		require(!privateStation.equalsIgnoreCase(originalStation) && !privateStation.equalsIgnoreCase("WinSta0"),
				"Confirm private Windows window station");
		Pointer desktop = user.CreateDesktopW(new WString("Default"), null, null, 0, 0x01FF, null);
		require(desktop != null && user.SetThreadDesktop(desktop), "Private Windows desktop");
		Pointer owner = user.CreateWindowExW(0, new WString("STATIC"), new WString("Clipboard owner"),
				0, 0, 0, 0, 0, null, null, null, null);
		require(owner != null, "Native owner window");
		long hwnd = Pointer.nativeValue(owner);
		Path first = Path.of("C:\\中文 file.lua"), second = Path.of("D:\\other folder");
		int effectFormat = user.RegisterClipboardFormatW(new WString("Preferred DropEffect"));
		require(effectFormat != 0, "Register Explorer effects");
		var cut = new SystemFileClipboard.Files(List.of(first, second), true, "own-cut");
		var ownCopy = new SystemFileClipboard.Files(List.of(first, second), false, "own-copy");
		SystemFileClipboard.write(ownCopy, hwnd);
		require(SystemFileClipboard.read().equals(ownCopy), "Windows copy and ownership round trip");
		SystemFileClipboard.write(cut, hwnd);
		require(user.OpenClipboard(null), "Read native game export");
		try {
			Pointer drop = user.GetClipboardData(15);
			require(drop != null && shell.DragQueryFileW(drop, -1, null, 0) == 2, "CF_HDROP file count");
			var buffer = new char[1024];
			require(shell.DragQueryFileW(drop, 0, buffer, buffer.length) != 0
					&& Native.toString(buffer).equals(first.toString()), "CF_HDROP Unicode path");
			Pointer effect = user.GetClipboardData(effectFormat);
			require(effect != null, "Preferred DropEffect exists");
			Pointer value = kernel.GlobalLock(effect);
			require(value != null, "Read Preferred DropEffect");
			try { require(value.getInt(0) == 2, "Explorer move flag"); }
			finally { kernel.GlobalUnlock(effect); }
		} finally { user.CloseClipboard(); }
		require(SystemFileClipboard.read().equals(cut), "Windows cut and ownership round trip");

		require(user.OpenClipboard(owner), "Publish independent Explorer-style data");
		try {
			require(user.EmptyClipboard(), "Reset private clipboard");
			byte[] names = (first + "\0" + second + "\0\0").getBytes(StandardCharsets.UTF_16LE);
			var drop = ByteBuffer.allocate(20 + names.length).order(ByteOrder.LITTLE_ENDIAN)
					.putInt(20).putInt(0).putInt(0).putInt(0).putInt(1).put(names).array();
			publish(user, kernel, 15, drop);
			publish(user, kernel, effectFormat, new byte[] {5, 0, 0, 0}); // Explorer copy can include the link flag.
		} finally { user.CloseClipboard(); }
		var copy = new SystemFileClipboard.Files(List.of(first, second), false);
		require(SystemFileClipboard.read().equals(copy), "Independent copy of the same paths");
		SystemFileClipboard.clearIfCurrent(cut, hwnd);
		require(SystemFileClipboard.read().equals(copy), "A stale cut cannot clear the new copy");
		require(user.OpenClipboard(owner), "Update private clipboard to Explorer-style cut");
		try {
			Pointer effect = user.GetClipboardData(effectFormat);
			Pointer value = kernel.GlobalLock(effect);
			require(value != null, "Access independent drop effect");
			try { value.setInt(0, 2); }
			finally { kernel.GlobalUnlock(effect); }
		} finally { user.CloseClipboard(); }
		var externalCut = new SystemFileClipboard.Files(List.of(first, second), true);
		require(SystemFileClipboard.read().equals(externalCut), "Independent Explorer-style cut");
		SystemFileClipboard.clearIfCurrent(externalCut, hwnd);
		require(SystemFileClipboard.read().paths().isEmpty(), "Completed cut clears private clipboard");
	}

	private static void publish(Win32 user, Kernel32 kernel, int format, byte[] bytes) {
		Pointer handle = kernel.GlobalAlloc(2, bytes.length);
		require(handle != null, "Allocate private clipboard data");
		Pointer memory = kernel.GlobalLock(handle);
		require(memory != null, "Lock private clipboard data");
		memory.write(0, bytes, 0, bytes.length);
		kernel.GlobalUnlock(handle);
		require(user.SetClipboardData(format, handle) != null, "Publish private clipboard data");
	}

	private static String stationName(Win32 user, Pointer station) {
		var name = new char[256];
		require(station != null && user.GetUserObjectInformationW(station, 2, name, name.length * 2,
				new IntByReference()), "Read Windows window station name");
		return Native.toString(name);
	}

	private static void require(boolean condition, String message) {
		if (!condition) throw new AssertionError(message + " (native error " + Native.getLastError() + ")");
	}

	private interface Win32 extends StdCallLibrary {
		Pointer CreateWindowStationW(WString name, int flags, int access, Pointer security);
		boolean SetProcessWindowStation(Pointer station);
		Pointer GetProcessWindowStation();
		boolean GetUserObjectInformationW(Pointer station, int index, char[] info, int size, IntByReference needed);
		Pointer CreateDesktopW(WString name, Pointer device, Pointer mode, int flags, int access, Pointer security);
		boolean SetThreadDesktop(Pointer desktop);
		Pointer CreateWindowExW(int extended, WString type, WString name, int style, int x, int y,
				int width, int height, Pointer parent, Pointer menu, Pointer module, Pointer parameter);
		boolean OpenClipboard(Pointer window);
		boolean CloseClipboard();
		boolean EmptyClipboard();
		Pointer GetClipboardData(int format);
		Pointer SetClipboardData(int format, Pointer data);
		int RegisterClipboardFormatW(WString name);
	}

	private interface Kernel32 extends StdCallLibrary {
		Pointer GlobalAlloc(int flags, long size);
		Pointer GlobalLock(Pointer handle);
		boolean GlobalUnlock(Pointer handle);
	}

	private interface Shell32 extends StdCallLibrary {
		int DragQueryFileW(Pointer drop, int index, char[] filename, int capacity);
	}
}
