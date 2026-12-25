package genomeia.modloader.ingame;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Matrix4;
import genomeia.modloader.api.ModRuntime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Built-in in-game GUI overlay, drawn at the end of MyGame.render() via a loader
 * method-exit hook. Toggle with F8 or the persistent "Mods" button (bottom-right).
 * Styled after the game's VisUI skin: window #252526, buttons #333333 / hover
 * #3E3E42, accent vis-blue #1BA1E2, and the game's own MyGame fonts (grabbed
 * reflectively from the MyGame instance passed to the hook callback).
 * Start visible for testing/screenshots with -Dgenomeia.ingameGuiStartVisible=true
 * or environment variable GENOMEIA_INGAME_GUI_SHOW=1.
 */
public final class InGameGui {

    // VisUI skin palette (sampled from com/kotcrab/vis/ui/skin/x2 atlas in the game jar)
    private static final Color WINDOW_BG = new Color(37f / 255, 37f / 255, 38f / 255, 1f);
    private static final Color WINDOW_BORDER = new Color(69f / 255, 69f / 255, 74f / 255, 1f);
    private static final Color BUTTON_UP = new Color(51f / 255, 51f / 255, 51f / 255, 1f);
    private static final Color BUTTON_OVER = new Color(62f / 255, 62f / 255, 66f / 255, 1f);
    private static final Color ACCENT = new Color(27f / 255, 161f / 255, 226f / 255, 1f);
    private static final Color INSET_BG = new Color(23f / 255, 24f / 255, 26f / 255, 1f);
    private static final Color ROW_ALT = new Color(43f / 255, 43f / 255, 46f / 255, 1f);
    private static final Color ROW_HOVER = new Color(56f / 255, 56f / 255, 61f / 255, 1f);
    private static final Color TEXT_DIM = new Color(0.68f, 0.68f, 0.68f, 1f);
    private static final Color TEXT_LOG = new Color(0.62f, 0.62f, 0.62f, 1f);
    private static final Color SEPARATOR = new Color(61f / 255, 61f / 255, 64f / 255, 1f);

    private static final int MAX_LOG_LINES = 8;
    private static final float TEX_SIZE = 64f;
    private static final float TEX_CORNER = 20f; // px in the generated rounded-rect texture

    private record Rect(float x, float yTop, float w, float h) {
        boolean contains(float px, float pyTop) {
            return px >= x && px <= x + w && pyTop >= yTop && pyTop <= yTop + h;
        }
    }

    private record Row(Rect rect, String modId) {}

    private record BoolHit(Rect rect, String modId, String key) {}

    private record SliderHit(Rect rect, float trackX, float trackW, ModRuntime.Setting setting) {}

    private static boolean visible;
    private static boolean failed;
    private static boolean inited;
    private static int frame;
    private static float anim; // 0 hidden .. 1 fully shown
    private static Path logFile;

    private static SpriteBatch batch;
    private static int lastProjW = -1, lastProjH = -1; // SpriteBatch projection must follow window resizes (menu -> sim)
    private static Texture roundedTex;
    private static TextureRegion roundedRegion;
    private static BitmapFont titleFont, bodyFont, smallFont, buttonFont;
    // Desired overlay scales vs. the game's own scales (restored after every frame we draw)
    private static float origTitleScale = 1f, origBodyScale = 1f, origSmallScale = 1f, origButtonScale = 1f;
    private static boolean fontsGrabbed;
    private static final List<Row> rows = new ArrayList<>();
    private static final List<BoolHit> boolHits = new ArrayList<>();
    private static final List<SliderHit> sliderHits = new ArrayList<>();
    private static SliderHit draggingSlider;
    private static Rect modsButtonRect;
    private static Rect closeButtonRect;
    private static List<String> logTail = List.of();
    private static String activeModConfigId = null; // New field for mod-specific config menu

    private InGameGui() {}

