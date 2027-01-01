package com.securelogin.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import static com.securelogin.client.AuthPanel.*;

/** A local decision only. No credential is carried over and server authorization still applies. */
final class DeviceRecoveryScreen extends DeviceScreen {
    private final LoginScreen form;
    private final DeviceKeyStore.ChoiceRequired observed;

    DeviceRecoveryScreen(LoginScreen form, DeviceKeyStore.ChoiceRequired observed) {
        super(titleKey(observed), form.parent, form.connection, form.challenge);
        this.form = form;
        this.observed = observed;
    }

    private static String titleKey(DeviceKeyStore.ChoiceRequired observed) {
        if (observed instanceof DeviceKeyStore.PendingChoice) return "securelogin.key_pending";
        if (observed instanceof DeviceKeyStore.Damaged) return "securelogin.key_damaged";
        return observed.hasBackup() ? "securelogin.key_restore" : "securelogin.key_recovery";
    }

    @Override protected void init() {
        layout(title, 336, 211);
        boolean pending = observed instanceof DeviceKeyStore.PendingChoice;
        if (observed instanceof DeviceKeyStore.PendingChoice choice
                && choice.previous instanceof DeviceKeyStore.Damaged && !choice.hasBackup()) {
            actions(Component.translatable("securelogin.key_resume"), Icon.KEY, () -> choose(DeviceKeyStore.Source.PENDING));
            return;
        }
        if (pending || observed.hasBackup()) {
            int half = (inner - 6) / 2;
            button(Component.translatable(pending ? "securelogin.key_resume" : "securelogin.key_use_backup"),
                    Icon.KEY, Style.PRIMARY, left, bottom - 46, half,
                    () -> choose(pending ? DeviceKeyStore.Source.PENDING : DeviceKeyStore.Source.BACKUP));
            String second = !pending ? "securelogin.key_reenroll"
                    : observed.hasBackup() ? "securelogin.key_use_backup" : "securelogin.key_original";
            button(Component.translatable(second),
                    pending ? Icon.BACK : Icon.DEVICE, Style.NORMAL, left + half + 6, bottom - 46, inner - half - 6,
                    () -> choose(!pending ? DeviceKeyStore.Source.RECOVER
                            : observed.hasBackup() ? DeviceKeyStore.Source.BACKUP : DeviceKeyStore.Source.ORIGINAL));
            button(CommonComponents.GUI_CANCEL, null, Style.GHOST,
                    left, bottom - 20, inner, this::onClose);
        } else {
            String key = observed instanceof DeviceKeyStore.Damaged ? "securelogin.key_reenroll" : "securelogin.key_recover";
            actions(Component.translatable(key), Icon.DEVICE, () -> choose(DeviceKeyStore.Source.RECOVER));
        }
    }

    private void choose(DeviceKeyStore.Source choice) {
        if (!canSubmit()) return;
        form.keyChoice = choice;
        form.observed = observed;
        show(form);
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        String hint, help;
        if (observed instanceof DeviceKeyStore.PendingChoice choice) {
            boolean resume = choice.previous instanceof DeviceKeyStore.Damaged || choice.hasBackup();
            hint = resume ? "securelogin.key_pending_recovery" : "securelogin.key_pending_hint";
            help = !resume ? "securelogin.key_pending_help" : choice.hasBackup()
                    ? "securelogin.key_pending_backup" : "securelogin.key_pending_damaged";
        } else if (observed.hasBackup()) {
            hint = observed instanceof DeviceKeyStore.Damaged ? "securelogin.key_backup_hint" : "securelogin.key_locked_backup_hint";
            help = "securelogin.key_backup_help";
        } else if (observed instanceof DeviceKeyStore.Damaged) {
            hint = "securelogin.key_damaged_hint";
            help = "securelogin.key_damaged_help";
        } else {
            hint = "securelogin.key_locked_hint";
            help = "securelogin.key_recovery_help";
        }
        paragraph(g, Component.translatable(hint), top + 4, AMBER);
        paragraph(g, Component.translatable(help), top + 49, TEXT);
    }
}
