package com.securelogin.client;

import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

final class SecretEditBox extends AuthEditBox {
    // Larger than the protocol limit so an overlong value is rejected as a whole on submit.
    private static final int EDIT_LIMIT = 1024;
    private final CredentialCorrection correction;
    private final String hintKey;
    private final CapsLockIndicator capsLock;
    private boolean transferring;
    private PasswordLength length;
    private CodeLength codeLength;
    private CodeFormatWarning.Summary formatWarning;
    private int warningLeft, warningRight;
    private CodeWarningSelection selectedWarning;
    private boolean rejected;
    private boolean rejectedLineBreak;
    private final SecretReveal reveal = new SecretReveal(System::nanoTime);
    private int displayedSeconds = -1;
    private Button visibility;

    SecretEditBox(Font font, int x, int y, int width, Component label, String hintKey, CredentialCorrection correction) {
        super(font, x, y, width, label, hintKey);
        this.correction = correction;
        this.hintKey = hintKey;
        this.capsLock = new CapsLockIndicator(hintKey);
        setMaxLength(EDIT_LIMIT);
        setFormatter((value, offset) -> FormattedCharSequence.forward(reveal.shown() ? value
                : "*".repeat(codeLength == null ? value.length() : value.codePointCount(0, value.length())), Style.EMPTY));
        setResponder(value -> {
            invalidateWarning();
            rejected = false;
            rejectedLineBreak = false;
            if ("new_password".equals(hintKey)) {
                length = getValue().isEmpty() ? null : PasswordLength.measure(getValue());
            } else {
                codeLength = CodeLength.measure(hintKey, getValue());
                formatWarning = CodeFormatWarning.summarize(hintKey, getValue());
            }
            if (value.isEmpty()) conceal();
            if (!transferring) correction.edited(hintKey, getValue());
        });
    }

    String hintKey() {
        return hintKey;
    }

    static Component confirmationWarning(EditBox password, EditBox confirmation) {
        if (!(confirmation instanceof SecretEditBox repeat) || !"confirm_password".equals(repeat.hintKey)
                || !(password instanceof SecretEditBox first) || !"new_password".equals(first.hintKey)
                || !first.active || !repeat.active || !first.visible || !repeat.visible
                || first.rejected || repeat.rejected || !windowActive()) return null;
        return PasswordConfirmation.shouldWarn(first.getValue(), repeat.getValue(), repeat.isFocused())
                ? Component.translatable(PasswordConfirmation.ERROR) : null;
    }

    @Override
    public void insertText(String text) {
        if (text.length() > EDIT_LIMIT - getValue().length() + getHighlighted().length()
                || !SharedConstants.filterText(text).equals(text)) {
            rejectEdit(text);
            return;
        }
        super.insertText(text);
    }

    private void rejectEdit(String text) {
        invalidateWarning();
        rejected = true;
        // A rejected paste never reaches the responder. Keep the original field value intact.
        rejectedLineBreak = CodeFormatWarning.rejectedLineBreak(hintKey, text);
        formatWarning = null;
        correction.report("securelogin.input_rejected", hintKey);
    }

    @Override public void setEditable(boolean editable) {
        super.setEditable(editable);
        invalidateWarning();
        if (!editable) conceal();
        if (visibility != null) visibility.active = editable;
    }

    void conceal() {
        reveal.hide();
        refreshButton();
    }

    private void toggleVisibility() {
        if (!active) return;
        if (!reveal.shown()) {
            // Do not retain a previous screen or field across connections.
            Screen screen = Minecraft.getInstance().screen;
            if (screen == null || !screen.children().contains(this)) return;
            for (var child : screen.children()) {
                if (child instanceof SecretEditBox field && field != this) field.conceal();
            }
        }
        reveal.toggle();
        refreshButton();
    }

    private void refreshButton() {
        if (visibility == null) return;
        int seconds = reveal.secondsLeft();
        if (displayedSeconds == seconds) return;
        displayedSeconds = seconds;
        visibility.setMessage(Component.translatable(seconds > 0 ? "securelogin.hide_input" : "securelogin.show_input"));
        visibility.setTooltip(Tooltip.create(seconds > 0
                ? Component.translatable("securelogin.input_hide_hint", seconds)
                : Component.translatable("securelogin.input_show_hint", SecretReveal.DURATION_SECONDS)));
    }

