package com.securelogin.client;

import java.util.List;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;

/** Shared surfaces for the authentication screens, in scaled GUI coordinates. */
final class AuthPanel {
    static final int TEXT = 0xfffaf9fc;
    static final int SECONDARY = 0xffc5c1cd;
    static final int ACCENT = 0xffc7b8ff;
    static final int WARNING = 0xffffd58c;
    static final int ERROR = 0xffffaaa9;
    static final int SUCCESS = 0xffa1dfb7;
    private static final int EDGE = 0xff56535e;
    private static final int SURFACE = 0xff282830;
    private long firstFrame = -1;

    // Advance by elapsed time so hover and focus can reverse mid-transition.
    static final class Transition {
        private long lastFrame = -1;
        private float progress;

        float value(boolean on) {
            long now = Util.getMillis();
            double scale = Minecraft.getInstance().options.screenEffectScale().get();
            float step = scale == 0 ? 1 : (float)((now - (lastFrame < 0 ? now : lastFrame)) / (140 * scale));
            lastFrame = now;
            progress = Mth.clamp(progress + (on ? step : -step), 0, 1);
            return progress * progress * (3 - 2 * progress);
        }
    }

    // Stepped corners stay crisp at Minecraft's integer GUI scales.
    static void rounded(GuiGraphics g, int left, int top, int right, int bottom, int color) {
        g.fill(left + 2, top, right - 2, top + 1, color);
        g.fill(left + 1, top + 1, right - 1, top + 2, color);
        g.fill(left, top + 2, right, bottom - 2, color);
        g.fill(left + 1, bottom - 2, right - 1, bottom - 1, color);
        g.fill(left + 2, bottom - 1, right - 2, bottom, color);
    }

    void draw(GuiGraphics g, int width, int height, int contentTop, int contentBottom, int contentWidth) {
        int left = Math.max(2, (width - contentWidth) / 2 - 9);
        int right = width - left;
        int top = Math.max(1, contentTop - 9);
        int bottom = Math.min(height - 1, contentBottom + 7);
        long now = Util.getMillis();
        if (firstFrame < 0) firstFrame = now;
        double scale = Minecraft.getInstance().options.screenEffectScale().get();
        float reveal = scale == 0 ? 1 : (float)Math.min(1, (now-firstFrame)/(200*scale));
        g.fillGradient(0, 0, width, height, FastColor.ARGB32.lerp(reveal, 0x503a3449, 0xb43a3449), 0xc121242c);
        rounded(g, left - 1, top + 2, right + 1, bottom + 3, 0x66000000);
        rounded(g, left, top, right, bottom, EDGE);
        rounded(g, left + 1, top + 1, right - 1, bottom - 1, SURFACE);
        int divider = contentTop + 12;
        if (divider + 4 < bottom) {
            g.fillGradient(left + 2, top + 1, right - 2, divider, 0xff4c465b, 0xff353440);
            g.fill(left + 1, divider, right - 1, divider + 1, EDGE);
            int span = Math.round((right - left - 4) * .18f * reveal);
            g.fill(width/2-span, divider, width/2+span, divider+1, ACCENT);
        }
    }

    static void title(GuiGraphics g, Font font, Component title, int center, int y, int color) {
        int left = center - (font.width(title) + 16) / 2;
        // Small padlock in the title bar, drawn at the same pixel scale as the font.
        g.fill(left + 3, y - 1, left + 7, y, ACCENT);
        g.fill(left + 2, y, left + 3, y + 4, ACCENT);
        g.fill(left + 7, y, left + 8, y + 4, ACCENT);
        rounded(g, left, y + 3, left + 10, y + 10, ACCENT);
        g.fill(left + 4, y + 5, left + 6, y + 8, SURFACE);
        g.drawString(font, title, left + 16, y, color, false);
    }

    static void drawCodes(GuiGraphics g, Font font, int centerX, int top, int availableWidth, List<String> codes) {
        int half = (availableWidth - 6) / 2;
        boolean columns = codes.stream().allMatch(code -> font.width(code) + 8 <= half);
        for (int i = 0; i < codes.size(); i++) {
            int cellWidth = columns ? half : availableWidth;
            int left = centerX - availableWidth / 2 + (columns && i >= 5 ? half + 6 : 0);
            int row = top + (columns ? (i % 5) * 21 : i * 11);
            int height = columns ? 18 : 10;
            rounded(g, left, row, left + cellWidth, row + height, 0xff403e46);
            String code = codes.get(i);
            g.drawString(font, code, left + (cellWidth - font.width(code)) / 2, row + (height - font.lineHeight) / 2, TEXT, false);
        }
    }

    static class Control extends Button {
        private final boolean primary;
        private final Transition hover = new Transition();

        Control(Builder builder) { this(builder, false); }

        static Control primary(Builder builder) { return new Control(builder, true); }

        private Control(Builder builder, boolean primary) {
            super(builder);
            this.primary = primary;
        }

        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float delta) {
            int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
            boolean emphasized = primary && active;
            float amount = hover.value(active && isHoveredOrFocused());
            int fill = !active ? 0xff34343b : emphasized
                    ? FastColor.ARGB32.lerp(amount, 0xff695496, 0xff866ab5)
                    : FastColor.ARGB32.lerp(amount, 0xff393942, 0xff514c60);
            int border = active && isFocused() ? TEXT : emphasized ? ACCENT
                    : FastColor.ARGB32.lerp(amount, EDGE, 0xff9c90b6);
            rounded(g, x, y, right, bottom, border);
            rounded(g, x + 1, y + 1, right - 1, bottom - 1, fill);
            drawLabel(g, Minecraft.getInstance().font, active ? TEXT : 0xffaaa6b1);
        }

        protected void drawLabel(GuiGraphics g, Font font, int color) {
            int textWidth = font.width(getMessage());
            if (textWidth <= getWidth() - 6) {
                g.drawString(font, getMessage(), getX() + (getWidth() - textWidth) / 2,
                        getY() + (getHeight() - font.lineHeight) / 2 + 1, color, false);
            } else {
                renderScrollingString(g, font, 3, color);
            }
        }
    }

    static final class TrashButton extends Control {
        TrashButton(Builder builder) { super(builder); }

        @Override protected void drawLabel(GuiGraphics g, Font font, int color) {
            int x = getX() + (getWidth() - 10) / 2;
            int y = getY() + (getHeight() - 12) / 2;
            int ink = isHoveredOrFocused() ? ERROR : color;
            g.fill(x + 3, y, x + 7, y + 1, ink);
            g.fill(x, y + 2, x + 10, y + 3, ink);
            g.renderOutline(x + 1, y + 4, 8, 8, ink);
            g.fill(x + 4, y + 6, x + 5, y + 10, ink);
        }
    }

}