    public static void init(Path modsDir) {
        logFile = modsDir == null ? null : modsDir.resolve("genomeia-modloader.log");
        String prop = System.getProperty("genomeia.ingameGuiStartVisible", "");
        String env = System.getenv("GENOMEIA_INGAME_GUI_SHOW");
        visible = "true".equalsIgnoreCase(prop) || "1".equals(env) || "true".equalsIgnoreCase(env == null ? "" : env);
        anim = visible ? 1f : 0f;
        inited = true;
        System.out.println("[genomeia-modloader] in-game GUI ready (F8 or Mods button), startVisible=" + visible);
    }

    /** Callback invoked from the exit hook on MyGame.render(), receiving the MyGame instance. Must never throw. */
    public static void onRenderEnd(Object self) {
        if (failed || !inited) return;
        try {
            if (Gdx.input.isKeyJustPressed(Input.Keys.F8)) visible = !visible;
            float dt = Math.min(Gdx.graphics.getDeltaTime(), 0.1f);
            anim = clamp01(anim + dt * 6f * (visible ? 1f : -1f));
            ensureGl(self);
            syncProjection();
            applyFontScales();
            if (draggingSlider != null) {
                if (Gdx.input.isButtonPressed(Input.Buttons.LEFT)) updateSliderFromMouse(draggingSlider);
                else draggingSlider = null;
            }
            handleClicks();
            if (anim > 0f) {
                if (frame % 90 == 0) refreshLogTail();
                drawPanel();
            }
            drawModsButton();
            frame++;
        } catch (Throwable t) {
            failed = true;
            System.err.println("[genomeia-modloader] in-game GUI disabled after error: " + t);
        } finally {
            restoreFontScales();
        }
    }

    // ------------------------------------------------------------------ setup

    private static void ensureGl(Object self) {
        if (batch == null) {
            batch = new SpriteBatch();
            roundedTex = makeRoundedTexture();
            roundedRegion = new TextureRegion(roundedTex);
        }
        if (!fontsGrabbed) grabFonts(self);
    }

    /** The batch projection is fixed at creation; when the game window resizes (e.g. menu -> simulation), redraws would scale/clip. */
    private static void syncProjection() {
        int w = Gdx.graphics.getWidth();
        int h = Gdx.graphics.getHeight();
        if (batch != null && (w != lastProjW || h != lastProjH)) {
            lastProjW = w;
            lastProjH = h;
            batch.setProjectionMatrix(new Matrix4().setToOrtho2D(0, 0, w, h));
        }
    }

