package wiki.ica.xiaomiao.mcluaide.network;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** File operations shared by the local and server views. */
public final class ManagedFiles {
	private ManagedFiles() { }

	public static Path child(Path directory, String name) throws IOException {
		if (name == null || name.isBlank() || name.equals(".") || name.equals("..")
				|| name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0)
			throw new IOException("文件名无效");
		return directory.toRealPath().resolve(name);
	}

	public static Path entry(Path path) throws IOException {
		if (!path.isAbsolute() || path.getParent() == null || path.getFileName() == null)
			throw new IOException("请选择文件或文件夹");
		Path result = path.getParent().toRealPath().resolve(path.getFileName());
		if (Files.isSymbolicLink(result)) throw new IOException("无法操作符号链接");
		return result;
	}

	public static String hash(Path path) throws IOException {
		var data = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		if (!data.isRegularFile() || data.size() > LuaFileTransfer.MAX_BYTES)
			throw new IOException("请选择 512 MiB 以内的普通文件");
		MessageDigest digest;
		try { digest = MessageDigest.getInstance("SHA-256"); }
		catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
		try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
			byte[] buffer = new byte[64 * 1024];
			long read = 0;
			for (int count; (count = input.read(buffer)) != -1; ) {
				read += count;
				if (read > data.size()) throw new IOException("文件已变化");
				digest.update(buffer, 0, count);
			}
			var current = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			if (read != data.size() || current.size() != data.size()
					|| !data.lastModifiedTime().equals(current.lastModifiedTime())
					|| !java.util.Objects.equals(data.fileKey(), current.fileKey())) throw new IOException("文件已变化");
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	public static void requireHash(Path path, String expected) throws IOException {
		if (expected == null || !hash(path).equals(expected)) throw new IOException("原文件已变化，请重新打开或复制");
	}

	public static void replace(Path temporary, Path target) throws IOException {
		try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
		catch (AtomicMoveNotSupportedException ignored) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
	}

	public static void copy(Path source, Path target) throws IOException {
		source = entry(source);
		final Path origin = source;
		if (target.startsWith(origin)) throw new IOException("无法复制到文件自身或其子目录");
		Path staging = Files.createTempDirectory(target.getParent(), ".mc-lua-ide-clipboard-");
		try {
			Path temporary = staging.resolve("entry");
			Files.walkFileTree(origin, new SimpleFileVisitor<>() {
				@Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
					Files.createDirectory(temporary.resolve(origin.relativize(path)));
					return FileVisitResult.CONTINUE;
				}
				@Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
					if (!attributes.isRegularFile()) throw new IOException("无法复制链接或特殊文件：" + path.getFileName());
					Files.copy(path, temporary.resolve(origin.relativize(path)), LinkOption.NOFOLLOW_LINKS);
					return FileVisitResult.CONTINUE;
				}
			});
			Files.move(temporary, target);
		} finally { deleteStaging(staging); }
	}

	/** Only callers delete staging trees they created themselves. */
	public static void deleteStaging(Path staging) throws IOException {
		Files.walkFileTree(staging, new SimpleFileVisitor<>() {
			@Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
				Files.delete(path);
				return FileVisitResult.CONTINUE;
			}
			@Override public FileVisitResult postVisitDirectory(Path path, IOException error) throws IOException {
				if (error != null) throw error;
				Files.delete(path);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
