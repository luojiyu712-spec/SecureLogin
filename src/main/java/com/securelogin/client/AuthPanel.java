package com.securelogin.client;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.List;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;

/** Common rendering primitives for the player and administrator screens. */
final class AuthPanel {
    static final int TEXT = 0xfffaf9fc;
    static final int BG = 0xff1d1c2b;
    static final int EDGE = 0xff49465e;
    static final int MUTED = 0xffb0acc6;
    static final int SURFACE = 0xff2a293c;
    static final int LILAC = 0xffccbcff;
    static final int MINT = 0xff87e5bd;
    static final int ROSE = 0xffffa5b2;
    static final int AMBER = 0xffffce8f;
    private static final ResourceLocation SKY = ResourceLocation.fromNamespaceAndPath("securelogin","textures/gui/admin_sky.png");
    private static final ResourceLocation ICONS = ResourceLocation.fromNamespaceAndPath("securelogin","textures/gui/admin_icons.png");

    // Coordinates in the 128 x 64 atlas, in reading order at a 16-pixel stride.
    enum Icon {
        USERS, SIGNAL, MAIL, SETTINGS, PERSON, DEVICE, HISTORY, CLOSE,
        BACK, PREV, NEXT, SEARCH, COPY, REFRESH, LOCK, UNLOCK,
        KEY, BLOCK, CHECK, FILE, SHIELD, WARNING, EYE, EYE_OFF,
        TRASH, EDIT;

        void draw(GuiGraphics g, int x, int y, int ink) {
            RenderSystem.enableBlend();
            g.setColor((ink >> 16 & 255) / 255f, (ink >> 8 & 255) / 255f, (ink & 255) / 255f, 1);
            g.blit(ICONS,x,y,ordinal()%8*16,ordinal()/8*16,12,12,128,64);
            g.setColor(1,1,1,1);
            RenderSystem.disableBlend();
        }
    }

    static void crest(GuiGraphics g, int x, int y) {
        RenderSystem.enableBlend();
        g.blit(ICONS,x,y,64,44,20,20,128,64);
        RenderSystem.disableBlend();
    }

    static float ease(long since, int duration) {
        double scale = Minecraft.getInstance().options.screenEffectScale().get();
        if (scale == 0) return 1;
        float t = Math.min(1, (Util.getMillis() - since) / (float)(duration * scale));
        return 1 - (1-t)*(1-t)*(1-t);
    }

    static void window(GuiGraphics g, int x, int y, int width, int height) {
        int right = x + width, bottom = y + height;
        rounded(g,x-3,y+1,right+3,bottom+5,0x38050712);
        rounded(g,x-1,y+2,right+1,bottom+3,0x79050712);
        rounded(g,x,y,right,bottom,0xff696381);
        rounded(g,x+1,y+1,right-1,bottom-1,BG);
        g.fill(x+2,y+1,right-2,y+37,0xff25233d);
        int span = Math.min(320,width-4);
        g.blit(SKY,right-2-span,y+1,320-span,0,span,36,320,36);
        if (Minecraft.getInstance().options.screenEffectScale().get() > 0) {
            for (int i=0; i<3; i++) {
                double glow = Math.sin(Util.getMillis() * .0022 + i*2.1);
                int sx=right-153+i*42, sy=y+6+(i==1 ? 5 : 0);
                int light = ((int)(106+90*glow)<<24) | 0xffedd6;
                g.fill(sx,sy-1,sx+1,sy+2,light);
                g.fill(sx-1,sy,sx+2,sy+1,light);
            }
        }
        g.fill(x+1,y+37,right-1,y+38,0xff4b4667);
    }

    static String fit(Font font, String text, int width) {
        if (font.width(text) <= width) return text;
        return font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
    }

    static int tint(String state) {
        return switch (state) {
            case "ACTIVE", "TRUSTED" -> MINT;
            case "BLOCKED", "LOCKED" -> ROSE;
            case "REVOKED" -> MUTED;
            default -> AMBER;
        };
    }

