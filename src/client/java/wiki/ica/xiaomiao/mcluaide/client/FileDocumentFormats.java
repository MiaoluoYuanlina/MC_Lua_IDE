package wiki.ica.xiaomiao.mcluaide.client;

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipFile;

final class FileDocumentFormats {
	enum Kind { TEXT, IMAGE, AUDIO, VIDEO, ARCHIVE, HEX, UNKNOWN }
	private static final Set<String> TEXT = Set.of("txt", "log", "ini", "cfg", "conf", "properties", "json", "jsonc", "mcmeta",
			"lua", "mcfunction", "json5", "xml", "yaml", "yml", "toml", "md", "csv", "tsv", "html", "htm", "css",
			"js", "ts", "py", "java", "sh", "bat", "cmd", "ps1", "sql", "gradle", "rs", "c", "h", "cpp", "hpp");
	private static final Set<String> IMAGES = Set.of("png", "jpg", "jpeg", "gif", "bmp", "tif", "tiff", "wbmp", "webp");
	private static final Set<String> AUDIO = Set.of("ogg", "oga", "opus", "mp3", "wav", "flac", "m4a", "aac", "aif", "aiff", "au", "wma");
	private static final Set<String> VIDEO = Set.of("mp4", "m4v", "webm", "mkv", "mov", "avi", "wmv", "mpg", "mpeg", "mts", "m2ts", "ogv");
	private static final int MAX_TEXT = 8 * 1024 * 1024;
	private static final int MAX_PIXELS = 4096 * 4096;
	private static final int MAX_ARCHIVE_ROWS = 1000;
	private static final byte[] UTF8_BOM = {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};
	private static final byte[] UTF16LE_BOM = {(byte) 0xff, (byte) 0xfe};
	private static final byte[] UTF16BE_BOM = {(byte) 0xfe, (byte) 0xff};

