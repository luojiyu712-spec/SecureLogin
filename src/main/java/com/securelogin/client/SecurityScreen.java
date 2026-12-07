package com.securelogin.client;

import com.securelogin.network.Center.*;
import com.securelogin.network.CenterProtocol;
import com.securelogin.internal.qrcodegen.QrCode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;

public final class SecurityScreen extends Screen {
    private final AuthPanel panel = new AuthPanel();
    private final Connection connection;
    private final View view;
    private final PlayerAvatar avatar;
    private Action form;
    private UUID target;
    private String selection="";
    private String deleteHint;
    private EditBox password, value, confirmation;
    private Component error;
    private QrCode qr;
    private boolean sent;
    private final long opened = System.nanoTime();
    @Override public void tick() {
        if (password != null) password.tick();
        if (value != null) value.tick();
        if (confirmation != null) confirmation.tick();
        if (System.nanoTime()-opened >= java.util.concurrent.TimeUnit.MINUTES.toNanos(2)) onClose();
    }
    private int x,y,w,panelHeight;
    private final List<Runnable> clear = new ArrayList<>();
    private final List<Component> lines = new ArrayList<>();
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static Component label(String key,Object... args) { return Component.translatable("securelogin.center."+key,args); }
    private SecurityScreen(Connection c,View v) {
        super(label("title")); connection=c; view=v; target=v.device();
        avatar = new PlayerAvatar(v.account());
        if (v.action()==Action.BEGIN_TOTP && v.rows().size()==1 && v.rows().get(0).matches("[A-Z2-7]{32}") && v.account().matches("[A-Za-z0-9_]{1,16}")) {
            String uri="otpauth://totp/SecureLogin:"+v.account()+"?secret="+v.rows().get(0)+"&issuer=SecureLogin&algorithm=SHA1&digits=6&period=30";
            qr=QrCode.encodeText(uri,QrCode.Ecc.MEDIUM);
        }
    }
    public static void open(Connection c,View v) {
        var mc=Minecraft.getInstance();
        if (mc.getConnection()!=null && mc.getConnection().getConnection()==c && c.isConnected()) mc.setScreen(new SecurityScreen(c,v));
    }
    private void button(Component caption,int left,int top,int width,Runnable run) {
        addRenderableWidget(Button.builder(caption,b -> run.run()).bounds(left,top,width,18).build(AuthPanel.Control::new));
    }
    private void row(String key,int offset,Runnable run) { button(label(key),x,y+offset,w,run); }
    private void primaryRow(String key, int offset, Runnable run) {
        addRenderableWidget(Button.builder(label(key), b -> run.run()).bounds(x, y + offset, w, 18).build(AuthPanel.Control::primary));
    }
    private EditBox box(String key,int offset,boolean masked) {
        var name=label(key);
        var b=masked ? new SecretEditBox(font,x,y+offset,w,name,key,k -> error=Component.translatable(k))
                : new AuthEditBox(font,x,y+offset,w,name,key);
        if (b instanceof SecretEditBox secret) addRenderableWidget(secret.visibilityButton());
        else b.setMaxLength(33);
        clear.add(() -> b.setValue(""));
        return addRenderableWidget(b);
    }
    private void edit(Action a) {
        form=a; wipe(); rebuildWidgets();
    }
    private void request(Action a,int page) {
        if (sent || minecraft.getConnection()==null || minecraft.getConnection().getConnection()!=connection) return;
        String pw=password==null ? "" : password.getValue();
        String val=value==null ? "" : value.getValue();
        if ((password instanceof SecretEditBox p && p.rejectedInput()) || (value instanceof SecretEditBox v && v.rejectedInput())
                || (confirmation instanceof SecretEditBox v && v.rejectedInput()) || pw.length()>256 || val.length()>256) {
            error=Component.translatable("securelogin.input_rejected"); return;
        }
        if (a.needsPassword() && CredentialInput.error(pw,"","",true,false)!=null) {
            error=Component.translatable("securelogin.password_length"); return;
        }
        if (a==Action.PASSWORD) {
            String invalid=CredentialInput.error(val,confirmation.getValue(),"",false,false);
            if (invalid!=null) { error=Component.translatable(invalid); return; }
        }
        if (a==Action.CONFIRM_TOTP && !val.matches("[0-9]{6}")) { error=label("six"); return; }
        sent=true;
        CenterProtocol.request(connection,new Request(view.nonce(),a,page,target,pw,val));
        wipe();
        clearWidgets();
        lines.clear();
    }
    private void wipe() {
        clear.forEach(Runnable::run); clear.clear(); password=null; value=null; confirmation=null; error=null;
    }
    @Override public void removed() { wipe(); }
    @Override protected void init() {
        wipe(); lines.clear();
        w=Math.min(330,width-16);
        x=(width-w)/2;
        boolean listing = form==null && (view.action()==Action.DEVICES || view.action()==Action.HISTORY || view.action()==Action.ALERTS);
        int pageButtons = 51+21*Math.max(1,view.rows().size());
        int backButton = pageButtons+(view.page()>0 || view.more() ? 24 : 0);
        panelHeight = listing ? backButton + ("saved".equals(view.notice()) ? 36 : 26) : 216;
        y=Math.max(2,(height-panelHeight)/2);
        if (sent) return;
        if ("denied".equals(view.notice())) {
            lines.add(label("denied")); row("close",74,this::onClose); return;
        }
        if (form!=null) {
            lines.add(label(form.name()));
            if (form == Action.DELETE_DEVICE) {
                lines.add(Component.literal(selection));
                password = box("current_password", 72, true);
                setInitialFocus(password);
                primaryRow("DELETE_DEVICE", 160, () -> request(form, view.page()));
                row("back", 182, () -> edit(null));
                return;
            }
            if (form==Action.RENAME || form==Action.REVOKE || form==Action.UNBLOCK || form==Action.ALLOW_PASSWORDLESS || form==Action.REQUIRE_PASSWORD) lines.add(Component.literal(selection));
            if (form==Action.UNBLOCK) lines.add(label("unblock_hint"));
            if (form==Action.ALLOW_PASSWORDLESS) lines.add(label("passwordless_hint"));
            password=box("current_password",67,true); setInitialFocus(password);
            if (form==Action.PASSWORD || form==Action.RENAME) value=box(form==Action.PASSWORD ? "new_password" : "new_name",100,form==Action.PASSWORD);
            if (form==Action.PASSWORD) confirmation=box("confirm_password",133,true);
            primaryRow("submit",160,() -> request(form,0)); row("back",182,() -> edit(null)); return;
        }
        switch(view.action()) {
            case HOME -> {
                Action[] actions = {Action.DEVICES, Action.PASSWORD, Action.HISTORY, Action.ALERTS,
                        view.enabled() ? Action.DISABLE_TOTP : Action.BEGIN_TOTP, Action.BEGIN_CODES};
                var icons = List.of(Items.COMPARATOR, Items.TRIPWIRE_HOOK, Items.CLOCK, Items.BELL,
                        Items.SHIELD, Items.PAPER);
                int half = (w-6)/2;
                for (int i=0; i<actions.length; i++) {
                    Action a = actions[i];
                    var icon = icons.get(i).getDefaultInstance();
                    addRenderableWidget(Button.builder(label(a.name()), b -> {
                        if (a.needsPassword()) edit(a); else request(a,0);
                    }).bounds(x+(i%2)*(half+6), y+70+(i/2)*32, half, 27).build(builder -> new AuthPanel.Control(builder) {
                        @Override protected void drawLabel(GuiGraphics g, Font font, int color) {
                            g.renderItem(icon, getX()+6, getY()+5);
                            if (font.width(getMessage()) <= getWidth()-32) {
                                g.drawString(font, getMessage(), getX()+27, getY()+10, color, false);
                            } else renderScrollingString(g, font, getMessage(), getX()+27, getY()+1,
                                    getX()+getWidth()-5, getY()+getHeight(), color);
                        }
                    }));
                }
                row("close",174,this::onClose);
            }
            case DEVICES, HISTORY, ALERTS -> {
                lines.add(label(view.action().name()));
                int pos=43;
                for (String line:view.rows()) {
                    String[] fields=line.split("[|]",-1);
                    if (view.action()==Action.DEVICES && fields.length==4) {
                        UUID id=UUID.fromString(fields[0]);
                        int rowWidth = w - 22;
                        String name=fields[1];
                        Component item=Component.literal(name+" · "+id.toString().substring(0,8)+" ").append(label(fields[2]));
                        if (id.equals(view.device())) item=item.copy().append(label("current"));

                        if (fields[2].equals("TRUSTED")) {
                            boolean passwordless = fields[3].equals("1");
                            Action toggle = passwordless ? Action.REQUIRE_PASSWORD : Action.ALLOW_PASSWORDLESS;
                            int toggleWidth = Math.max(71, font.width(label(toggle.name()))+10);
                            int revokeWidth = Math.max(44, font.width(label("REVOKE"))+10);
                            int toggleX = x+rowWidth-revokeWidth-toggleWidth-3;
                            button(item,x,y+pos,toggleX-x-3,() -> { target=id; selection=fields[1]; edit(Action.RENAME); });
                            button(label(toggle.name()),toggleX,y+pos,toggleWidth,() -> {
                                target=id;
                                selection=fields[1]+" · "+id.toString().substring(0,8);
                                edit(toggle);
                            });
                            button(label("REVOKE"),x+rowWidth-revokeWidth,y+pos,revokeWidth,() -> { target=id; selection=fields[1]; edit(Action.REVOKE); });
                        } else if (fields[2].equals("BLOCKED")) {
                            button(item,x,y+pos,rowWidth-64,() -> {});
                            button(label("UNBLOCK"),x+rowWidth-62,y+pos,62,() -> {
                                target=id;
                                String suffix = " · " + id.toString().substring(0,8);
                                selection=font.plainSubstrByWidth(name,w-font.width(suffix))+suffix;
                                edit(Action.UNBLOCK);
                            });
                        } else button(item,x,y+pos,rowWidth,() -> {});
                        String suffix = " · " + id.toString().substring(0,8);
                        var caption = label("delete_named", fields[1] + suffix);
                        addRenderableWidget(Button.builder(caption, b -> {
                            target = id;
                            selection = font.plainSubstrByWidth(fields[1], w - font.width(suffix)) + suffix;
                            deleteHint = id.equals(view.device()) ? "delete_current"
                                    : fields[2].equals("BLOCKED") ? "delete_blocked"
                                    : fields[2].equals("TRUSTED") ? "delete_trusted" : "delete_record";
                            edit(Action.DELETE_DEVICE);
                        }).bounds(x+w-19,y+pos,19,18).tooltip(Tooltip.create(caption)).build(AuthPanel.TrashButton::new));
                    } else if (fields.length==2) lines.add(Component.literal(DATE.format(Instant.ofEpochMilli(Long.parseLong(fields[0])))+"  ").append(label(fields[1])));
                    pos+=21;
                }
                if(view.rows().isEmpty()) lines.add(label("empty"));
                if (view.page()>0) button(label("prev"),x,y+pageButtons,w/2-2,() -> request(view.action(),view.page()-1));
                if (view.more()) button(label("next"),x+w/2+2,y+pageButtons,w/2-2,() -> request(view.action(),view.page()+1));
                row("back",backButton,() -> request(Action.HOME,0));
            }
            case BEGIN_TOTP -> {
                if(qr==null) { lines.add(label("denied")); return; }
                value=box("six",152,true); setInitialFocus(value);
                addRenderableWidget(Button.builder(label("confirm_totp"), b -> request(Action.CONFIRM_TOTP,0))
                        .bounds(x,y+179,w/2-2,18).build(AuthPanel.Control::primary));
                button(label("back"),x+w/2+2,y+179,w/2-2,() -> request(Action.HOME,0));
            }
            case BEGIN_CODES -> {
                if (!CredentialInput.validCodes(view.rows())) { lines.add(label("denied")); return; }
                lines.add(label("save_codes"));
                var copy = Button.builder(label("copy"), b -> {
                    RecoveryCodeCopy.copy(view.rows());
                    b.setMessage(Component.translatable("securelogin.codes_copied"));
                }).bounds(x,y+162,w/2-2,18).build(AuthPanel.Control::new);
                addRenderableWidget(copy);
                button(label("saved_codes"),x+w/2+2,y+162,w/2-2,() -> request(Action.CONFIRM_CODES,0));
                row("back",184,() -> request(Action.HOME,0));
            }
            default -> lines.add(label("denied"));
        }
    }
    @Override public void render(GuiGraphics g,int mx,int my,float delta) {
        renderBackground(g);
        panel.draw(g, width, height, y, y+panelHeight-3, w);
        AuthPanel.title(g, font, title,width/2,qr == null ? y : y-2,AuthPanel.TEXT);
        if (view.action()==Action.HOME && form==null && !sent && !"denied".equals(view.notice())) {
            var state = label(view.enabled() ? "totp_on" : "totp_off");
            int chipWidth = font.width(state)+12;
            avatar.card(g, font, x, y+19, w, 32, label("device", view.device().toString().substring(0,8)));
            int chipX = x+w-chipWidth-6;
            AuthPanel.rounded(g, chipX, y+23, x+w-6, y+38, view.enabled() ? 0xff304b42 : 0xff514637);
            g.drawString(font, state, chipX+6, y+26, view.enabled() ? AuthPanel.SUCCESS : AuthPanel.WARNING, false);
        }
        int pos=y+21;
        for(Component line:lines) { g.drawCenteredString(font,line,width/2,pos,AuthPanel.SECONDARY); pos+=12; }
        if (form == Action.DELETE_DEVICE && !sent) {
            g.drawWordWrap(font, label(deleteHint), x, y+101, w, AuthPanel.WARNING);
        }
        if (!sent && view.action()==Action.BEGIN_CODES && CredentialInput.validCodes(view.rows()))
            AuthPanel.drawCodes(g, font, width/2, y+42, w, view.rows());
        if (qr!=null && !sent) {
            int size=qr.size+8, scale=Math.max(1,Math.min(2,120/size)), left=(width-size*scale)/2, top=y+9;
            // Draw disjoint opaque runs. The GUI renderer may reorder overlapping translucent quads.
            for(int row=0;row<size;row++) {
                int start=0;
                while (start<size) {
                    boolean dark=qr.getModule(start-4,row-4);
                    int end=start+1;
                    while(end<size && qr.getModule(end-4,row-4)==dark) end++;
                    g.fill(left+start*scale,top+row*scale,left+end*scale,top+(row+1)*scale,dark?0xff000000:0xffffffff);
                    start=end;
                }
            }
            g.drawCenteredString(font,Component.literal(view.rows().get(0)),width/2,y+130,AuthPanel.TEXT);
        }
        for (var child : children()) {
            if (child instanceof AuthEditBox box)
                g.drawString(font, box.getMessage(), box.getX(), box.getY() - 10, AuthPanel.SECONDARY, false);
        }
        if (error!=null || sent || ("saved".equals(view.notice()) && form==null))
            g.drawCenteredString(font,error!=null?error:sent?Component.translatable("securelogin.wait"):label("saved"),width/2,y+panelHeight-10,
                    error!=null ? AuthPanel.ERROR : sent ? AuthPanel.SECONDARY : AuthPanel.SUCCESS);
        super.render(g,mx,my,delta);
    }
    @Override public boolean isPauseScreen() { return false; }
}
