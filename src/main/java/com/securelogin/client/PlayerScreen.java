package com.securelogin.client;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import static com.securelogin.client.AuthPanel.*;

/** Shared frame for the login sequence and in-world player dialogs. */
abstract class PlayerScreen extends Screen {
    private static final ResourceLocation LAKE = ResourceLocation.fromNamespaceAndPath("securelogin", "textures/gui/lake.png");
    private long opened;
    private Component heading;
    private boolean handlingClick;
    private EditBox focusAfterClick;
    private int frameX, frameY, frameWidth, frameHeight;
    private double renderedRise;
    protected int left, top, inner, bottom;

    PlayerScreen(Component title) {
        super(title);
    }

    protected final void rejectInput(CredentialCorrection correction, String error, EditBox field) {
        correction.report(error, field instanceof SecretEditBox secret ? secret.hintKey() : null);
        focusField(field);
    }

    private void focusField(EditBox field) {
        if (field == null || !field.active || !field.visible || minecraft.screen != this
                || !children().contains(field)) return;
        if (handlingClick) {
            // The screen gives focus to the clicked button after its callback returns.
            focusAfterClick = field;
            return;
        }
        for (var child : children()) {
            if (child instanceof SecretEditBox secret) secret.conceal();
        }
        setDragging(false);
        setFocused(field);
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (minecraft.screen == this && getFocused() instanceof SecretEditBox field && field.canConsumeInput()
                && children().contains(field) && field.selectWarningByKey(key, modifiers)) {
            focusField(field);
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0 && minecraft.screen == this) {
            for (var child : children()) {
                if (child instanceof SecretEditBox field && field.warningAt(mx, my - renderedRise)
                        && field.selectWarning()) {
                    focusField(field);
                    return true;
                }
            }
        }
        handlingClick = true;
        try {
            return super.mouseClicked(mx, my, button);
        } finally {
            handlingClick = false;
            EditBox field = focusAfterClick;
            focusAfterClick = null;
            if (field != null) focusField(field);
        }
    }

    protected final void layout(Component caption, int preferredWidth, int preferredHeight) {
        opened = Util.getMillis();
        heading = caption;
        frameWidth = Math.min(preferredWidth, width - 16);
        frameHeight = Math.min(preferredHeight, height - 12);
        frameX = (width - frameWidth) / 2;
        frameY = (height - frameHeight) / 2;
        left = frameX + 11;
        inner = frameWidth - 22;
        top = frameY + 46;
        bottom = frameY + frameHeight - 10;
    }

    protected final Button button(Component caption, Icon icon, Style style, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(caption, b -> action.run()).bounds(x, y, w, 20)
                .build(builder -> new Control(builder, icon, style, false)));
    }

    protected final Button actions(Component caption, Icon icon, Runnable action) {
        int w = inner * 2 / 3;
        var submit = button(caption, icon, Style.PRIMARY, left, bottom - 20, w, action);
        button(CommonComponents.GUI_CANCEL, null, Style.NORMAL,
                left + w + 5, bottom - 20, inner - w - 5, this::onClose);
        return submit;
    }

    protected final void paragraph(GuiGraphics g, Component text, int y, int color) {
        for (var line : font.split(text, inner)) {
            g.drawString(font, line, (width - font.width(line)) / 2, y, color, false);
            y += font.lineHeight + 1;
        }
    }

    protected final void waiting(GuiGraphics g, int y) {
        paragraph(g, Component.translatable("securelogin.wait"), y, MUTED);
        int cx = width / 2;
        rounded(g, cx - 45, y + 15, cx + 45, y + 20, SURFACE);
        int dx = minecraft.options.screenEffectScale().get() == 0 ? 0 : (int)(34 * Math.sin(Util.getMillis() * .004));
        g.fill(cx + dx - 9, y + 17, cx + dx + 9, y + 18, LILAC);
    }

    private void backdrop(GuiGraphics g) {
        if (minecraft.level != null) {
            renderBackground(g);
            g.fillGradient(0, 0, width, height, 0x78191234, 0x9c11101f);
            return;
        }
        // Cover the viewport without stretching the pixel art on ultrawide or 4:3 screens.
        int w = Math.max(width, (height * 16 + 8) / 9);
        int h = Math.max(height, (width * 9 + 15) / 16);
        int x = (width - w) / 2, y = (height - h) / 2;
        g.blit(LAKE, x, y, w, h, 0, 0, 480, 270, 480, 270);
        if (minecraft.options.screenEffectScale().get() == 0) return;
        // Anchor the glints to the moon's reflection in texture coordinates.
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(w / 480f, h / 270f, 1);
        double time = Util.getMillis() * .0016;
        for (int i = 0; i < 9; i++) {
            double phase = time + i * 2.4;
            int px = 64 + i * 13 % 19 + (int)(Math.sin(phase) * 4);
            int py = 167 + i * 6;
            int alpha = (int)(62 + 58 * Math.sin(phase * 1.5));
            g.fill(px, py, px + 5 + i % 4, py + 1, (alpha << 24) | 0xffdfac);
        }
        g.pose().popPose();
    }

    @Override public final void render(GuiGraphics g, int mx, int my, float delta) {
        backdrop(g);
        double scale = minecraft.getWindow().getGuiScale();
        double rise = Math.round(5 * scale * (1 - ease(opened, 190))) / scale;
        renderedRise = rise;
        int localY = my - (int)Math.round(rise);
        g.pose().pushPose();
        g.pose().translate(0, rise, 0);
        window(g, frameX, frameY, frameWidth, frameHeight);
        crest(g, left, frameY + 9);
        int x = left + 25;
        int y = frameY + 15;
        int brand = font.width("SecureLogin");
        if (font.width(heading) + brand + 55 <= inner) {
            g.drawString(font, "SecureLogin", x, y, TEXT, false);
            x += brand + 8;
            g.fill(x, y - 2, x + 1, y + 10, 0xff80749b);
            x += 8;
        }
        g.drawString(font, heading, x, y, TEXT);
        renderContent(g, mx, localY);
        for (var child : children()) {
            if (child instanceof AuthEditBox field) field.renderLabel(g);
            if (child instanceof SecretEditBox field && field.warningAt(mx, my - rise)) {
                setTooltipForNextRenderPass(field.warningHint());
            }
        }
        super.render(g, mx, localY, delta);
        g.pose().popPose();
    }

    protected abstract void renderContent(GuiGraphics g, int mx, int my);
}
