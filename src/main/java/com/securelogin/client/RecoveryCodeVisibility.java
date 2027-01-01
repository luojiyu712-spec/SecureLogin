package com.securelogin.client;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import static com.securelogin.client.AuthPanel.*;

/** A reveal belongs to this screen. Rebuilding widgets must not extend its lifetime. */
final class RecoveryCodeVisibility {
    private static final long REVEAL_TIME = TimeUnit.SECONDS.toNanos(30);
    private final LongSupplier clock;
    private boolean hidden = true;
    private long revealedAt;
    private Button visibility;
    private long copied;
    private boolean copyFailed;

    RecoveryCodeVisibility() { this(System::nanoTime); }
    RecoveryCodeVisibility(LongSupplier clock) { this.clock = clock; }

    String buttonKey() { return hidden ? "securelogin.codes_show" : "securelogin.codes_hide"; }

    void toggle() {
        copyFailed = false;
        if (hidden) revealedAt = clock.getAsLong();
        setHidden(!hidden);
    }

    void copy(List<String> codes) {
        hide();
        copied = RecoveryCodeCopy.copy(codes);
        copyFailed = copied == 0;
    }

    void hide() { setHidden(true); }

    private void setHidden(boolean value) {
        if (hidden == value) return;
        hidden = value;
        if (visibility != null) visibility.setMessage(Component.translatable(buttonKey()));
    }

    void tick() {
        if (!hidden) update(Minecraft.getInstance().isWindowActive());
    }

    void update(boolean focused) {
        if (!hidden && (!focused || clock.getAsLong() - revealedAt >= REVEAL_TIME)) hide();
    }

    List<String> displayedCodes(List<String> codes) { return hidden ? List.of() : codes; }

    Button button(int x, int y, int width) {
        visibility = Button.builder(Component.translatable(buttonKey()), button -> toggle())
                .bounds(x, y, width, 20).build(b -> new Control(b, Icon.SHIELD, Style.NORMAL, false));
        return visibility;
    }

    void draw(GuiGraphics g, Font font, int centerX, int top, int width, List<String> codes) {
        tick();
        var visible = displayedCodes(codes);
        if (!visible.isEmpty()) {
            drawCodes(g, font, centerX, top, width, visible);
            return;
        }
        if (!hidden) return;
        int left = centerX - width / 2;
        rounded(g, left, top, left + width, top + 102, SURFACE);
        int seconds = RecoveryCodeCopy.secondsLeft(copied);
        int color = copyFailed ? AMBER : seconds > 0 ? MINT : LILAC;
        Icon.EYE_OFF.draw(g, centerX - 6, top + 14, color);
        String title = copyFailed ? "codes_copy_failed" : seconds > 0 ? "codes_copied" : "codes_hidden";
        String hint = copyFailed ? "codes_retry" : seconds > 0 ? "codes_paste" : "codes_save_first";
        line(g, font, centerX, top + 36, width, color, Component.translatable("securelogin." + title));
        line(g, font, centerX, top + 56, width, MUTED, Component.translatable("securelogin." + hint));
        line(g, font, centerX, top + 73, width, MUTED, seconds > 0
                ? Component.translatable("securelogin.codes_clear_timer", seconds)
                : Component.translatable("securelogin.codes_auto_hide"));
    }

    private static void line(GuiGraphics g, Font font, int x, int y, int width, int color, Component text) {
        String message = fit(font, text.getString(), width - 16);
        g.drawString(font, message, x - font.width(message) / 2, y, color, false);
    }
}
