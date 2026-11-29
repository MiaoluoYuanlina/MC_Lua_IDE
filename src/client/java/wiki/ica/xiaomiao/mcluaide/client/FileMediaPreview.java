package wiki.ica.xiaomiao.mcluaide.client;

import net.minecraft.client.Minecraft;

import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.*;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

final class FileMediaPreview {
	private volatile Process player;
	private volatile Clip clip;
	private volatile boolean ogg;
	private long generation;

	synchronized void stop() {
		generation++;
		if (player != null) player.destroy();
		if (clip != null) clip.close();
		if (ogg) LuaOggPreviewPlayer.stop();
		player = null;
		clip = null;
		ogg = false;
	}

	void play(Path source, FileDocumentFormats.Kind type) throws Exception {
		long ticket;
		synchronized (this) { stop(); ticket = generation; }
		String ext = FileDocumentFormats.extension(source.toString());
		if (type == FileDocumentFormats.Kind.AUDIO && (ext.equals("ogg") || ext.equals("oga"))
				&& Files.size(source) <= 16L * 1024 * 1024) {
			byte[] data = Files.readAllBytes(source);
			Minecraft client = Minecraft.getInstance();
			client.submit(() -> {
				synchronized (this) {
					if (ticket != generation) return;
					try { LuaOggPreviewPlayer.play(client, data, -1); ogg = true; }
					catch (IOException error) { throw new java.io.UncheckedIOException(error); }
				}
			}).get();
			return;
		}
		if (type == FileDocumentFormats.Kind.AUDIO && java.util.Set.of("wav", "aiff", "aif", "au").contains(ext)
				&& Files.size(source) <= 32L * 1024 * 1024) {
			try (var input = AudioSystem.getAudioInputStream(source.toFile())) {
				var sound = AudioSystem.getClip();
				try {
					sound.open(input);
					synchronized (this) {
						if (ticket == generation) { clip = sound; sound.start(); }
						else sound.close();
					}
				} catch (Exception error) { sound.close(); throw error; }
				return;
			} catch (javax.sound.sampled.UnsupportedAudioFileException | javax.sound.sampled.LineUnavailableException | IllegalArgumentException ignored) { }
		}
		synchronized (this) {
			if (ticket != generation) return;
			player = new ProcessBuilder(executable("ffplay"), "-autoexit", "-nodisp", "-loglevel", "error", "-protocol_whitelist", "file,pipe",
					"-i", source.toAbsolutePath().toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
					.redirectError(ProcessBuilder.Redirect.DISCARD).start();
		}
	}

	static FileDocumentFormats.Image frame(Path source, float seconds) throws Exception {
		Path output = Files.createTempFile(source.getParent(), "frame-", ".png");
		try {
			var ffmpeg = new ProcessBuilder(executable("ffmpeg"), "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
					"-protocol_whitelist", "file,pipe", "-ss", String.format(Locale.ROOT, "%.3f", Math.max(0, seconds)),
					"-i", source.toAbsolutePath().toString(), "-frames:v", "1", "-vf",
					"scale=960:720:force_original_aspect_ratio=decrease", output.toAbsolutePath().toString())
					.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
			if (!ffmpeg.waitFor(15, TimeUnit.SECONDS)) {
				ffmpeg.destroyForcibly();
				throw new IOException("读取视频画面超时");
			}
			if (ffmpeg.exitValue() != 0 || Files.size(output) == 0) throw new IOException("无法读取该时间点的视频画面");
			return FileDocumentFormats.image(output, output.getFileName().toString());
		} finally { Files.deleteIfExists(output); }
	}

	static String executable(String name) throws IOException {
		String search = System.getenv("PATH");
		boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
		if (search != null) for (String location : search.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
			if (location.isBlank()) continue;
			try {
				Path directory = Path.of(location.replace("\"", ""));
				if (!directory.isAbsolute()) continue;
				Path path = directory.resolve(windows ? name + ".exe" : name);
				if (Files.isRegularFile(path) && Files.isExecutable(path)) return path.toString();
			} catch (InvalidPathException ignored) { }
		}
		throw new IOException("在客户端 PATH 上没有找到 " + name + "，可使用系统播放器");
	}

	static void openSystem(Path source) throws IOException {
		if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
			Desktop.getDesktop().open(source.toFile());
			return;
		}
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.contains("win")) new ProcessBuilder("explorer.exe", source.toString()).start();
		else new ProcessBuilder(os.contains("mac") ? "open" : "xdg-open", source.toString()).start();
	}
}