    private static boolean windowActive() { return Minecraft.getInstance().isWindowActive(); }

    private void updateVisibility() {
        if (!reveal.shown()) return;
        reveal.update(windowActive());
        refreshButton();
    }

    @Override public void tick() {
        updateVisibility();
        capsLock.update(windowActive(), isFocused(), active && visible);
        super.tick();
    }

    private boolean capsWarning() {
        return capsLock.warning() && canConsumeInput() && windowActive();
    }

    private boolean spaceWarning() {
        return active && visible && windowActive() && PasswordSpaceWarning.shouldShow(hintKey, getValue());
    }

    private PasswordLength lengthStatus() {
        return length != null && active && visible && !rejected && windowActive() ? length : null;
    }

    private CodeLength codeLengthStatus() {
        return codeLength != null && active && visible && !rejected && windowActive() ? codeLength : null;
    }

    private CodeFormatWarning codeFormatWarning() {
        if (!active || !visible || !windowActive()) return null;
        if (rejectedLineBreak) return CodeFormatWarning.LINE_BREAK;
        return formatWarning == null ? null : formatWarning.first().warning();
    }

    private int codeFormatPosition() {
        // A rejected paste has no position in the unchanged contents of this box.
        return !rejected && codeFormatWarning() != null ? formatWarning.first().position() : 0;
    }

    private int codeFormatRemaining() {
        return codeFormatPosition() > 0 ? formatWarning.remaining() : 0;
    }

    private Component positionLabel(int position) {
        return Component.translatable(formatWarning.first().positionKey(), Integer.toString(position));
    }

    private Component withRemaining(Component reason, int remaining) {
        return Component.translatable("securelogin.code_more", reason, Integer.toString(remaining));
    }

    Component warningHint() {
        var action = SecurityCenterKey.warningAction();
        int remaining = codeFormatRemaining();
        if (remaining == 0) return action;
        return Component.empty().append(withRemaining(positionLabel(codeFormatPosition()), remaining))
                .append("\n").append(action);
    }

    private void invalidateWarning() {
        warningLeft = warningRight = 0;
        selectedWarning = null;
    }

    boolean warningAt(double mx, double my) {
        return mx >= warningLeft && mx < warningRight && my >= getY() - 12 && my < getY() - 1
                && codeFormatPosition() > 0;
    }

    boolean selectWarning() {
        if (codeFormatPosition() == 0) return false;
        var selection = CodeWarningSelection.resolve(hintKey, getValue(), formatWarning.first());
        if (selection == null) return false;
        // moveCursorTo would also notify the text responder. Selecting must not edit the form.
        setCursorPosition(selection.end());
        setHighlightPos(selection.start());
        selectedWarning = selection;
        return true;
    }

    boolean selectWarningByKey(int key, int modifiers) {
        // Skip all binding lookups for passwords and fields without a selectable warning.
        return codeFormatPosition() > 0 && SecurityCenterKey.selectsWarning(key, modifiers) && selectWarning();
    }

