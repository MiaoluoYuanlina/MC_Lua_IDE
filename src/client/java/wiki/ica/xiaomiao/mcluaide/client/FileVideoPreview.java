package wiki.ica.xiaomiao.mcluaide.client;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.platform.NativeImage;
import imgui.ImGui;
import net.minecraft.client.renderer.texture.DynamicTexture;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/** FFmpeg streams a small frame buffer. OpenGL resources are created and updated on Minecraft's render thread. */
final class FileVideoPreview implements AutoCloseable {
	private static final int WIDTH = 480, HEIGHT = 270, FRAME_BYTES = WIDTH * HEIGHT * 4;
	private final AtomicReference<byte[]> frame = new AtomicReference<>();
	private volatile Process decoder;
	private volatile String status = "";
	private DynamicTexture texture;

	synchronized Process play(Path path, float start) throws IOException {
		stop();
		var process = new ProcessBuilder(FileMediaPreview.executable("ffmpeg"), "-hide_banner", "-loglevel", "error", "-nostdin",
				"-protocol_whitelist", "file,pipe", "-re", "-ss", String.format(Locale.ROOT, "%.3f", Math.max(0, start)),
				"-i", path.toAbsolutePath().toString(), "-map", "0:v:0", "-an", "-sn", "-dn",
				"-vf", "fps=12,scale=480:270:force_original_aspect_ratio=decrease,pad=480:270:(ow-iw)/2:(oh-ih)/2",
				"-pix_fmt", "rgba", "-f", "rawvideo", "pipe:1").redirectError(ProcessBuilder.Redirect.DISCARD).start();
		status = "正在读取视频…";
		decoder = process;
		Thread.ofVirtual().name("mc-lua-video-preview").start(() -> readFrames(process));
		return process;
	}

	private void readFrames(Process process) {
		String result = "播放完毕";
		try (var input = process.getInputStream()) {
			while (decoder == process) {
				byte[] pixels = input.readNBytes(FRAME_BYTES);
				if (pixels.length != FRAME_BYTES) break;
				synchronized (this) {
					if (decoder != process) break;
					frame.set(pixels);
					status = "";
				}
			}
			if (process.waitFor() != 0) result = "无法解码视频，可尝试系统播放器";
		} catch (IOException | InterruptedException error) { result = "视频预览中断"; }
		finally {
			synchronized (this) {
				if (decoder == process) { decoder = null; status = result; }
			}
			if (process.isAlive()) process.destroyForcibly();
		}
	}

	synchronized void stop() {
		if (decoder != null) decoder.destroyForcibly();
		decoder = null;
		frame.set(null);
		status = "";
	}

	void draw() {
		byte[] bytes = frame.getAndSet(null);
		if (bytes != null) {
			if (texture == null) texture = new DynamicTexture(() -> "MC Lua IDE video frame", new NativeImage(WIDTH, HEIGHT, true));
			var image = texture.getPixels();
			for (int y = 0, offset = 0; y < HEIGHT; y++) {
				for (int x = 0; x < WIDTH; x++, offset += 4) {
					int argb = (bytes[offset + 3] & 255) << 24 | (bytes[offset] & 255) << 16
							| (bytes[offset + 1] & 255) << 8 | bytes[offset + 2] & 255;
					image.setPixel(x, y, argb);
				}
			}
			texture.upload();
		}
		if (!status.isEmpty()) ImGui.textDisabled(status);
		if (texture == null) return;
		float scale = Math.max(.1f, Math.min(ImGui.getContentRegionAvailX() / WIDTH, ImGui.getContentRegionAvailY() / HEIGHT));
		ImGui.image(((GlTexture) texture.getTexture()).glId(), WIDTH * scale, HEIGHT * scale);
	}

	boolean probeHasFrame() { return frame.get() != null; }

	@Override public void close() {
		stop();
		if (texture != null) { texture.close(); texture = null; }
	}
}
