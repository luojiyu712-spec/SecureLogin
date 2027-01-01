package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.controls.KeyBindsList;
import net.minecraft.client.gui.screens.controls.KeyBindsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.settings.KeyModifier;

import java.util.Arrays;
import java.util.Objects;
import java.util.StringJoiner;

/** Suggestions on the vanilla Key Binds screen. Manual key capture stays with the game. */
final class WarningKeySettings {
    private static final int LIST_TOP = 20;
    private static final int CAPTION_HEIGHT = 14;
    private static final WarningKeyUndo UNDO = new WarningKeyUndo();

    enum Status { UNBOUND, INVALID, BUSY, READY }

    static Status status(KeyMapping selector, KeyMapping[] mappings, KeyMapping screenshot, KeyMapping fullscreen) {
        return status(selector, WarningKeyCycle.find(selector, mappings, screenshot, fullscreen));
    }

    private static Status status(KeyMapping selector, WarningKeyCycle conflict) {
        if (selector.isUnbound()) return Status.UNBOUND;
        if (!CodeWarningShortcut.supported(WarningKeyConflict.plainKey(selector))) return Status.INVALID;
        return conflict == null ? Status.READY : Status.BUSY;
    }

    static void install(ScreenEvent.Init.Post event, KeyMapping selector) {
        if (!(event.getScreen() instanceof KeyBindsScreen screen) || screen.getClass() != KeyBindsScreen.class) return;
        for (var child : event.getListenersList()) {
            if (!(child instanceof KeyBindsList list) || list.getClass() != KeyBindsList.class) continue;
            // Leave replacement layouts alone. Init can also run again on resize.
            if (list.getTop() != LIST_TOP || list.getLeft() != 0 || list.getBottom() != screen.height - 32
                    || list.getWidth() != screen.width + 45 || screen.width < 320 || screen.height < 240) return;
            list.updateSize(list.getWidth(), list.getHeight(), LIST_TOP + CAPTION_HEIGHT, list.getBottom());
            var caption = new Caption(screen, selector, list);
            event.addListener(caption);
            event.addListener(caption.undo);
            event.addListener(caption.suggest);
            return;
        }
    }

    private static final class Caption extends StringWidget {
        private final KeyBindsScreen screen;
        private final KeyBindsList list;
        private final KeyMapping selector;
        private final Button undo;
        private final Button suggest;
        private WarningKeyHint undoHint;
        private WarningKeyHint suggestHint;
        private WarningKeyCycle displayed;
        private int selectedIndex = -1;
        private WarningKeyLocator marker;
        private boolean hideHint;

        Caption(KeyBindsScreen screen, KeyMapping selector, KeyBindsList list) {
            super(4, LIST_TOP, screen.width - 8, CAPTION_HEIGHT, Component.empty(), Minecraft.getInstance().font);
            this.screen = screen;
            this.selector = selector;
            this.list = list;
            undo = Button.builder(Component.translatable("securelogin.bind_undo"), button -> {
                if (Minecraft.getInstance().screen != screen || screen.selectedKey != null) return;
                var change = UNDO.current(selector);
                if (change != null) new Review(screen, list.getScrollAmount(), change, true).open();
            }).bounds(4, 1, 96, 18).build();
            suggest = Button.builder(Component.translatable("securelogin.bind_suggest"), button -> {
                var client = Minecraft.getInstance();
                if (client.screen != screen || screen.selectedKey != null) return;
                var options = client.options;
                var proposal = WarningKeyRecommendation.propose(selector, options.keyMappings,
                        options.keyScreenshot, options.keyFullscreen);
                if (proposal != null) new Review(screen, list.getScrollAmount(), proposal, false).open();
            }).bounds(screen.width - 100, 1, 96, 18).build();
            updateButtons();
            active = false;
        }

        private void updateButtons() {
            undo.visible = suggest.visible = screen.selectedKey == null;
            undo.active = UNDO.current(selector) != null && undo.visible;
        }

        private static boolean needsHint(Button button, int x, int y) {
            // This caption renders before the buttons. isMouseOver also excludes disabled buttons.
            if (!button.visible) return false;
            if (button.isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard()) return true;
            return x >= button.getX() && x < button.getX() + button.getWidth()
                    && y >= button.getY() && y < button.getY() + button.getHeight();
        }

        private static WarningKeyHint updateHint(Button button, WarningKeyHint previous, WarningKeyHint next) {
            if (Objects.equals(previous, next)) return previous;
            button.setTooltip(next == null ? null : Tooltip.create(next.message()));
            return next;
        }

