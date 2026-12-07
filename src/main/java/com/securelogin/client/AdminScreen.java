package com.securelogin.client;

import com.securelogin.network.AdminPanel;
import com.securelogin.network.AdminPanel.*;
import com.securelogin.network.CenterProtocol;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

public final class AdminScreen extends Screen {
    private final AuthPanel panel = new AuthPanel();
    private final Connection connection;
    private final View view;
    private final PlayerAvatar selectedAvatar;
    private final long opened = System.nanoTime();
    private AuthEditBox search;
    private String draft;
    private int device = -1;
    private Action confirm;
    private boolean waiting;
    private int x, y, w, contentBottom;

    private static Component label(String key, Object... args) {
        return Component.translatable("securelogin.admin."+key,args);
    }
    private static Component status(String value) {
        return switch (value) {
            case "ACTIVE", "LOCKED", "PENDING_DEVICE_ENROLLMENT" -> label(value);
            default -> Component.translatable("securelogin.center."+value);
        };
    }
    private AdminScreen(Connection c, View view) {
        super(label("title"));
        connection=c;
        this.view=view;
        selectedAvatar=view.query().directory() ? null : new PlayerAvatar(view.query().account());
        draft=view.query().filter();
    }

    public static void receive(Connection c, View view) {
        var mc = Minecraft.getInstance();
        if (mc.getConnection()==null || mc.getConnection().getConnection()!=c || !c.isConnected()) return;
        if (view.replyTo().equals(AdminPanel.OPEN) || mc.screen instanceof AdminScreen s && s.waiting
                && s.connection==c && s.view.nonce().equals(view.replyTo())) mc.setScreen(new AdminScreen(c,view));
    }

    private Button button(Component name,int left,int top,int width,boolean primary,Runnable run) {
        return addRenderableWidget(Button.builder(name,b -> run.run()).bounds(left,top,width,18)
                .build(primary ? AuthPanel.Control::primary : AuthPanel.Control::new));
    }

    private void send(Action action,int index) {
        if (waiting) return;
        waiting=true;
        CenterProtocol.adminRequest(connection,new Request(view.nonce(),action,index,action==Action.SEARCH ? draft : ""));
        rebuildWidgets();
    }

    private void confirmation(Action action) { confirm=action; rebuildWidgets(); }

    @Override protected void init() {
        w=Math.min(340,width-20);
        x=(width-w)/2;
        boolean paginated = view.query().page()>0 || view.page().more();
        int footer = 54 + 21*Math.max(1, view.page().rows().size()) + 7;
        int back = paginated ? footer+23 : footer;
        boolean listing = confirm==null && device<0;
        contentBottom = listing ? back + (view.notice().isEmpty() ? 18 : 34) : 183;
        y=Math.max(9,(height-contentBottom)/2);
        search=null;
        if (waiting || ended()) {
            button(Component.translatable("securelogin.center.close"),x,y+contentBottom-18,w,false,this::onClose);
            return;
        }
        if (confirm!=null) {
            button(label(confirm.name()),x,y+143,w,true,() -> send(confirm,device));
            button(CommonComponents.GUI_CANCEL,x,y+165,w,false,() -> confirmation(null));
            return;
        }
        if (device>=0) {
            String state=view.page().rows().get(device).status();
            button(label("REVOKE"),x,y+112,w,false,() -> confirmation(Action.REVOKE))
                    .active=state.equals("PENDING") || state.equals("TRUSTED");
            button(label("BLOCK"),x,y+134,w,false,() -> confirmation(Action.BLOCK)).active=!state.equals("BLOCKED");
            button(CommonComponents.GUI_BACK,x,y+165,w,false,() -> { device=-1; rebuildWidgets(); });
            return;
        }
        boolean directory=view.query().directory();
        if (directory) {
            search=addRenderableWidget(new AuthEditBox(font,x,y+20,w-63,label("search"),"admin_search"));
            search.setMaxLength(16);
            search.setFilter(s -> s.matches("[a-zA-Z0-9_]{0,16}"));
            search.setValue(draft);
            search.setResponder(s -> draft=s);
            button(label("search"),x+w-59,y+20,59,true,() -> send(Action.SEARCH,-1));
            setInitialFocus(search);
        } else {
            Action action=view.page().status().equals("LOCKED") ? Action.UNLOCK : Action.LOCK;
            int actionWidth=Math.max(72,font.width(label(action.name()))+12);
            button(label(action.name()),x+w-actionWidth,y+18,actionWidth,false,() -> confirmation(action));
        }
        int top=y+54;
        for (int i=0; i<view.page().rows().size(); i++) {
            int index=i;
            var row=view.page().rows().get(i);
            var state=status(row.status());
            if (directory) {
                var avatar = new PlayerAvatar(row.name());
                addRenderableWidget(Button.builder(Component.literal(row.name()+"   ").append(state),
                        b -> send(Action.SELECT,index)).bounds(x,top,w,20).build(builder -> new AuthPanel.Control(builder) {
                    @Override protected void drawLabel(GuiGraphics g, Font font, int color) {
                        avatar.draw(g, getX()+5, getY()+2, 16);
                        int statusX = getX()+getWidth()-8-font.width(state);
                        g.drawString(font, row.name(), getX()+28, getY()+6, color, false);
                        int ink = switch (row.status()) {
                            case "ACTIVE" -> AuthPanel.SUCCESS;
                            case "LOCKED" -> AuthPanel.ERROR;
                            default -> AuthPanel.WARNING;
                        };
                        g.drawString(font, state, statusX, getY()+6, ink, false);
                    }
                }));
            } else {
                String name=row.name()+" · "+row.id().toString().substring(0,8);
                button(Component.literal(name+"   ").append(state),x,top,w,false,() -> { device=index; rebuildWidgets(); });
            }
            top+=21;
        }
        if (paginated) {
            int half=(w-4)/2;
            button(Component.translatable("securelogin.center.prev"),x,y+footer,half,false,() -> send(Action.PREV,-1)).active=view.query().page()>0;
            button(Component.translatable("securelogin.center.next"),x+half+4,y+footer,w-half-4,false,() -> send(Action.NEXT,-1)).active=view.page().more();
        }
        button(directory ? Component.translatable("securelogin.center.close") : CommonComponents.GUI_BACK,x,y+back,w,false,() -> {
            if (directory) onClose(); else send(Action.BACK,-1);
        });
    }