    @Override void renderLabel(GuiGraphics g) {
        warningLeft = warningRight = 0;
        var status = codeLengthStatus();
        var warning = codeFormatWarning();
        if (status == null && warning == null) {
            super.renderLabel(g);
            return;
        }
        int right = visibility == null ? getX() + getWidth() : visibility.getX() + visibility.getWidth();
        int y = getY() - 11;
        String title = getMessage().getString();
        String progress = status == null ? "" : status.label();
        int countWidth = status == null ? 0 : font.width(progress) + 8;
        if (warning != null) {
            int position = codeFormatPosition();
            int remaining = codeFormatRemaining();
            Component primary = position > 0 ? positionLabel(position)
                    : Component.translatable(warning.messageKey(rejected));
            String reason = (remaining > 0 ? withRemaining(primary, remaining) : primary).getString();
            int room = right - getX();
            // Reserve padding and a gap on each side of the warning. Prefer the reason to the count.
            int trailing = countWidth == 0 ? 0 : countWidth + 5;
            if (font.width(title) + 7 + font.width(reason) + 8 + trailing > room) {
                title = Component.translatable("securelogin.code_short").getString();
            }
            int maxReason = room - font.width(title) - 7 - 8;
            if (remaining > 0 && font.width(reason) > maxReason) {
                reason = primary.getString() + " +" + remaining;
                if (font.width(reason) > maxReason) {
                    // Preserve both numbers even with large fonts or four-digit positions.
                    reason = Component.translatable("securelogin.code_more_short",
                            Integer.toString(position), Integer.toString(remaining)).getString();
                }
            }
            if (font.width(reason) + trailing > maxReason) countWidth = 0;
            // Only show the key when it fits without displacing the reason or the counter.
            if (position > 0 && canConsumeInput()) {
                String key = SecurityCenterKey.warningKeyLabel();
                if (!key.isEmpty() && font.width(key + " · " + reason)
                        + (countWidth == 0 ? 0 : trailing) <= maxReason) {
                    reason = key + " · " + reason;
                }
            }
            if (maxReason > 0) drawWarning(g, AuthPanel.fit(font, reason, maxReason),
                    countWidth == 0 ? right : right - trailing, y);
        }
        int x = right - countWidth;
        int available = x - getX() - 7;
        if (available < font.width("…")) {
            super.renderLabel(g);
            return;
        }
        g.drawString(font, AuthPanel.fit(font, title, available), getX(), y, AuthPanel.TEXT, false);
        if (countWidth != 0) drawProgress(g, status, progress, warning != null, x, right, y);
    }

    private void drawWarning(GuiGraphics g, String text, int end, int y) {
        int start = end - font.width(text) - 8;
        if (!rejected && !text.isEmpty()) {
            warningLeft = start;
            warningRight = end;
        }
        AuthPanel.rounded(g, start, y - 1, end, y + 10, 0xff493629);
        g.drawString(font, text, start + 4, y, AuthPanel.AMBER, false);
    }

    private void drawProgress(GuiGraphics g, CodeLength status, String progress, boolean warned, int x, int right, int y) {
        boolean full = !warned && status.count() == status.target();
        int ink = status.tooLong() ? AuthPanel.ROSE : full ? AuthPanel.MINT : AuthPanel.LILAC;
        int background = status.tooLong() ? 0xff492936 : full ? 0xff203d38 : 0xff342e4b;
        AuthPanel.rounded(g, x, y - 1, right, y + 10, background);
        if (!warned && status.dual() && status.complete()) {
            // Six characters meet only the first target. Leave the recovery counter neutral.
            int split = progress.indexOf(' ');
            int next = g.drawString(font, progress.substring(0, split), x + 4, y, AuthPanel.MINT, false);
            g.drawString(font, progress.substring(split), next, y, ink, false);
        } else {
            g.drawString(font, progress, x + 4, y, ink, false);
        }
    }

    @Override public void renderWidget(GuiGraphics g, int mx, int my, float delta) {
        updateVisibility();
        super.renderWidget(g, mx, my, delta);
        boolean caps = capsWarning(), spaces = spaceWarning();
        PasswordLength status = lengthStatus();
        if (caps || spaces || status != null) drawIndicators(g, caps, spaces, status);
    }