        @Override public boolean mouseClicked(double x, double y, int button) {
            if (x < getX() || x >= getX() + getWidth() || y < getY() || y >= getY() + getHeight()
                    || displayed == null || Minecraft.getInstance().screen != screen || !screen.children().contains(list)) {
                return false;
            }
            var options = Minecraft.getInstance().options;
            var live = WarningKeyCycle.find(selector, options.keyMappings, options.keyScreenshot, options.keyFullscreen);
            if (live == null) return false;
            var expected = displayed.at(displayed.nextIndex(selectedIndex));
            int next = live.nextIndex(live.retainedIndex(displayed, selectedIndex));
            var target = live.at(next);
            if (!WarningKeyLocator.canLocate(expected, target, button, screen.selectedKey != null)) return false;
            var located = WarningKeyLocator.locate(list, target);
            if (located == null) return false;
            displayed = live;
            selectedIndex = next;
            marker = located;
            // A tooltip below the caption would cover a matching action near the top of the list.
            hideHint = true;
            setTooltip(null);
            return true;
        }

        private void updateCycle(WarningKeyCycle cycle) {
            if (cycle == null ? displayed == null : cycle.sameOrder(displayed)) return;
            displayed = cycle;
            selectedIndex = -1;
            marker = null;
            setTooltip(null);
        }

        private void updateCaptionHint(WarningKeyConflict current) {
            if (current == null || !isHovered() || hideHint) {
                if (getTooltip() != null) setTooltip(null);
                return;
            }
            if (getTooltip() != null) return;
            var detail = WarningKeySource.details(current).copy();
            var next = displayed.at(displayed.nextIndex(selectedIndex)).first();
            if (WarningKeyLocator.findRow(list, next) >= 0) {
                detail.append("\n").append(displayed.size() == 1
                        ? Component.translatable("securelogin.locate_conflict")
                        : selectedIndex < 0
                                ? Component.translatable("securelogin.locate_cycle", displayed.size())
                                : Component.translatable("securelogin.locate_next", Component.translatable(next.getName())));
            }
            setTooltip(Tooltip.create(detail));
        }

