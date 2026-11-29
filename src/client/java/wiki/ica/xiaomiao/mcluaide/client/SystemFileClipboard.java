package wiki.ica.xiaomiao.mcluaide.client;

import java.awt.Toolkit;
import java.awt.datatransfer.*;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Bridges desktop file lists and Windows, GNOME and KDE move indicators. */
final class SystemFileClipboard {
	private static final DataFlavor URI_LIST = new DataFlavor("text/uri-list;class=java.lang.String", "File URI list");
	private static final DataFlavor GNOME_FILES = bytes("x-special/gnome-copied-files");
	private static final DataFlavor NAUTILUS_FILES = bytes("x-special/nautilus-clipboard");
	private static final DataFlavor KDE_CUT = bytes("application/x-kde-cutselection");
	private static final DataFlavor TRANSACTION = bytes("application/x-mc-lua-ide-file-token");
	private static final String OS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
	private static boolean initialized;

	record Files(List<Path> paths, boolean cut, String token) {
		Files(List<Path> paths, boolean cut) { this(paths, cut, ""); }
		Files { paths = List.copyOf(paths); token = token == null ? "" : token; }
		static Files empty() { return new Files(List.of(), false); }
	}

	private SystemFileClipboard() { }

	private static DataFlavor bytes(String mime) { return new DataFlavor(mime + ";class=java.io.InputStream", mime); }

	private static Clipboard system() {
		registerLinuxFlavors();
		return Toolkit.getDefaultToolkit().getSystemClipboard();
	}

	static synchronized void registerLinuxFlavors() {
		if (initialized) return;
		var map = (SystemFlavorMap) SystemFlavorMap.getDefaultFlavorMap();
		register(map, URI_LIST, "text/uri-list");
		register(map, GNOME_FILES, "x-special/gnome-copied-files");
		register(map, NAUTILUS_FILES, "x-special/nautilus-clipboard");
		register(map, KDE_CUT, "application/x-kde-cutselection");
		register(map, TRANSACTION, "application/x-mc-lua-ide-file-token");
		initialized = true;
	}

	private static void register(SystemFlavorMap map, DataFlavor flavor, String name) {
		map.addUnencodedNativeForFlavor(flavor, name);
		map.addFlavorForUnencodedNative(name, flavor);
	}

	static boolean windows() { return OS.startsWith("windows"); }
	static boolean mac() { return OS.startsWith("mac"); }

	static void write(Files files, long window) throws Exception {
		if (windows()) WindowsFileClipboard.write(files, window);
		else if (mac()) MacFileClipboard.write(files);
		else system().setContents(new Export(files), null);
	}

	static Files read() throws Exception {
		if (windows()) return WindowsFileClipboard.read();
		if (mac()) return MacFileClipboard.read();
		return decode(system().getContents(null));
	}

	static void clearIfCurrent(Files files, long window) throws Exception {
		if (windows()) WindowsFileClipboard.clearIfCurrent(files, window);
		else if (mac()) MacFileClipboard.clearIfCurrent(files);
		else if (read().equals(files)) system().setContents(new StringSelection(""), null);
	}

	static Files decode(Transferable content) throws Exception {
		if (content == null) return Files.empty();
		String gnome = readText(content, GNOME_FILES);
		if (gnome.isEmpty()) gnome = readText(content, NAUTILUS_FILES);
		String preferred = gnome.lines().filter(line -> !line.equals("x-special/nautilus-clipboard")).findFirst().orElse("");
		boolean cut = preferred.equals("cut") || preferred.isEmpty() && readText(content, KDE_CUT).strip().equals("1");
		String token = readText(content, TRANSACTION).strip();
		var paths = new ArrayList<Path>();
		appendUris(paths, gnome);
		if (paths.isEmpty() && content.isDataFlavorSupported(URI_LIST)) appendUris(paths, readText(content, URI_LIST));
		if (paths.isEmpty() && content.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
			if (content.getTransferData(DataFlavor.javaFileListFlavor) instanceof List<?> values) {
				for (Object value : values) if (value instanceof File file) paths.add(file.toPath().toAbsolutePath());
			}
		}
		return new Files(paths, cut, token);
	}

	private static void appendUris(List<Path> paths, String text) {
		for (String line : text.lines().toList()) {
			if (!line.startsWith("file:")) continue;
			try {
				URI uri = URI.create(line);
				if ("localhost".equalsIgnoreCase(uri.getHost())) uri = URI.create("file://" + uri.getRawPath());
				paths.add(Path.of(uri).toAbsolutePath());
			} catch (IllegalArgumentException ignored) { }
		}
	}

	private static String readText(Transferable content, DataFlavor flavor) {
		try {
			if (!content.isDataFlavorSupported(flavor)) return "";
			Object value = content.getTransferData(flavor);
			if (value instanceof String text) return text;
			if (value instanceof byte[] bytes) return new String(bytes, StandardCharsets.UTF_8);
			if (value instanceof InputStream input) {
				try (input) { return new String(input.readNBytes(1024 * 1024), StandardCharsets.UTF_8); }
			}
		} catch (UnsupportedFlavorException | IOException ignored) {
			// Other native formats can still be available.
		}
		return "";
	}

	record Export(Files files) implements Transferable {
		@Override public DataFlavor[] getTransferDataFlavors() {
			return new DataFlavor[] {DataFlavor.javaFileListFlavor, URI_LIST, GNOME_FILES, NAUTILUS_FILES, KDE_CUT, TRANSACTION};
		}
		@Override public boolean isDataFlavorSupported(DataFlavor flavor) {
			return java.util.Arrays.asList(getTransferDataFlavors()).contains(flavor);
		}
		@Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException, IOException {
			if (flavor.equals(DataFlavor.javaFileListFlavor)) return files.paths().stream().map(Path::toFile).toList();
			if (flavor.equals(TRANSACTION)) return new ByteArrayInputStream(files.token().getBytes(StandardCharsets.US_ASCII));
			if (flavor.equals(KDE_CUT)) return new ByteArrayInputStream(new byte[] {(byte) (files.cut() ? '1' : '0')});
			String uris = String.join("\r\n", files.paths().stream().map(path -> path.toUri().toASCIIString()).toList());
			if (flavor.equals(URI_LIST)) return uris;
			if (flavor.equals(GNOME_FILES) || flavor.equals(NAUTILUS_FILES)) {
				String prefix = flavor.equals(NAUTILUS_FILES) ? "x-special/nautilus-clipboard\n" : "";
				return new ByteArrayInputStream((prefix + (files.cut() ? "cut\n" : "copy\n")
						+ uris.replace("\r\n", "\n")).getBytes(StandardCharsets.UTF_8));
			}
			throw new UnsupportedFlavorException(flavor);
		}
	}
}
