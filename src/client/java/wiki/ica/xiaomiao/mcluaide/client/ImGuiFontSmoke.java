package wiki.ica.xiaomiao.mcluaide.client;

import imgui.ImFont;
import imgui.ImGui;
import imgui.type.ImInt;

/** Checks the native draw list so a fallback question mark cannot pass as a rendered glyph. */
public final class ImGuiFontSmoke {
    private static final String GLYPHS = "?中报繁體あア語한글◈✦✗←─";

    public static void main(String[] args) {
        verify(true);
        verify(false);
        System.out.println("ImGui UI and editor glyph smoke passed, including the missing-font fallback");
    }

    private static void verify(boolean bundled) {
        var context = ImGui.createContext();
        try {
            var io = ImGui.getIO();
            io.setIniFilename(null);
            io.setDisplaySize(480, 90);
            ImFont editor;
            if (bundled) editor = ImGuiIdeFonts.install(io);
            else {
                editor = io.getFonts().addFontDefault();
                io.setFontDefault(editor);
            }
            // Match ImGuiImplGl3.createFontsTexture(), which uses a prebuilt atlas.
            io.getFonts().getTexDataAsRGBA32(new ImInt(), new ImInt());
            io.getFonts().setTexID(1);
            ImGui.newFrame();
            try {
                ImGuiIdeFonts.verifyCurrentFrame(editor, GLYPHS);
                if (!bundled) throw new AssertionError("Missing CJK glyphs were accepted");
            } catch (ImGuiIdeFonts.FontUnavailable error) {
                if (bundled) throw error;
            }
        } finally {
            ImGui.destroyContext(context);
        }
    }
}
