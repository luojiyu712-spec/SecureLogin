package com.securelogin.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.Util;

class AuthEditBox extends EditBox {
    private static final int PADDING = 5;
    protected final Font font;
    private final Component hint;
    private final AuthPanel.Transition focus = new AuthPanel.Transition();

    AuthEditBox(Font font, int x, int y, int width, Component label, String hintKey) {
        super(font, x, y, width, 18, label);
        this.font = font;
        hint = Component.translatable("securelogin.hint." + hintKey);
        setBordered(false);
        setTextColor(AuthPanel.TEXT);
        setTextColorUneditable(AuthPanel.MUTED);
    }

    @Override public int getInnerWidth() {
        return getWidth() - 2 * PADDING;
    }

    void renderLabel(GuiGraphics g) {
        g.drawString(font, getMessage(), getX(), getY() - 11, AuthPanel.TEXT, false);
    }

    @Override public void onClick(double mouseX, double mouseY) {
        super.onClick(mouseX - PADDING, mouseY);
    }

    @Override public void setEditable(boolean editable) {
        super.setEditable(editable);
        active = editable;
    }

    @Override public void renderWidget(GuiGraphics g, int mx, int my, float delta) {
        int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
        int insetY = (getHeight() - 8) / 2;
        boolean focused = canConsumeInput();
        AuthPanel.rounded(g, x, y, right, bottom, AuthPanel.EDGE);
        AuthPanel.rounded(g, x + 1, y + 1, right - 1, bottom - 1, focused ? 0xff171523 : 0xff232232);
        g.fill(x + 2, bottom - 1, right - 2, bottom, 0xff756d8f);
        int length = Math.round((getWidth() - 4) * focus.value(focused));
        int start = x + (getWidth() - length) / 2;
        if (length > 0) g.fill(start, bottom - 2, start + length, bottom, AuthPanel.LILAC);
        g.enableScissor(x + PADDING, y + 1, right - 1, bottom - 2);
        if (getValue().isEmpty()) {
            if (active) {
                String visible = font.plainSubstrByWidth(hint.getString(), getInnerWidth() - 2);
                g.drawString(font, visible, x + PADDING + 2, y + insetY, AuthPanel.MUTED, false);
            }
            if (focused && Util.getMillis() / 500 % 2 == 0)
                g.fill(x + PADDING, y + insetY - 1, x + PADDING + 1, y + insetY + 8, AuthPanel.TEXT);
        } else {
            g.pose().pushPose();
            g.pose().translate(PADDING, insetY, 0);
            renderValue(g, mx, my, delta);
            g.pose().popPose();
        }
        g.disableScissor();
    }

    protected void renderValue(GuiGraphics g, int mx, int my, float delta) {
        super.renderWidget(g, mx, my, delta);
    }
}