    private static Texture makeRoundedTexture() {
        Pixmap pm = new Pixmap(64, 64, Pixmap.Format.RGBA8888);
        float half = 32f, radius = 18f;
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                float px = x - 31.5f, py = y - 31.5f;
                float qx = Math.abs(px) - (half - radius);
                float qy = Math.abs(py) - (half - radius);
                float ax = Math.max(qx, 0f), ay = Math.max(qy, 0f);
                float d = (float) Math.sqrt(ax * ax + ay * ay) + Math.min(Math.max(qx, qy), 0f) - radius;
                float a = clamp01(0.5f - d);
                pm.drawPixel(x, y, Color.rgba8888(1f, 1f, 1f, a));
            }
        }
        Texture tex = new Texture(pm);
        pm.dispose();
        return tex;
    }

    /**
     * Grabs MyGame's own fonts reflectively (MyGame is loaded by the transforming
     * classloader, so a direct cast would fail). The game's fonts are shared, so we
     * remember their original scales and restore them after every frame we draw.
     */
    private static void grabFonts(Object self) {
        BitmapFont fallback = null;
        try {
            if (self == null) return;
            titleFont = fontField(self, "largeFont");
            bodyFont = fontField(self, "mediumFont");
            smallFont = fontField(self, "smallFont");
            buttonFont = fontField(self, "buttonFont");
            if (titleFont == null || bodyFont == null || smallFont == null || buttonFont == null) {
                fallback = new BitmapFont();
                if (titleFont == null) titleFont = fallback;
                if (bodyFont == null) bodyFont = fallback;
                if (smallFont == null) smallFont = fallback;
                if (buttonFont == null) buttonFont = fallback;
            }
            origTitleScale = titleFont.getData().scaleX;
            origBodyScale = bodyFont.getData().scaleX;
            origSmallScale = smallFont.getData().scaleX;
            origButtonScale = buttonFont.getData().scaleX;
            fontsGrabbed = true;
        } catch (Throwable ignored) {
            if (fallback == null) fallback = new BitmapFont();
            titleFont = bodyFont = smallFont = buttonFont = fallback;
            origTitleScale = origBodyScale = origSmallScale = origButtonScale = fallback.getData().scaleX;
            fontsGrabbed = true;
        }
    }

    private static void applyFontScales() {
        if (!fontsGrabbed) return;
        titleFont.getData().setScale(0.55f);
        bodyFont.getData().setScale(0.75f);
        smallFont.getData().setScale(0.9f);
        buttonFont.getData().setScale(0.8f);
    }

    private static void restoreFontScales() {
        if (!fontsGrabbed) return;
        try {
            titleFont.getData().setScale(origTitleScale);
            bodyFont.getData().setScale(origBodyScale);
            smallFont.getData().setScale(origSmallScale);
            buttonFont.getData().setScale(origButtonScale);
        } catch (Throwable ignored) {
        }
    }

    private static BitmapFont fontField(Object self, String name) {
        try {
            Object value = self.getClass().getField(name).get(self);
            return value instanceof BitmapFont bf ? bf : null;
        } catch (Exception e) {
            return null;
        }
    }



    // ------------------------------------------------------------------ input

    private static Rect computeModsButtonRect(int screenW, int screenH) {
        // Top-right, below the game's own top-right buttons (Settings/bug in the map
        // editor, pause/target in simulation). The bottom-right corner is taken by the
        // game's Launch button there - an earlier placement covered it.
        float w = 104f, h = 38f, margin = 16f, top = 100f;
        return new Rect(screenW - margin - w, top, w, h); // y in top-origin input coords
    }

    private static void handleClicks() {
        if (!Gdx.input.isButtonJustPressed(Input.Buttons.LEFT)) return;
        int mx = Gdx.input.getX();
        int my = Gdx.input.getY();
        int screenW = Gdx.graphics.getWidth();
        int screenH = Gdx.graphics.getHeight();
        if (modsButtonRect != null && modsButtonRect.contains(mx, my)) {
            visible = !visible;
            return;
        }
        if (!visible || anim < 0.5f) return;
        for (SliderHit hit : sliderHits) {
            if (hit.rect().contains(mx, my)) {
                draggingSlider = hit;
                updateSliderFromMouse(hit);
                return;
            }
        }
        for (BoolHit hit : boolHits) {
            if (hit.rect().contains(mx, my)) {
                boolean now = !ModRuntime.instance().getBooleanSetting(hit.modId(), hit.key(), false);
                ModRuntime.instance().setSettingValue(hit.modId(), hit.key(), now ? 1d : 0d);
                return;
            }
        }
        
        // Handle Back button in Config view
        if (activeModConfigId != null) {
            // Assuming "Back" button at top left
            Rect backRect = new Rect(16f, screenH - (16f + 34f), 60f, 28f);
            if (backRect.contains(mx, my)) {
                activeModConfigId = null;
                return;
            }
        } else {
            // Handle "Configure" buttons in List view
            // (I'll add these buttons in drawPanel shortly)
        }

        if (closeButtonRect != null && closeButtonRect.contains(mx, my)) {
            visible = false;
            return;
        }
        
        // Only allow enabling/disabling mods if NOT in config view
        if (activeModConfigId == null) {
            for (Row row : rows) {
                if (row.rect().contains(mx, my)) {
                    boolean now = !ModRuntime.instance().isEnabled(row.modId());
                    ModRuntime.instance().setEnabled(row.modId(), now);
                    System.out.println("[genomeia-modloader] in-game GUI: mod " + row.modId() + " enabled=" + now);
                    break;
                }
            }
        }

    }

    private static void updateSliderFromMouse(SliderHit hit) {
        double frac = clamp01((Gdx.input.getX() - hit.trackX()) / hit.trackW());
        double value = hit.setting().min() + frac * (hit.setting().max() - hit.setting().min());
        ModRuntime.instance().setSettingValue(hit.setting().modId(), hit.setting().key(), value);
    }

    private static String formatSettingValue(ModRuntime.Setting setting) {
        double v = setting.value();
        if ("%".equals(setting.unit())) return Math.round(v) + "%";
        if (v == Math.rint(v)) return Math.round(v) + setting.unit();
        return String.format("%.1f%s", v, setting.unit());
    }

    private static boolean hovering(Rect rect) {
        return rect != null && rect.contains(Gdx.input.getX(), Gdx.input.getY());
    }

    // ------------------------------------------------------------------ drawing

    private static void drawModsButton() {
        int screenW = Gdx.graphics.getWidth();
        int screenH = Gdx.graphics.getHeight();
        modsButtonRect = computeModsButtonRect(screenW, screenH);
        Rect r = modsButtonRect;
        float glY = screenH - r.yTop() - r.h();
        boolean hover = hovering(r);
        Color fill = visible ? ACCENT : (hover ? BUTTON_OVER : BUTTON_UP);
        batch.begin();
        // soft shadow, then the button itself (same language as the game's menu buttons)
        drawRounded(r.x(), glY - 3, r.w(), r.h(), 9, withAlpha(Color.BLACK, 0.35f));
        drawRounded(r.x(), glY, r.w(), r.h(), 9, fill);
        drawCentered(buttonFont, "Mods", r.x() + r.w() / 2, glY + r.h() / 2, Color.WHITE);
        batch.end();
    }

    private static void drawPanel() {
        int screenW = Gdx.graphics.getWidth();
        int screenH = Gdx.graphics.getHeight();
        List<ModRuntime.LoadedMod> mods = ModRuntime.instance().loadedMods();

        float pad = 16f;
        float panelW = Math.min(680f, screenW - 32f);
        float headerH = 34f;
        float statsH = 20f;
        float sectionH = 22f;
        float rowH = 46f;
        float logLineH = 17f;
        float footerH = 20f;
        float modsSectionH = 0f;
        for (ModRuntime.LoadedMod mod : mods) {
            modsSectionH += rowH + 6f;
            for (ModRuntime.Setting setting : ModRuntime.instance().settingsFor(mod.id())) {
                modsSectionH += setting.type() == ModRuntime.SettingType.BOOLEAN ? 30f : 38f;
            }
        }
        if (mods.isEmpty()) modsSectionH = 26f;
        float panelH = pad + headerH + statsH + 8 + sectionH + 8
                + modsSectionH + 10
                + sectionH + 8 + 8 + MAX_LOG_LINES * logLineH + 10
                + footerH + pad;
        panelH = Math.min(panelH, screenH - 32f);

        float panelX = 16f;
        float slide = (1f - anim) * -14f;
        float panelTopInputY = 16f + slide;
        float panelGlY = screenH - panelTopInputY - panelH;
        float alpha = anim;

        batch.begin();
        drawRounded(panelX, panelGlY - 5, panelW, panelH, 12, withAlpha(Color.BLACK, 0.35f * alpha));
        drawRounded(panelX - 1, panelGlY - 1, panelW + 2, panelH + 2, 13, withAlpha(WINDOW_BORDER, alpha));
        drawRounded(panelX, panelGlY, panelW, panelH, 12, withAlpha(WINDOW_BG, alpha));

        float leftX = panelX + pad;
        float glTop = panelGlY + panelH; // GL y of panel top edge

        // Header: title left, close button right
        float headerBaseline = glTop - pad - 24f;
        titleFont.setColor(withAlpha(Color.WHITE, alpha));
        
        if (activeModConfigId != null) {
            // Draw Back button
            float backSizeW = 60f, backSizeH = 28f;
            float backX = leftX;
            float backGlY = glTop - pad - backSizeH;
            Rect backRect = new Rect(backX, screenH - (backGlY + backSizeH), backSizeW, backSizeH);
            drawRounded(backX, backGlY, backSizeW, backSizeH, 7, withAlpha(hovering(backRect) ? BUTTON_OVER : BUTTON_UP, alpha));
            drawCentered(buttonFont, "Back", backX + backSizeW / 2, backGlY + backSizeH / 2, withAlpha(Color.WHITE, alpha));
            
            titleFont.draw(batch, "Settings: " + activeModConfigId, leftX + backSizeW + pad, headerBaseline);
        } else {
            titleFont.draw(batch, "Genomeia Mod Loader", leftX, headerBaseline);
        }
        
        float closeSize = 28f;
        float closeX = panelX + panelW - pad - closeSize;
        float closeGlY = glTop - pad - closeSize + 4;
        closeButtonRect = new Rect(closeX, screenH - (closeGlY + closeSize), closeSize, closeSize);
        drawRounded(closeX, closeGlY, closeSize, closeSize, 7,
                withAlpha(hovering(closeButtonRect) ? BUTTON_OVER : BUTTON_UP, alpha));
        drawCentered(bodyFont, "X", closeX + closeSize / 2, closeGlY + closeSize / 2, withAlpha(Color.WHITE, alpha));

        float cursorBelowTop = pad + headerH;
        // ... (rest of drawPanel logic)

        cursorBelowTop = textLine(smallFont, leftX, glTop, cursorBelowTop,
                "FPS " + Gdx.graphics.getFramesPerSecond() + "  |  " + mods.size() + " mods (" + countEnabled(mods) + " enabled)"
                        + "  |  " + ModRuntime.instance().transformerTargetCount() + " hooked classes",
                withAlpha(TEXT_DIM, alpha));
        cursorBelowTop += 6f;
        drawSolidRect(leftX, glTop - cursorBelowTop, panelW - 2 * pad, 1.5f, withAlpha(SEPARATOR, alpha));
        cursorBelowTop += 8f;

        cursorBelowTop = textLine(smallFont, leftX, glTop, cursorBelowTop, "LOADED MODS", withAlpha(TEXT_DIM, alpha));
        cursorBelowTop += 8f;
        if (activeModConfigId != null) {
            // Draw only settings for the active mod
            ModRuntime.LoadedMod mod = null;
            for (ModRuntime.LoadedMod m : mods) {
                if (m.id().equals(activeModConfigId)) {
                    mod = m;
                    break;
                }
            }
            if (mod != null) {
                cursorBelowTop = drawModSettings(mod, leftX, glTop, cursorBelowTop, panelW, pad, alpha);
            }
        } else {
            // Draw list of mods
            rows.clear();
            boolHits.clear();
            sliderHits.clear();
            if (mods.isEmpty()) {
                cursorBelowTop = textLine(bodyFont, leftX, glTop, cursorBelowTop, "(no mods loaded)", withAlpha(Color.YELLOW, alpha));
            }
            for (ModRuntime.LoadedMod mod : mods) {
                float rowGlTop = glTop - cursorBelowTop;
                float rowGlY = rowGlTop - rowH;
                Rect rowRect = new Rect(panelX + pad - 6, screenH - rowGlTop, panelW - 2 * pad + 12, rowH);
                rows.add(new Row(rowRect, mod.id()));
                Color rowFill = hovering(rowRect) ? ROW_HOVER : (rows.size() % 2 == 0 ? ROW_ALT : BUTTON_UP);
                drawRounded(panelX + pad - 6, rowGlY, panelW - 2 * pad + 12, rowH, 8, withAlpha(rowFill, alpha));

                // checkbox
                float cbSize = 20f;
                float cbX = leftX + 6;
                float cbY = rowGlY + (rowH - cbSize) / 2;
                drawCheckbox(cbX, cbY, cbSize, mod.enabled(), alpha);

                bodyFont.setColor(withAlpha(Color.WHITE, alpha));
                bodyFont.draw(batch, fit(mod.name(), 34), cbX + cbSize + 12, rowGlY + rowH - 12);
                smallFont.setColor(withAlpha(TEXT_DIM, alpha));
                smallFont.draw(batch, fit("v" + mod.version() + "  ·  " + mod.id(), 44), cbX + cbSize + 12, rowGlY + 15);
                
                // Configure Button
                float configW = 80f;
                float configX = panelX + panelW - pad - configW - 6;
                Rect configRect = new Rect(configX, screenH - rowGlTop, configW, rowH - 6);
                drawRounded(configX, rowGlY + 3, configW, rowH - 6, 6, withAlpha(hovering(configRect) ? BUTTON_OVER : ACCENT, alpha));
                drawCentered(smallFont, "Configure", configX + configW / 2, rowGlY + rowH / 2, withAlpha(Color.WHITE, alpha));
                
                if (Gdx.input.isButtonJustPressed(Input.Buttons.LEFT) && hovering(configRect)) {
                    activeModConfigId = mod.id();
                }

                cursorBelowTop += rowH + 6f;
            }
        }


        cursorBelowTop = textLine(smallFont, leftX, glTop, cursorBelowTop, "RECENT LOG", withAlpha(TEXT_DIM, alpha));
        cursorBelowTop += 8f;
        float logGlTop = glTop - cursorBelowTop;
        float logH = MAX_LOG_LINES * logLineH + 12f;
        drawRounded(leftX, logGlTop - logH, panelW - 2 * pad, logH, 8, withAlpha(INSET_BG, alpha));
        float logCursor = 6f;
        smallFont.setColor(withAlpha(TEXT_LOG, alpha));
        for (String logLine : logTail) {
            smallFont.draw(batch, fit(logLine, 72), leftX + 10, logGlTop - logCursor - 12);
            logCursor += logLineH;
        }
        cursorBelowTop += logH + 10f;

        textLine(smallFont, leftX, glTop, cursorBelowTop,
                "Click a mod to toggle it · F8 or the Mods button closes", withAlpha(TEXT_DIM, alpha));
        batch.end();
    }

    private static void drawCheckbox(float x, float glYBottom, float size, boolean enabled, float alpha) {
        drawRounded(x, glYBottom, size, size, 5, withAlpha(enabled ? ACCENT : INSET_BG, alpha));
        if (enabled) drawCheck(x + size / 2, glYBottom + size / 2, withAlpha(Color.WHITE, alpha));
    }

    private static void drawCheck(float cx, float cy, Color color) {
        // two rotated pill strokes forming a tick, using the rounded texture as a soft bar
        batch.setColor(color);
        drawBar(cx - 4f, cy - 0.5f, 7.5f, 2.4f, -48f);
        drawBar(cx + 2.5f, cy - 1f, 11f, 2.4f, 42f);
        batch.setColor(Color.WHITE);
    }

    private static void drawBar(float cx, float cy, float w, float h, float rotationDeg) {
        batch.draw(roundedRegion, cx - w / 2, cy - h / 2, w / 2, h / 2, w, h, 1f, 1f, rotationDeg);
    }

    /** Draws text where cursorBelowTop is px below the panel top; returns the next cursor. */
    private static float textLine(BitmapFont font, float x, float glTop, float cursorBelowTop, String text, Color color) {
        font.setColor(color);
        font.draw(batch, text, x, glTop - cursorBelowTop - 13f);
        return cursorBelowTop + 20f;
    }

    private static void drawCentered(BitmapFont font, String text, float centerX, float centerY, Color color) {
        GlyphLayout layout = new GlyphLayout(font, text);
        font.setColor(color);
        font.draw(batch, text, centerX - layout.width / 2, centerY + layout.height / 2 - font.getData().capHeight / 2);
    }

    private static void drawSolidRect(float x, float glY, float w, float h, Color color) {
        batch.setColor(color);
        float c = 24f; // fully-opaque centre of the rounded texture
        batch.draw(roundedTex, x, glY, w, h, c / TEX_SIZE, c / TEX_SIZE, (TEX_SIZE - c) / TEX_SIZE, (TEX_SIZE - c) / TEX_SIZE);
        batch.setColor(Color.WHITE);
    }

    /** Nine-slice rounded rectangle tinted with {@code color} (GL coords, y up from bottom). */
    private static void drawRounded(float x, float glY, float w, float h, float radius, Color color) {
        if (w <= 0 || h <= 0) return;
        float c = Math.min(radius, Math.min(w, h) / 2f);
        float s = TEX_CORNER;
        float u0 = 0f, v0 = 0f, u1 = s / TEX_SIZE, v1 = s / TEX_SIZE;
        float u2 = (TEX_SIZE - s) / TEX_SIZE, v2 = (TEX_SIZE - s) / TEX_SIZE, u3 = 1f, v3 = 1f;
        batch.setColor(color);
        // corners
        quad(x, glY, c, c, u0, v0, u1, v1);                                   // bottom-left
        quad(x + w - c, glY, c, c, u2, v0, u3, v1);                           // bottom-right
        quad(x, glY + h - c, c, c, u0, v2, u1, v3);                           // top-left
        quad(x + w - c, glY + h - c, c, c, u2, v2, u3, v3);                   // top-right
        // edges
        quad(x + c, glY, w - 2 * c, c, u1, v0, u2, v1);                       // bottom
        quad(x + c, glY + h - c, w - 2 * c, c, u1, v2, u2, v3);               // top
        quad(x, glY + c, c, h - 2 * c, u0, v1, u1, v2);                       // left
        quad(x + w - c, glY + c, c, h - 2 * c, u2, v1, u3, v2);               // right
        // centre
        quad(x + c, glY + c, w - 2 * c, h - 2 * c, u1, v1, u2, v2);
        batch.setColor(Color.WHITE);
    }

    private static void quad(float x, float y, float w, float h, float u0, float v0, float u1, float v1) {
        if (w <= 0 || h <= 0) return;
        batch.draw(roundedTex, x, y, w, h, u0, v0, u1, v1);
    }

    private static void refreshLogTail() {
        if (logFile == null || !Files.isRegularFile(logFile)) {
            logTail = List.of("(no log file yet)");
            return;
        }
        try {
            List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - MAX_LOG_LINES);
            logTail = new ArrayList<>(lines.subList(from, lines.size()));
            while (logTail.size() < MAX_LOG_LINES) logTail.add("");
        } catch (Exception e) {
            logTail = List.of("(could not read log: " + e.getMessage() + ")");
        }
    }

    private static int countEnabled(List<ModRuntime.LoadedMod> mods) {
        int n = 0;
        for (ModRuntime.LoadedMod mod : mods) if (mod.enabled()) n++;
        return n;
    }

    private static Color withAlpha(Color base, float alpha) {
        return new Color(base.r, base.g, base.b, base.a * alpha);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static String fit(String text, int maxChars) {
        if (text == null) return "";
        String singleLine = text.replace('\n', ' ').replace('\r', ' ');
        return singleLine.length() <= maxChars ? singleLine : singleLine.substring(0, maxChars - 1) + "~";
    }

    private static float drawModSettings(ModRuntime.LoadedMod mod, float leftX, float glTop, float cursorBelowTop, float panelW, float pad, float alpha) {
        ModRuntime rm = ModRuntime.instance();
        List<ModRuntime.Setting> settings = rm.settingsFor(mod.id());
        
        int screenH = Gdx.graphics.getHeight();
        
        float backSizeW = 60f, backSizeH = 28f;
        Rect backRect = new Rect(leftX, screenH - (glTop - pad - backSizeH), backSizeW, backSizeH);
        if (hovering(backRect)) {
            drawRounded(leftX, backRect.yTop, backSizeW, backSizeH, 7, withAlpha(BUTTON_OVER, alpha));
        } else {
            drawRounded(leftX, backRect.yTop, backSizeW, backSizeH, 7, withAlpha(BUTTON_UP, alpha));
        }
        drawCentered(buttonFont, "Back", leftX + backSizeW / 2, backRect.yTop + backSizeH / 2, withAlpha(Color.WHITE, alpha));
        
        float titleX = leftX + backSizeW + pad;
        titleFont.setColor(withAlpha(Color.WHITE, alpha));
        titleFont.draw(batch, "Settings: " + mod.id(), titleX, glTop - pad - 24f);
        
        cursorBelowTop = textLine(smallFont, leftX, glTop, cursorBelowTop, "Loaded mod settings", withAlpha(TEXT_DIM, alpha));
        cursorBelowTop += 8f;
        
        if (settings.isEmpty()) {
            cursorBelowTop = textLine(bodyFont, leftX, glTop, cursorBelowTop, "(no settings for this mod)", withAlpha(Color.YELLOW, alpha));
        } else {
            for (ModRuntime.Setting setting : settings) {
                if (setting.type() == ModRuntime.SettingType.BOOLEAN) {
                    float areaH = 30f;
                    float areaGlTop = glTop - cursorBelowTop;
                    Rect hit = new Rect(leftX + 6, screenH - areaGlTop, panelW - 2 * pad - 12, areaH);
                    boolHits.add(new BoolHit(hit, setting.modId(), setting.key()));
                    drawCheckbox(leftX + 8, areaGlTop - 22, 18f, setting.value() != 0d, alpha);
                    smallFont.setColor(withAlpha(Color.WHITE, alpha));
                    smallFont.draw(batch, fit(setting.label(), 52), leftX + 36, areaGlTop - 10);
                    cursorBelowTop += areaH;
                } else {
                    float areaH = 38f;
                    float areaGlTop = glTop - cursorBelowTop;
                    float trackX = leftX + 150f;
                    float trackW = panelW - 2 * leftX - 250f;
                    if (trackW < 80f) trackW = 170f;
                    Rect hit = new Rect(trackX - 10, screenH - areaGlTop, trackW + 20, areaH);
                    sliderHits.add(new SliderHit(hit, trackX, trackW, setting));
                    smallFont.setColor(withAlpha(Color.WHITE, alpha));
                    smallFont.draw(batch, fit(setting.label(), 24), leftX + 6, areaGlTop - 12);
                    float centerY = areaGlTop - areaH / 2;
                    double frac = setting.max() == setting.min() ? 0d
                            : (setting.value() - setting.min()) / (setting.max() - setting.min());
                    frac = Math.max(0d, Math.min(1d, frac));
                    drawRounded(trackX, centerY - 6, trackW, 12, 6, withAlpha(INSET_BG, alpha));
                    if (frac > 0.01) drawRounded(trackX, centerY - 6, Math.max(12f, (float) frac * trackW), 12, 6, withAlpha(ACCENT, alpha));
                    float thumbX = trackX + (float) frac * trackW;
                    drawRounded(thumbX - 10, centerY - 10, 20, 20, 6, withAlpha(Color.WHITE, alpha));
                    drawRounded(thumbX - 4, centerY - 4, 8, 8, 4, withAlpha(ACCENT, alpha));
                    smallFont.setColor(withAlpha(Color.WHITE, alpha));
                    smallFont.draw(batch, formatSettingValue(setting), trackX + trackW + 14, centerY + 5);
                    cursorBelowTop += areaH;
                }
            }
        }
        
        cursorBelowTop += 4f;
        smallFont.setColor(withAlpha(TEXT_DIM, alpha));
        smallFont.draw(batch, "Click a setting to change \u2022 Click Back to return to mod list", leftX + 6, glTop - 16);
        
        return cursorBelowTop;
    }
}