    @Override protected void renderValue(GuiGraphics g, int mx, int my, float delta) {
        if (selectedWarning == null || !canConsumeInput() || reveal.shown() || codeFormatPosition() == 0
                || getCursorPosition() != selectedWarning.end()
                || getHighlighted().length() != selectedWarning.end() - selectedWarning.start()) {
            super.renderValue(g, mx, my, delta);
            return;
        }
        // Vanilla measures the original glyph for its highlight, which can be zero pixels wide.
        // Align the selection with the mask instead, scrolling long codes to the selected star.
        int cell = Math.max(1, font.width("*"));
        int index = formatWarning.first().position() - 1;
        int capacity = Math.max(1, getInnerWidth() / cell);
        int first = Math.max(0, Math.min(index - capacity / 2, codeLength.count() - capacity));
        int count = Math.min(capacity, codeLength.count() - first);
        int x = getX(), y = getY(), selectedX = x + (index - first) * cell;
        g.fill(selectedX, y - 2, selectedX + cell, y + 10, AuthPanel.AMBER);
        g.drawString(font, "*".repeat(index - first), x, y, AuthPanel.TEXT, false);
        g.drawString(font, "*", selectedX, y, AuthPanel.BG, false);
        g.drawString(font, "*".repeat(first + count - index - 1), selectedX + cell, y, AuthPanel.TEXT, false);
    }

    private void drawIndicators(GuiGraphics g, boolean caps, boolean spaces, PasswordLength status) {
        var mc = Minecraft.getInstance();
        if (mc.screen == null) return;
        int x = getX() + mc.font.width(getMessage()) + 7;
        int y = getY() - 11;
        int right = getX() + getWidth();
        if (status != null && visibility != null) right = visibility.getX() + visibility.getWidth();
        // The login form has a clickable "Forgot password" on this same line.
        for (var child : mc.screen.children()) {
            if (child instanceof Button button && button.visible && button.getX() >= getX()
                    && button.getY() < getY() && button.getY() + button.getHeight() > y) {
                right = Math.min(right, button.getX() - 4);
            }
        }
        if (status != null) {
            int reserve = (caps ? 17 : 0) + (spaces ? 17 : 0);
            right = drawLength(g, mc.font, status, x + reserve, right, y);
        }
        // Keep room for the Caps Lock glyph even if the translated labels do not both fit.
        if (spaces) {
            int available = right - x - (caps ? 17 : 0);
            if (available >= 13) {
                var label = Component.translatable("securelogin.password_spaces");
                if (mc.font.width(label) + 18 > available) {
                    label = Component.translatable("securelogin.password_spaces_short");
                }
                int width = mc.font.width(label) + 18;
                if (width > available) width = 13;
                AuthPanel.rounded(g, x, y - 1, x + width, y + 10, 0xff493629);
                g.fill(x + 2, y + 3, x + 3, y + 7, AuthPanel.AMBER);
                g.fill(x + 3, y + 6, x + 10, y + 7, AuthPanel.AMBER);
                g.fill(x + 10, y + 3, x + 11, y + 7, AuthPanel.AMBER);
                if (width > 13) g.drawString(mc.font, label, x + 14, y, AuthPanel.AMBER, false);
                x += width + 4;
            }
        }
        if (!caps || right - x < 13) return;
        var label = Component.translatable("securelogin.caps_lock");
        int w = mc.font.width(label);
        boolean fits = w + 18 <= right - x;
        AuthPanel.rounded(g, x, y - 1, x + (fits ? w + 18 : 13), y + 10, 0xff493629);
        int amber = AuthPanel.AMBER;
        for (int i = 0; i < 4; i++) g.fill(x + 6 - i, y + i, x + 7 + i, y + i + 1, amber);
        g.fill(x + 5, y + 4, x + 8, y + 6, amber);
        g.fill(x + 3, y + 7, x + 10, y + 8, amber);
        if (fits) g.drawString(mc.font, label, x + 14, y, amber, false);
    }