    @Override public boolean keyPressed(int key,int scan,int mods) {
        if ((key==257 || key==335) && search!=null && search.isFocused()) { send(Action.SEARCH,-1); return true; }
        return super.keyPressed(key,scan,mods);
    }
    @Override public void tick() {
        if (search!=null) search.tick();
        if (minecraft.getConnection()==null || minecraft.getConnection().getConnection()!=connection ||
                System.nanoTime()-opened>=TimeUnit.MINUTES.toNanos(2)) onClose();
    }
    @Override public boolean isPauseScreen() { return false; }
    private boolean ended() {
        return view.notice().equals("unavailable") || view.notice().equals("session_ended");
    }

    @Override public void render(GuiGraphics g,int mx,int my,float delta) {
        renderBackground(g);
        panel.draw(g,width,height,y,y+contentBottom,w);
        AuthPanel.title(g,font,title,width/2,y,AuthPanel.TEXT);
        var q=view.query();
        if (waiting || ended()) {
            g.drawWordWrap(font,label(waiting ? "loading" : view.notice()),x,y+42,w,AuthPanel.SECONDARY);
        } else if (confirm!=null || device>=0) {
            selectedAvatar.draw(g,x+3,y+18,16);
            g.drawString(font,label("account",q.account()),x+26,y+23,AuthPanel.TEXT,false);
            if (device>=0) {
                var row=view.page().rows().get(device);
                g.drawString(font,font.plainSubstrByWidth(row.name()+" · "+status(row.status()).getString(),w),x,y+42,AuthPanel.TEXT,false);
                g.drawString(font,row.id().toString(),x,y+56,AuthPanel.SECONDARY,false);
            }
            if (confirm!=null) g.drawWordWrap(font,label("confirm_"+confirm.name()),x,y+79,w,AuthPanel.WARNING);
        } else {
            if (!q.directory()) {
                selectedAvatar.draw(g,x+3,y+18,16);
                g.drawString(font,label("account",q.account()),x+26,y+22,AuthPanel.TEXT,false);
                var summary=label("summary",status(view.page().status()),view.page().trusted(),
                        Component.translatable("securelogin.center."+(view.page().totp()?"on":"off")));
                g.drawString(font,summary,x,y+40,AuthPanel.SECONDARY,false);
            } else {
                g.drawString(font,label("accounts"),x,y+42,AuthPanel.SECONDARY,false);
            }
            if (view.page().rows().isEmpty()) g.drawCenteredString(font,label(q.directory()?"empty_accounts":"empty_devices"),width/2,y+59,AuthPanel.SECONDARY);
            if (!view.notice().isEmpty()) g.drawCenteredString(font,label(view.notice()),width/2,y+contentBottom-10,
                    view.notice().equals("saved") ? AuthPanel.SUCCESS : AuthPanel.WARNING);
        }
        super.render(g,mx,my,delta);
    }
}