	record Text(String source, Charset encoding, byte[] bom, String newline) {
		void write(Path target, String source) throws IOException {
			var buffer = encoding.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(source.replace("\n", newline)));
			try (var out = Files.newOutputStream(target)) {
				out.write(bom);
				byte[] bytes = new byte[buffer.remaining()];
				buffer.get(bytes);
				out.write(bytes);
			}
		}
	}
	record Image(BufferedImage pixels, String writer, boolean editable) { }
	record ArchiveRow(String name, long size) { }
	record Archive(List<ArchiveRow> rows, boolean truncated) { }

	private FileDocumentFormats() { }

	static String extension(String name) {
		int dot = name.lastIndexOf('.');
		return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
	}

	static Kind kind(String name) {
		String extension = extension(name);
		if (TEXT.contains(extension) || Set.of("dockerfile", "makefile", "readme", "license", ".gitignore", ".env")
				.contains(name.toLowerCase(Locale.ROOT))) return Kind.TEXT;
		if (IMAGES.contains(extension)) return Kind.IMAGE;
		if (AUDIO.contains(extension)) return Kind.AUDIO;
		if (VIDEO.contains(extension)) return Kind.VIDEO;
		if (Set.of("zip", "jar", "tar", "tgz", "gz", "7z", "rar").contains(extension)) return Kind.ARCHIVE;
		return Kind.UNKNOWN;
	}

	static Text text(Path path, Charset selected) throws IOException {
		if (Files.size(path) > MAX_TEXT) throw new IOException("文本编辑上限为 8 MiB");
		byte[] bytes = Files.readAllBytes(path);
		Charset bomEncoding = null;
		byte[] bom = new byte[0];
		if (startsWith(bytes, UTF8_BOM)) { bom = UTF8_BOM; bomEncoding = StandardCharsets.UTF_8; }
		else if (startsWith(bytes, UTF16LE_BOM)) { bom = UTF16LE_BOM; bomEncoding = StandardCharsets.UTF_16LE; }
		else if (startsWith(bytes, UTF16BE_BOM)) { bom = UTF16BE_BOM; bomEncoding = StandardCharsets.UTF_16BE; }
		Charset encoding = selected != null ? selected : bomEncoding != null ? bomEncoding : StandardCharsets.UTF_8;
		if (!encoding.equals(bomEncoding)) bom = new byte[0];
		String content = encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(bytes, bom.length, bytes.length - bom.length)).toString();
		if (content.indexOf('\0') >= 0) throw new IOException("文件含有 NUL 字节，请选择正确编码或十六进制预览");
		String newline = content.contains("\r\n") ? "\r\n" : content.contains("\r") ? "\r" : "\n";
		return new Text(content.replace("\r\n", "\n").replace('\r', '\n'), encoding, bom, newline);
	}

	private static boolean startsWith(byte[] data, byte[] prefix) {
		return data.length >= prefix.length && Arrays.equals(data, 0, prefix.length, prefix, 0, prefix.length);
	}

	static Image image(Path path, String name) throws IOException {
		try (var input = ImageIO.createImageInputStream(path.toFile())) {
			if (input == null) throw new IOException("无法读取图片");
			var readers = ImageIO.getImageReaders(input);
			if (!readers.hasNext()) throw new IOException("当前运行环境没有该图片的解码器");
			var reader = readers.next();
			try {
				reader.setInput(input);
				if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS)
					throw new IOException("图片超过 1677 万像素");
				String format = reader.getFormatName();
				String extension = extension(name);
				boolean editable = ImageIO.getImageWritersByFormatName(format).hasNext()
						&& ImageIO.getImageReadersBySuffix(extension).hasNext() && reader.getNumImages(true) == 1;
				return new Image(reader.read(0), format, editable);
			} finally { reader.dispose(); }
		}
	}

	static void imageWrite(Path target, BufferedImage image, String format) throws IOException {
		if (format.equalsIgnoreCase("JPEG") || format.equalsIgnoreCase("JPG") || format.equalsIgnoreCase("BMP")) {
			var rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
			var graphics = rgb.createGraphics();
			try { graphics.drawImage(image, 0, 0, null); } finally { graphics.dispose(); }
			image = rgb;
		}
		if (!ImageIO.write(image, format, target.toFile())) throw new IOException("无法编码图片格式 " + format);
	}

	static Archive archive(Path path, String name) throws IOException {
		var rows = new ArrayList<ArchiveRow>();
		String lower = name.toLowerCase(Locale.ROOT);
		byte[] signature;
		try (var input = Files.newInputStream(path)) { signature = input.readNBytes(6); }
		boolean zipHeader = startsWith(signature, new byte[] {'P', 'K', 3, 4})
				|| startsWith(signature, new byte[] {'P', 'K', 5, 6});
		if (lower.endsWith(".zip") || lower.endsWith(".jar") || zipHeader) {
			try (var zip = new ZipFile(path.toFile())) {
				zip.stream().limit(MAX_ARCHIVE_ROWS + 1L).forEach(entry -> rows.add(new ArchiveRow(entry.getName(), entry.getSize())));
			}
		} else if (lower.endsWith(".7z") || startsWith(signature, new byte[] {'7', 'z', (byte) 0xbc, (byte) 0xaf, 0x27, 0x1c})) {
			try (var archive = SevenZFile.builder().setPath(path).setMaxMemoryLimitKiB(64 * 1024).get()) {
				for (var entry : archive.getEntries()) {
					rows.add(new ArchiveRow(entry.getName(), entry.getSize()));
					if (rows.size() > MAX_ARCHIVE_ROWS) break;
				}
			}
		} else if (lower.endsWith(".tar") || lower.endsWith(".tgz") || lower.endsWith(".tar.gz")) {
			try (var raw = Files.newInputStream(path);
				 var tar = new TarArchiveInputStream(lower.endsWith(".tar") ? raw : new GZIPInputStream(raw))) {
				long expanded = 0;
				for (var entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry()) {
					rows.add(new ArchiveRow(entry.getName(), entry.getSize()));
					expanded += Math.max(0, entry.getSize());
					if (expanded > 1024L * 1024 * 1024 || rows.size() > MAX_ARCHIVE_ROWS)
						return new Archive(List.copyOf(rows.subList(0, Math.min(rows.size(), MAX_ARCHIVE_ROWS))), true);
				}
			}
		} else if (lower.endsWith(".gz")) {
			try (var gzip = new GZIPInputStream(Files.newInputStream(path))) {
				rows.add(new ArchiveRow(name.substring(0, name.length() - 3), -1));
			}
		} else throw new IOException("可在系统中打开此归档格式");
		boolean truncated = rows.size() > MAX_ARCHIVE_ROWS;
		return new Archive(List.copyOf(rows.subList(0, Math.min(rows.size(), MAX_ARCHIVE_ROWS))), truncated);
	}

	static String hex(Path path) throws IOException {
		try (var input = Files.newInputStream(path)) {
			final int length = 4096;
			return HexFormat.ofDelimiter(" ").withUpperCase().formatHex(input.readNBytes(length))
					.replaceAll("((?:[0-9A-F]{2} ){15}[0-9A-F]{2}) ", "$1\n");
		}
	}
}
