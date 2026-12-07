package com.securelogin.client;

import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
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

    net.minecraft.client.gui.components.Button visibilityButton() {
        int width = getWidth();
        setWidth(width - 48);
        return net.minecraft.client.gui.components.Button.builder(Component.translatable("securelogin.show_input"), button -> {
            revealed = !revealed;
            button.setMessage(Component.translatable(revealed ? "securelogin.hide_input" : "securelogin.show_input"));
        }).bounds(getX() + width - 44, getY(), 44, 18).build(AuthPanel.Control::new);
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
