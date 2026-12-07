package com.securelogin.client;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.*;
final class WaitingScreen extends DeviceScreen {
    final boolean replacement;
    WaitingScreen(DeviceScreen previous,boolean replacement) {
        super(replacement?"securelogin.replace_session":"securelogin.device_request",previous.parent,previous.connection,previous.challenge);
        this.replacement=replacement;
    }
    @Override protected void init() {
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL,b -> onClose()).bounds(width/2-80,height/2+20,160,20).build(AuthPanel.Control::new));
    }
    @Override public void render(GuiGraphics g,int x,int y,float delta) {
        renderBackground(g);
        panel.draw(g, width, height, height/2-42, height/2+40, 275);
        AuthPanel.title(g, font, title,width/2,height/2-40,AuthPanel.TEXT);
        g.drawCenteredString(font,Component.translatable("securelogin.pair",challenge.pairing(replacement)),width/2,height/2-14,AuthPanel.WARNING);
        super.render(g,x,y,delta);
    }
}