        @Override public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            var options = Minecraft.getInstance().options;
            var cycle = WarningKeyCycle.find(selector, options.keyMappings, options.keyScreenshot, options.keyFullscreen);
            var state = status(selector, cycle);
            var choices = WarningKeyConflict.choices(selector, options.keyMappings, options.keyScreenshot, options.keyFullscreen);
            updateButtons();
            suggest.active = !choices.isEmpty() && suggest.visible;
            updateCycle(screen.selectedKey == null ? cycle : null);
            boolean cycling = selectedIndex >= 0 && displayed.size() > 1;
            var conflict = cycle == null ? null : cycle.at(0);
            var target = displayed == null ? null : cycling ? displayed.at(selectedIndex) : conflict;
            if (marker != null && !marker.draw(graphics, list, screen.width, target, screen.selectedKey != null)) {
                marker = null;
            }
            if (marker == null || !isHovered()) hideHint = false;
            updateCaptionHint(target);
            suggestHint = updateHint(suggest, suggestHint,
                    needsHint(suggest, mouseX, mouseY) ? WarningKeyHint.suggestion(choices, conflict) : null);
            undoHint = updateHint(undo, undoHint, needsHint(undo, mouseX, mouseY)
                    ? WarningKeyHint.undo(UNDO, selector, options.keyMappings, options.keyScreenshot, options.keyFullscreen)
                    : null);
            var current = screen.selectedKey == selector
                    ? Component.translatable("securelogin.bind_wait").withStyle(ChatFormatting.YELLOW)
                    : switch (state) {
                        case UNBOUND -> Component.translatable("securelogin.bind_unbound");
                        case INVALID -> Component.translatable("securelogin.bind_invalid").withStyle(ChatFormatting.GOLD);
                        case BUSY -> (cycling
                                ? Component.translatable("securelogin.bind_cycle", selector.getKey().getDisplayName(),
                                        selectedIndex + 1, displayed.size())
                                : Component.translatable("securelogin.bind_busy", selector.getKey().getDisplayName()))
                                .withStyle(ChatFormatting.GOLD);
                        case READY -> selector.getKey().getDisplayName();
                    };
            var keys = new StringJoiner("  ");
            for (int key : choices) keys.add(InputConstants.Type.KEYSYM.getOrCreate(key).getDisplayName().getString());
            var suggestion = choices.isEmpty()
                    ? Component.translatable("securelogin.bind_none").withStyle(ChatFormatting.GOLD)
                    : Component.translatable("securelogin.bind_choices", keys.toString()).withStyle(ChatFormatting.AQUA);
            Component line = Component.translatable("securelogin.bind_caption", current, suggestion);
            if (getFont().width(line) > getWidth()) {
                line = Component.translatable("securelogin.bind_compact", current, suggestion);
            }
            if (cycling && getFont().width(line) > getWidth()) {
                line = Component.translatable("securelogin.bind_cycle_compact", current, suggestion);
                if (getFont().width(line) > getWidth()) line = current;
            }
            setMessage(line);
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
        }
    }

    private static final class Review {
        private final KeyBindsScreen settings;
        private final double scroll;
        private final WarningKeyRecommendation proposal;
        private final boolean undo;
        private final ConfirmScreen dialog;

        Review(KeyBindsScreen settings, double scroll, WarningKeyRecommendation proposal, boolean undo) {
            this.settings = settings;
            this.scroll = scroll;
            this.proposal = proposal;
            this.undo = undo;
            var target = undo ? originalName() : InputConstants.Type.KEYSYM.getOrCreate(proposal.key()).getDisplayName();
            var message = Component.translatable(undo ? "securelogin.undo_review" : "securelogin.bind_review",
                    proposal.binding().getTranslatedKeyMessage(), target);
            if (undo && proposal.unsupportedOriginal()) {
                message.append("\n").append(Component.translatable("securelogin.undo_unsupported"));
            }
            dialog = new ConfirmScreen(this::finish, title(), message,
                    Component.translatable(undo ? "securelogin.undo_apply" : "securelogin.bind_apply", target),
                    CommonComponents.GUI_CANCEL);
        }

        private Component title() {
            return Component.translatable(undo ? "securelogin.undo_title" : "securelogin.bind_title");
        }

        private Component originalName() {
            return WarningKeyHint.displayName(proposal.original(), proposal.modifier());
        }

        private void alert(Component message) {
            Minecraft.getInstance().setScreen(new AlertScreen(this::restore, title(), message, CommonComponents.GUI_BACK, true));
        }

        private boolean checkRestore() {
            var options = Minecraft.getInstance().options;
            if (UNDO.current(proposal.binding()) != proposal) {
                alert(Component.translatable("securelogin.undo_changed"));
                return false;
            }
            var conflict = proposal.conflict(options.keyMappings, options.keyScreenshot, options.keyFullscreen);
            if (conflict != null) {
                alert(Component.translatable("securelogin.undo_busy", originalName())
                        .append("\n").append(WarningKeySource.details(conflict)));
                return false;
            }
            return true;
        }

        void open() {
            if (undo && !checkRestore()) return;
            Minecraft.getInstance().setScreen(dialog);
        }

        private KeyBindsList restore() {
            var client = Minecraft.getInstance();
            client.setScreen(settings);
            if (client.screen != settings) return null;
            // Returning from a sub-screen rebuilds the controls, including the scrollable list.
            for (var child : settings.children()) {
                if (child instanceof KeyBindsList list) {
                    list.setScrollAmount(scroll);
                    return list;
                }
            }
            return null;
        }

        private void finish(boolean accepted) {
            var client = Minecraft.getInstance();
            if (client.screen != dialog) return;
            var list = restore();
            if (!accepted || list == null) return;
            // Evaluate mod-defined contexts on the settings screen, never in the dialog.
            var options = client.options;
            var selector = proposal.binding();
            if (settings.selectedKey != null || Arrays.stream(options.keyMappings).noneMatch(key -> key == selector)) {
                UNDO.clear();
                alert(Component.translatable(undo ? "securelogin.undo_changed" : "securelogin.bind_changed"));
                return;
            }
            if (undo) {
                if (!checkRestore()) return;
            } else if (!proposal.stillValid(selector, options.keyMappings, options.keyScreenshot, options.keyFullscreen)) {
                alert(Component.translatable("securelogin.bind_changed"));
                return;
            }
            var key = undo ? proposal.original() : InputConstants.Type.KEYSYM.getOrCreate(proposal.key());
            selector.setKeyModifierAndCode(undo ? proposal.modifier() : KeyModifier.NONE, key);
            options.setKey(selector, key);
            list.resetMappingAndUpdateButtons();
            if (undo) UNDO.clear();
            else UNDO.remember(proposal);
        }
    }

    private WarningKeySettings() {}
}
