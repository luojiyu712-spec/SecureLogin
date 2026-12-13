package com.securelogin.client;

import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

final class SecretEditBox extends AuthEditBox {
    // Larger than the protocol limit so an overlong value is rejected as a whole on submit.
    private static final int EDIT_LIMIT = 1024;
    private final Consumer<String> invalidInput;
    private boolean rejected;
    private boolean revealed;
    private Button visibility;

    SecretEditBox(Font font, int x, int y, int width, Component label, String hintKey, Consumer<String> invalidInput) {
        super(font, x, y, width, label, hintKey);
        this.invalidInput = invalidInput;
        setMaxLength(EDIT_LIMIT);
        setFormatter((value, offset) -> FormattedCharSequence.forward(revealed ? value : "*".repeat(value.length()), Style.EMPTY));
        setResponder(value -> rejected = false);
    }

    @Override
    public void insertText(String text) {
        if (text.length() > EDIT_LIMIT - getValue().length() + getHighlighted().length()
                || !SharedConstants.filterText(text).equals(text)) {
            rejected = true;
            invalidInput.accept("securelogin.input_rejected");
            return;
        }
        super.insertText(text);
    }

    @Override public void setEditable(boolean editable) {
        super.setEditable(editable);
        if (!editable) revealed = false;
        if (visibility != null) {
            visibility.active = editable;
            if (!editable) {
                var show = Component.translatable("securelogin.show_input");
                visibility.setMessage(show);
                visibility.setTooltip(Tooltip.create(show));
            }
        }
    }

    Button visibilityButton() {
        setWidth(getWidth() - 26);
        var show = Component.translatable("securelogin.show_input");
        visibility = Button.builder(show, button -> {
            revealed = !revealed;
            var caption = revealed ? Component.translatable("securelogin.hide_input") : show;
            button.setMessage(caption);
            button.setTooltip(Tooltip.create(caption));
        }).bounds(getX() + getWidth() + 4, getY(), 22, getHeight()).tooltip(Tooltip.create(show))
                .build(builder -> new AuthPanel.Control(builder, null, AuthPanel.Style.NORMAL, true) {
                    @Override protected void content(GuiGraphics g, Font font, int ink, float hover) {
                        (revealed ? AuthPanel.Icon.EYE_OFF : AuthPanel.Icon.EYE)
                                .draw(g, getX() + 5, getY() + 3, revealed ? AuthPanel.AMBER : ink);
                    }
                });
        visibility.active = active;
        return visibility;
    }

    boolean rejectedInput() {
        return rejected;
    }

    void takeValueFrom(SecretEditBox old) {
        setValue(old.getValue());
        rejected = old.rejected;
        old.setValue("");
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (canConsumeInput() && !SharedConstants.isAllowedChatCharacter(character)) {
            rejected = true;
            invalidInput.accept("securelogin.input_rejected");
            return true;
        }
        return super.charTyped(character, modifiers);
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        return getMessage().copy();
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (isFocused() && (Screen.isCopy(key) || Screen.isCut(key))) return true;
        return super.keyPressed(key, scanCode, modifiers);
    }
}
