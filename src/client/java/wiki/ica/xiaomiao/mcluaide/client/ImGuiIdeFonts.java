package wiki.ica.xiaomiao.mcluaide.client;

import imgui.ImDrawData;
import imgui.ImFont;
import imgui.ImFontAtlas;
import imgui.ImFontConfig;
import imgui.ImGui;
import imgui.ImGuiIO;

import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;

final class ImGuiIdeFonts {
    private static final float SIZE = 17;
    private static final String RESOURCE_DIRECTORY = "/assets/mc_lua_ide/fonts/";
    private static final String CJK_FONT = "NotoSansCJKsc-Regular.otf";
    private static final String SYMBOL_FONT = "NotoSansSymbols2-Regular.ttf";
    private static final String[] MONO_FONTS = {
            "C:/Windows/Fonts/consola.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf",
            "/System/Library/Fonts/Menlo.ttc"
    };
    private static final String[] SYMBOL_FONTS = {
            "C:/Windows/Fonts/seguisym.ttf", "C:/Windows/Fonts/malgun.ttf", "C:/Windows/Fonts/segoeui.ttf",
            "C:/Windows/Fonts/arial.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
            "/System/Library/Fonts/Supplemental/Arial Unicode.ttf", "/System/Library/Fonts/Apple Symbols.ttf"
    };
    // The LWJGL backend uploads a prebuilt atlas. Keep the ranges alive for the atlas lifetime.
    private static final short[] TEXT_RANGES = {
            0x20, 0x24f, 0x370, 0x52f, 0x1100, 0x11ff, 0x1e00, 0x1eff, 0x2000, 0x2bff,
            0x3000, 0x30ff, 0x3100, 0x31ff, 0x3400, (short) 0x9fff,
            (short) 0xac00, (short) 0xd7af, (short) 0xf900, (short) 0xfaff,
            (short) 0xfe10, (short) 0xfe6f, (short) 0xff00, (short) 0xffef, 0
    };
    private static final short[] SYMBOL_RANGES = {0x2000, 0x2bff, 0};
    private ImGuiIdeFonts() { }

    static ImFont install(ImGuiIO io) {
        // Load through native file I/O so the atlas owns its buffers until all on-demand glyphs are baked.
        try (var cjk = new TemporaryFont(".otf"); var symbols = new TemporaryFont(".ttf")) {
            cjk.copyResource(CJK_FONT);
            symbols.copyResource(SYMBOL_FONT);
            ImFontAtlas atlas = io.getFonts();
            ImFont uiFont = addBundled(atlas, cjk, CJK_FONT, false, TEXT_RANGES);
            io.setFontDefault(uiFont);
            mergeFallbacks(atlas, null, symbols);

            ImFont editor = addMonospace(atlas);
            mergeFallbacks(atlas, cjk, symbols);
            return editor;
        } catch (IOException error) {
            throw new FontUnavailable("Could not load the bundled IDE fonts", error);
        }
    }

    private static void mergeFallbacks(ImFontAtlas atlas, TemporaryFont cjk, TemporaryFont symbols) {
        if (cjk != null) addBundled(atlas, cjk, CJK_FONT, true, TEXT_RANGES);
        addBundled(atlas, symbols, SYMBOL_FONT, true, SYMBOL_RANGES);
        var config = new ImFontConfig();
        try {
            config.setMergeMode(true);
            config.setFontDataOwnedByAtlas(true);
            for (String path : SYMBOL_FONTS) {
                if (Files.isRegularFile(Path.of(path))) atlas.addFontFromFileTTF(path, SIZE, config, SYMBOL_RANGES);
            }
        } finally {
            config.destroy();
        }
    }

    private static ImFont addBundled(ImFontAtlas atlas, TemporaryFont source, String name, boolean merge, short[] ranges) {
        var config = new ImFontConfig();
        try {
            config.setName(name);
            config.setMergeMode(merge);
            config.setFontDataOwnedByAtlas(true);
            config.setOversampleH(1);
            config.setOversampleV(1);
            ImFont font = atlas.addFontFromFileTTF(source.path().toString(), SIZE, config, ranges);
            if (!font.isValidPtr()) throw new FontUnavailable("Could not load " + name, null);
            return font;
        } finally {
            config.destroy();
        }
    }

    private static ImFont addMonospace(ImFontAtlas atlas) {
        for (String path : MONO_FONTS) {
            if (Files.isRegularFile(Path.of(path))) {
                ImFont font = atlas.addFontFromFileTTF(path, SIZE);
                if (font.isValidPtr()) return font;
            }
        }
        var config = new ImFontConfig();
        try {
            config.setSizePixels(SIZE);
            return atlas.addFontDefault(config);
        } finally {
            config.destroy();
        }
    }

    /** Renders a font-only frame for validation. It is never sent to the OpenGL renderer. */
    static void verifyCurrentFrame(ImFont editor, String sample) {
        var draw = ImGui.getForegroundDrawList();
        draw.addText(ImGui.getIO().getFontDefault(), (int) SIZE, 5, 5, 0xffffffff, sample);
        draw.addText(editor, (int) SIZE, 5, 30, 0xffffffff, sample);
        ImGui.render();

        var data = ImGui.getDrawData();
        int rowVertices = sample.length() * 4;
        if (data.getCmdListsCount() != 1 || data.getCmdListVtxBufferSize(0) != 2 * rowVertices) {
            throw new FontUnavailable("Could not render a complete CJK font sample", null);
        }
        var vertices = data.getCmdListVtxBufferData(0).order(ByteOrder.nativeOrder());
        int stride = ImDrawData.sizeOfImDrawVert();
        for (int row = 0; row < 2; row++) {
            var regions = new HashSet<Long>();
            for (int i = 0; i < sample.length(); i++) {
                int uv = (row * rowVertices + 4 * i) * stride + 2 * Float.BYTES;
                long region = ((long) vertices.getInt(uv) << 32)
                        | Integer.toUnsignedLong(vertices.getInt(uv + Float.BYTES));
                if (!regions.add(region)) {
                    throw new FontUnavailable("Fallback glyph in " + (row == 0 ? "menu" : "editor")
                            + " font (U+" + Integer.toHexString(sample.charAt(i)) + ")", null);
                }
            }
        }
    }

    static final class FontUnavailable extends IllegalStateException {
        FontUnavailable(String message, Throwable cause) { super(message, cause); }
    }

    private record TemporaryFont(Path path) implements AutoCloseable {
        private TemporaryFont(String suffix) throws IOException {
            this(Files.createTempFile("mc-lua-ide-font-", suffix));
        }

        private void copyResource(String name) throws IOException {
            try (var input = ImGuiIdeFonts.class.getResourceAsStream(RESOURCE_DIRECTORY + name)) {
                if (input == null) throw new IOException("Missing font resource " + name);
                Files.copy(input, path, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        @Override
        public void close() throws IOException {
            Files.deleteIfExists(path);
        }
    }
}
