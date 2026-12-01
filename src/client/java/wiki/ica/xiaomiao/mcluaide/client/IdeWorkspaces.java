package wiki.ica.xiaomiao.mcluaide.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Local named snapshots next to this connection's normal IDE session. */
final class IdeWorkspaces {
	private static final int MAX_LAYOUT_CHARS = 1_000_000;
	private static final long MAX_FILE_BYTES = 8_000_000;
	record Workspace(String name, String layout, Properties windows, LuaIdeSession.State tabs) { }

	private final Path directory;

	IdeWorkspaces(Path sessionFile) {
		directory = sessionFile.resolveSibling(sessionFile.getFileName() + "-workspaces");
	}

	List<String> names() throws IOException {
		if (!Files.isDirectory(directory)) return List.of();
		try (var files = Files.list(directory)) {
			var names = new ArrayList<String>();
			for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".properties")).toList()) {
				String encoded = file.getFileName().toString().replaceFirst("\\.properties$", "");
				try {
					String name = new String(HexFormat.of().parseHex(encoded), StandardCharsets.UTF_8);
					if (validName(name) && file.equals(path(name))) names.add(name);
				} catch (IllegalArgumentException ignored) { }
			}
			names.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()));
			return List.copyOf(names);
		}
	}

	boolean exists(String name) { return validName(name) && Files.exists(path(name)); }

	void save(Workspace workspace) throws IOException {
		checkLayout(workspace.layout());
		var properties = LuaIdeSession.encode(workspace.tabs());
		workspace.windows().forEach((key, value) -> properties.put("window." + key, value));
		properties.setProperty("layout", workspace.layout());
		if (!LuaIdeSession.writeProperties(path(workspace.name()), properties))
			throw new IOException(LuaUiText.text("无法写入工作区", "Could not write workspace"));
	}

	Workspace load(String name) throws IOException {
		Path file = path(name);
		if (!Files.isRegularFile(file) || Files.size(file) > MAX_FILE_BYTES)
			throw new IOException(LuaUiText.text("工作区不存在或文件过大", "Workspace missing or too large"));
		var properties = LuaIdeSession.readProperties(file);
		String layout = properties.getProperty("layout", "");
		checkLayout(layout);
		var windows = new Properties();
		properties.forEach((key, value) -> {
			String nameKey = key.toString();
			if (nameKey.startsWith("window.")) windows.put(nameKey.substring(7), value);
		});
		return new Workspace(name, layout, windows, LuaIdeSession.decode(properties));
	}

	private static void checkLayout(String layout) throws IOException {
		if (layout.isBlank() || layout.length() > MAX_LAYOUT_CHARS)
			throw new IOException(LuaUiText.text("工作区布局为空或过大", "Workspace layout is empty or too large"));
	}

	private Path path(String name) {
		if (!validName(name)) throw new IllegalArgumentException(LuaUiText.text("工作区名称无效", "Invalid workspace name"));
		return directory.resolve(HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8)) + ".properties");
	}

	static boolean validName(String name) {
		return !name.isBlank() && name.equals(name.strip()) && name.codePointCount(0, name.length()) <= 64
				&& name.getBytes(StandardCharsets.UTF_8).length <= 90 && name.codePoints().noneMatch(Character::isISOControl);
	}
}
