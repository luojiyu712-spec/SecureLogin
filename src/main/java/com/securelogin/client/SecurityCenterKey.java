package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.securelogin.network.CenterProtocol;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

@Mod.EventBusSubscriber(modid="securelogin", value=Dist.CLIENT, bus=Mod.EventBusSubscriber.Bus.MOD)
public final class SecurityCenterKey {
    private static final KeyMapping OPEN = new KeyMapping("key.securelogin.security_center",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "key.categories.securelogin");

    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) { event.register(OPEN); }

    @Mod.EventBusSubscriber(modid="securelogin", value=Dist.CLIENT)
    public static final class Input {
        @SubscribeEvent
        public static void tick(TickEvent.ClientTickEvent event) {
            if (event.phase!=TickEvent.Phase.END) return;
            boolean clicked=false;
            while (OPEN.consumeClick()) clicked=true;
            if (!clicked) return;
            var mc=Minecraft.getInstance();
            if (mc.screen==null && mc.player!=null && mc.getConnection()!=null)
                CenterProtocol.open(mc.getConnection().getConnection());
        }
        private Input() {}
    }
    private SecurityCenterKey() {}
}