    /** Return the right edge still available to the warning labels. */
    private static int drawLength(GuiGraphics g, Font font, PasswordLength status, int left, int right, int y) {
        int count = status.count();
        Component label = switch (status.state()) {
            case TOO_SHORT -> Component.translatable("securelogin.length_short", count, PasswordLength.MIN - count);
            case IN_RANGE -> Component.translatable("securelogin.length_ok", count);
            case TOO_LONG -> Component.translatable("securelogin.length_long", count, count - PasswordLength.MAX);
            case INVALID -> Component.translatable("securelogin.length_invalid", count);
        };
        int available = right - left;
        if (font.width(label) + 8 > available) {
            label = Component.literal(switch (status.state()) {
                case TOO_SHORT -> count + " < " + PasswordLength.MIN;
                case IN_RANGE -> count + " / " + PasswordLength.MAX;
                case TOO_LONG -> count + " > " + PasswordLength.MAX;
                case INVALID -> "! " + count;
            });
        }
        int width = font.width(label) + 8;
        if (width > available) return right;
        boolean ok = status.state() == PasswordLength.State.IN_RANGE;
        boolean shortInput = status.state() == PasswordLength.State.TOO_SHORT;
        int ink = ok ? AuthPanel.MINT : shortInput ? AuthPanel.AMBER : AuthPanel.ROSE;
        int background = ok ? 0xff203d38 : shortInput ? 0xff493629 : 0xff492936;
        AuthPanel.rounded(g, right - width, y - 1, right, y + 10, background);
        g.drawString(font, label, right - width + 4, y, ink, false);
        return right - width - 4;
    }

    Button visibilityButton() {
        setWidth(getWidth() - 26);
        var show = Component.translatable("securelogin.show_input");
        visibility = Button.builder(show, button -> toggleVisibility())
                .bounds(getX() + getWidth() + 4, getY(), 22, getHeight())
                .build(builder -> new AuthPanel.Control(builder, null, AuthPanel.Style.NORMAL, true) {
                    @Override protected void content(GuiGraphics g, Font font, int ink, float hover) {
                        boolean revealed = reveal.shown();
                        (revealed ? AuthPanel.Icon.EYE_OFF : AuthPanel.Icon.EYE)
                                .draw(g, getX() + 5, getY() + 3, revealed ? AuthPanel.AMBER : ink);
                        if (revealed) {
                            int width = 16 * reveal.secondsLeft() / SecretReveal.DURATION_SECONDS;
                            g.fill(getX() + 3, getY() + 15, getX() + 3 + width, getY() + 16, AuthPanel.AMBER);
                        }
                    }
                });
        visibility.active = active;
        refreshButton();
        return visibility;
    }

    boolean rejectedInput() {
        return rejected;
    }

    static SecretEditBox firstRejected(EditBox... fields) {
        for (EditBox field : fields) {
            if (field instanceof SecretEditBox secret && secret.rejectedInput()) return secret;
        }
        return null;
    }

    static boolean handleEnter(Screen screen, Runnable submit, EditBox... fields) {
        // Let buttons, including the eye and the passwordless option, handle their own keys.
        if (!(screen.getFocused() instanceof SecretEditBox current)) return false;
        int focused = -1;
        boolean[] pending = new boolean[fields.length];
        for (int i = 0; i < fields.length; i++) {
            if (!(fields[i] instanceof SecretEditBox field) || !field.active || !field.visible
                    || !screen.children().contains(field)) return false;
            if (field == current) focused = i;
            pending[i] = field.rejectedInput() || field.getValue().isEmpty();
        }
        int next = PasswordFormEnter.target(focused, pending);
        if (next == PasswordFormEnter.IGNORE) return false;
        if (next == focused) return true;
        for (EditBox field : fields) ((SecretEditBox) field).conceal();
        if (next == PasswordFormEnter.SUBMIT) submit.run();
        else screen.setFocused(fields[next]);
        return true;
    }

    void takeValueFrom(SecretEditBox old) {
        // Rebuilding the screen is not a correction, even if the retained text was valid.
        transferring = old.transferring = true;
        try {
            setValue(old.getValue());
            rejected = old.rejected;
            rejectedLineBreak = old.rejectedLineBreak;
            formatWarning = old.formatWarning;
            old.setValue("");
        } finally {
            transferring = old.transferring = false;
        }
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (canConsumeInput() && !SharedConstants.isAllowedChatCharacter(character)) {
            rejectEdit(String.valueOf(character));
            return true;
        }
        return super.charTyped(character, modifiers);
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        var label = getMessage().copy();
        if (canConsumeInput() && codeFormatPosition() > 0) {
            label.append("\n").append(warningHint());
        }
        return label;
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (isFocused() && (Screen.isCopy(key) || Screen.isCut(key))) return true;
        return super.keyPressed(key, scanCode, modifiers);
    }
}