    static void badge(GuiGraphics g, Font font, String text, int left, int cy, int ink) {
        rounded(g,left,cy-7,left+font.width(text)+15,cy+7,FastColor.ARGB32.lerp(.14f,BG,ink));
        g.fill(left+4,cy-1,left+7,cy+2,ink);
        g.drawString(font,text,left+10,cy-4,ink,false);
    }

    enum Style { TAB, ACTIVE_TAB, GHOST, NORMAL, PRIMARY, DANGER, ROW }

    static class Control extends Button {
        final Transition hover = new Transition();
        private final Icon icon;
        private final Style style;
        private final boolean iconOnly;

        Control(Builder builder, Icon icon, Style style, boolean iconOnly) {
            super(builder);
            this.icon = icon;
            this.style = style;
            this.iconOnly = iconOnly;
        }

        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float delta) {
            int x = getX(), y = getY(), right = x+getWidth(), bottom = y+getHeight();
            boolean focus = isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
            float t = hover.value(active && (isHovered() || focus));
            int ink = switch (style) {
                case DANGER -> ROSE;
                case ACTIVE_TAB -> LILAC;
                case PRIMARY -> 0xff211a38;
                case TAB, GHOST -> FastColor.ARGB32.lerp(t,MUTED,TEXT);
                default -> TEXT;
            };
            int fill = switch (style) {
                case PRIMARY -> FastColor.ARGB32.lerp(t,0xffbfabfa,0xffdfd2ff);
                case DANGER -> FastColor.ARGB32.lerp(t,0xff492b3e,0xff68364d);
                case ACTIVE_TAB -> 0xff38334f;
                case TAB, GHOST -> FastColor.ARGB32.lerp(t,0x002f2d43,0xff403857);
                case ROW -> FastColor.ARGB32.lerp(t,SURFACE,0xff3e3856);
                case NORMAL -> FastColor.ARGB32.lerp(t,0xff37344c,0xff51486c);
            };
            if (!active && style != Style.ROW) { fill = 0xff262534; ink = 0xff868198; }
            if (style == Style.TAB || style == Style.ACTIVE_TAB) {
                g.fill(x,y,right,bottom,fill);
            } else {
                rounded(g,x,y,right,bottom,fill);
                if (style == Style.ROW && t > 0) {
                    int span = Math.round(t*(getHeight()/2-4));
                    g.fill(x,y+getHeight()/2-span,x+2,y+getHeight()/2+span,LILAC);
                }
            }
            if (focus) g.renderOutline(x,y,getWidth(),getHeight(),LILAC);
            content(g, Minecraft.getInstance().font, ink, t);
        }

        protected void content(GuiGraphics g, Font font, int ink, float hover) {
            int mid = getY()+getHeight()/2;
            int textWidth = iconOnly ? 0 : font.width(getMessage());
            int gap = iconOnly ? 0 : 4;
            boolean showIcon = icon != null && textWidth + gap + 16 <= getWidth();
            int span = textWidth + (showIcon ? 12 + gap : 0);
            int left = getX() + (getWidth()-span)/2;
            if (showIcon) {
                icon.draw(g,left,mid-6,ink);
                left += 12 + gap;
            }
            if (iconOnly) return;
            if (textWidth > getWidth()-4) renderScrollingString(g,font,2,ink);
            else g.drawString(font,getMessage(),left,mid-4,ink,false);
        }
    }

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

    static void drawCodes(GuiGraphics g, Font font, int centerX, int top, int availableWidth, List<String> codes) {
        int half = (availableWidth - 6) / 2;
        boolean columns = codes.stream().allMatch(code -> font.width(code) + 8 <= half);
        for (int i = 0; i < codes.size(); i++) {
            int cellWidth = columns ? half : availableWidth;
            int left = centerX - availableWidth / 2 + (columns && i >= 5 ? half + 6 : 0);
            int row = top + (columns ? (i % 5) * 21 : i * 10);
            int height = columns ? 18 : 10;
            rounded(g, left, row, left + cellWidth, row + height, SURFACE);
            String code = codes.get(i);
            g.drawString(font, code, left + (cellWidth - font.width(code)) / 2, row + (height - font.lineHeight) / 2, TEXT, false);
        }
    }

    private AuthPanel() {}
}
