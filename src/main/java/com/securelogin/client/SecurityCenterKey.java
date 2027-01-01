package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.securelogin.network.CenterProtocol;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

import java.util.StringJoiner;

@Mod.EventBusSubscriber(modid="securelogin", value=Dist.CLIENT, bus=Mod.EventBusSubscriber.Bus.MOD)
public final class SecurityCenterKey {
    private static final KeyMapping OPEN = new KeyMapping("key.securelogin.security_center",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "key.categories.securelogin");
    private static final KeyMapping SELECT_WARNING = new KeyMapping("key.securelogin.select_warning",
            KeyConflictContext.GUI, InputConstants.Type.KEYSYM, CodeWarningShortcut.DEFAULT_KEY,
            "key.categories.securelogin");

    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(OPEN);
        event.register(SELECT_WARNING);
    }

    private static boolean supportedBinding() {
        return CodeWarningShortcut.supported(WarningKeyConflict.plainKey(SELECT_WARNING));
    }

    // Read the live mapping for both rendering and dispatch, including after reset or unbind.
    private static InputConstants.Key warningKey() {
        if (!supportedBinding()) return null;
        var key = SELECT_WARNING.getKey();
        var options = Minecraft.getInstance().options;
        // Minecraft handles these two shortcuts before the current screen receives the event.
        if (WarningKeyConflict.plainKey(options.keyScreenshot) == key.getValue()
                || WarningKeyConflict.plainKey(options.keyFullscreen) == key.getValue()) return null;
        return key;
    }

    private static WarningKeyConflict otherBinding() {
        return WarningKeyConflict.find(SELECT_WARNING, Minecraft.getInstance().options.keyMappings);
    }

    static boolean selectsWarning(int key, int modifiers) {
        var bound = warningKey();
        return bound != null && CodeWarningShortcut.matches(bound.getValue(), key, modifiers)
                && otherBinding() == null;
    }

    static String warningKeyLabel() {
        var bound = warningKey();
        if (bound == null) return "";
        return otherBinding() == null ? bound.getDisplayName().getString()
                : Component.translatable("securelogin.code_select_busy").getString();
    }

    private static Component suggestedKeys() {
        var options = Minecraft.getInstance().options;
        var keys = WarningKeyConflict.alternatives(SELECT_WARNING, options.keyMappings,
                options.keyScreenshot, options.keyFullscreen);
        if (keys.isEmpty()) return Component.translatable("securelogin.code_select_none");
        var names = new StringJoiner(" / ");
        for (int code : keys) {
            names.add(InputConstants.Type.KEYSYM.getOrCreate(code).getDisplayName().getString());
        }
        return Component.translatable("securelogin.code_select_available", names.toString());
    }

    static Component warningAction() {
        if (SELECT_WARNING.isUnbound()) return Component.translatable("securelogin.code_select_click");
        if (!supportedBinding()) return Component.translatable("securelogin.code_select_invalid");
        var options = Minecraft.getInstance().options;
        var bound = SELECT_WARNING.getKey();
        var occupied = WarningKeyConflict.find(SELECT_WARNING, bound, SELECT_WARNING.getKeyModifier(),
                options.keyMappings, options.keyScreenshot, options.keyFullscreen);
        var key = bound.getDisplayName();
        if (occupied == null) return Component.translatable("securelogin.code_select_hint", key);
        if (occupied.first() == options.keyScreenshot || occupied.first() == options.keyFullscreen) {
            return Component.translatable("securelogin.code_select_conflict")
                    .append("\n").append(WarningKeySource.details(occupied))
                    .append("\n").append(suggestedKeys());
        }
        var action = Component.translatable(occupied.first().getName());
        var detail = occupied.others() == 0
                ? Component.translatable("securelogin.code_select_taken", key, action)
                : Component.translatable("securelogin.code_select_taken_more", key, action, occupied.others());
        return detail.append("\n").append(WarningKeySource.source(occupied.first()))
                .append("\n").append(suggestedKeys())
                .append("\n").append(Component.translatable("securelogin.code_select_settings"));
    }

    @Mod.EventBusSubscriber(modid="securelogin", value=Dist.CLIENT)
    public static final class Input {
        @SubscribeEvent(priority = EventPriority.LOWEST)
        public static void controls(ScreenEvent.Init.Post event) {
            WarningKeySettings.install(event, SELECT_WARNING);
        }

        @SubscribeEvent
        public static void joined(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn event) {
            DeviceSession.joined(event.getConnection());
        }

        @SubscribeEvent
        public static void tick(TickEvent.ClientTickEvent event) {
            if (event.phase!=TickEvent.Phase.END) return;
            RecoveryCodeCopy.tick();
            boolean clicked=false;
            while (OPEN.consumeClick()) clicked=true;
            if (!clicked) return;
            var mc=Minecraft.getInstance();
            if (mc.screen==null && mc.player!=null && mc.getConnection()!=null)
                CenterProtocol.open(mc.getConnection().getConnection());
        }

        @SubscribeEvent
        public static void closing(GameShuttingDownEvent event) {
            RecoveryCodeCopy.shutdown();
        }
        private Input() {}
    }
    private SecurityCenterKey() {}
}
