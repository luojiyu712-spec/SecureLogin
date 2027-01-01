package com.securelogin.client;

import com.securelogin.network.AdminPanel;
import com.securelogin.network.AdminPanel.*;
import com.securelogin.network.CenterProtocol;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import static com.securelogin.client.AuthPanel.*;

public final class AdminScreen extends Screen {
    private enum Tab {
        ACCOUNTS(Icon.USERS), SESSIONS(Icon.SIGNAL), INVITE(Icon.MAIL), CONFIG(Icon.SETTINGS),
        PROFILE(Icon.PERSON), DEVICES(Icon.DEVICE), AUDIT(Icon.HISTORY);

        final Icon icon;
        Tab(Icon icon) { this.icon = icon; }
    }
    private static final List<Tab> HOME = List.of(Tab.ACCOUNTS,Tab.SESSIONS,Tab.INVITE,Tab.CONFIG);
    private static final List<Tab> ACCOUNT = List.of(Tab.PROFILE,Tab.DEVICES,Tab.AUDIT);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private final Connection connection;
    private View view;
    private Tab tab = Tab.ACCOUNTS;
    private AuthEditBox field;
    private String search = "", invite = "";
    private int selected = -1, auditPage;
    private Action confirm, pending;
    private boolean receipt;
    private long receivedAt, sentAt, changedAt, toastUntil;
    private final long openedAt = Util.getMillis();
    private Component toast;
    private int x, y, w, h, left, top, right, bottom, inner;
    private int markerFrom, markerTo, markerWidth;
    private long markerAt;

    private static Component label(String key, Object... args) {
        return Component.translatable("securelogin.admin."+key,args);
    }

    private static Component status(String value) {
        return switch (value) {
            case "ACTIVE", "LOCKED", "PENDING_DEVICE_ENROLLMENT" -> label(value);
            default -> Component.translatable("securelogin.center."+value);
        };
    }

    private AdminScreen(Connection connection, View view) {
        super(label("title"));
        this.connection = connection;
        this.view = view;
        receivedAt = changedAt = openedAt;
    }

    public static void receive(Connection connection, View view) {
        var mc = Minecraft.getInstance();
        if (mc.getConnection() == null || mc.getConnection().getConnection() != connection || !connection.isConnected()) return;
        if (view.replyTo().equals(AdminPanel.OPEN)) {
            mc.setScreen(new AdminScreen(connection,view));
        } else if (mc.screen instanceof AdminScreen screen && screen.pending != null
                && screen.connection == connection && screen.view.nonce().equals(view.replyTo())) {
            screen.accept(view);
        }
    }

    private void accept(View response) {
        Action action = pending;
        pending = null;
        view = response;
        receivedAt = Util.getMillis();
        confirm = null;
        selected = -1;
        receipt = view.report() instanceof Handoff || view.notice().equals("failed");
        if (receipt && (tab == Tab.AUDIT || tab == Tab.SESSIONS)) {
            tab = view.query().directory() ? Tab.ACCOUNTS : Tab.PROFILE;
        }
        if (!receipt && !ended()) {
            switch (action) {
                case SELECT -> tab = Tab.PROFILE;
                case SEARCH, BACK -> {
                    tab = Tab.ACCOUNTS;
                    search = view.query().filter();
                }
                case AUDIT -> { tab = Tab.AUDIT; auditPage = 0; }
                case SESSIONS -> tab = Tab.SESSIONS;
                default -> { }
            }
        }
        refresh();
        if (!receipt && !ended() && !view.notice().isEmpty()) notifyUser(label(view.notice()));
    }

    private void send(Action action, int index) {
        String filter = switch (action) {
            case SEARCH -> search;
            case AUDIT -> view.query().directory() ? search : "";
            case INVITE -> invite;
            default -> "";
        };
        send(new Request(view.nonce(),action,index,filter));
    }

    private void send(Request request) {
        if (pending != null || ended()) return;
        pending = request.action();
        sentAt = Util.getMillis();
        CenterProtocol.adminRequest(connection,request);
    }

    private boolean supportsBlockKick() {
        var listener = minecraft.getConnection();
        if (listener == null || listener.getConnection() != connection) return false;
        var root = listener.getCommands().getRoot().getChild("securelogin");
        var admin = root == null ? null : root.getChild("admin");
        return admin != null && admin.getChild("blockkick") != null;
    }

    private boolean ended() {
        return view.notice().equals("unavailable") || view.notice().equals("session_ended");
    }

    private void refresh() {
        changedAt = Util.getMillis();
        toast = null;
        rebuildWidgets();
    }

    private void notifyUser(Component message) {
        toast = message;
        toastUntil = Util.getMillis()+1800;
    }

    private void choose(Tab next) {
        if (next == tab) {
            if (selected >= 0) back();
            return;
        }
        if (next == Tab.SESSIONS) { send(Action.SESSIONS,0); return; }
        if (next == Tab.AUDIT) { send(Action.AUDIT,-1); return; }
        if (next == Tab.INVITE && invite.isEmpty()) invite = search;
        selected = -1;
        tab = next;
        refresh();
    }

    private void back() {
        if (pending != null || ended()) { onClose(); return; }
        if (confirm != null) confirm = null;
        else if (receipt) receipt = false;
        else if (selected >= 0) selected = -1;
        else if (!view.query().directory()) { send(Action.BACK,-1); return; }
        else if (tab != Tab.ACCOUNTS) tab = Tab.ACCOUNTS;
        else { onClose(); return; }
        refresh();
    }

    private void confirm(Action action) {
        confirm = action;
        refresh();
    }

    private Button button(Component name, Icon icon, Style style, int x, int y, int width, int height, Runnable run) {
        return addRenderableWidget(Button.builder(name,b -> run.run()).bounds(x,y,width,height)
                .build(builder -> new Control(builder,icon,style,false)));
    }

    private Button iconButton(Component name, Icon icon, int x, int y, int size, Runnable run) {
        var button = addRenderableWidget(Button.builder(name,b -> run.run()).bounds(x,y,size,size)
                .build(builder -> new Control(builder,icon,Style.GHOST,true)));
        button.setTooltip(Tooltip.create(name));
        return button;
    }

    private void draw(Consumer<GuiGraphics> paint) {
        addRenderableOnly((g,mx,my,delta) -> paint.accept(g));
    }

    private void text(Component message, int x, int y, int ink) {
        draw(g -> g.drawString(font,message,x,y,ink,false));
    }

    private void paragraph(Component message, int y, int ink) {
        draw(g -> g.drawWordWrap(font,message,left+4,y,inner-8,ink));
    }

    @Override protected void init() {
        w = Math.min(446,width-16);
        h = Math.min(270,height-12);
        x = (width-w)/2;
        y = (height-h)/2;
        left = x+11;
        right = x+w-11;
        inner = right-left;
        bottom = y+h-10;
        field = null;

        header();
        boolean dialog = ended() || receipt || confirm != null;
        boolean standaloneAudit = view.query().directory() && tab == Tab.AUDIT;
        if (!dialog && !standaloneAudit) tabs(view.query().directory() ? HOME : ACCOUNT);
        top = y + (dialog || standaloneAudit ? 48 : 72);
        if (dialog) {
            int inset = Math.max(0,(bottom-top-148)/2);
            top += inset;
            bottom -= inset;
        }

        // Keep the frame and tab bar stable while the new page eases into place.
        draw(g -> {
            g.pose().pushPose();
            g.pose().translate(0,4*(1-ease(changedAt,165)),0);
        });
        if (ended()) terminal();
        else if (receipt) receipt();
        else if (confirm != null) confirmation();
        else switch (tab) {
            case ACCOUNTS -> accounts();
            case SESSIONS -> sessions();
            case INVITE -> invitation();
            case CONFIG -> config();
            case PROFILE -> profile();
            case DEVICES -> { if (selected < 0) devices(); else device(); }
            case AUDIT -> { if (selected < 0) audit(); else event(); }
        }
        draw(g -> {
            g.pose().popPose();
            int opacity = Math.round(108 * (1-ease(changedAt,150)));
            if (opacity > 0) g.fill(x+1,top-3,x+w-1,bottom+5,(opacity<<24) | (BG & 0xffffff));
        });
    }

    private void header() {
        int cy = y+19;
        boolean namedAudit = tab == Tab.AUDIT && view.report() instanceof Audit;
        if (!ended() && (!view.query().directory() || namedAudit)) {
            iconButton(CommonComponents.GUI_BACK,Icon.BACK,x+5,cy-10,20,this::back);
            String name = namedAudit ? ((Audit)view.report()).name() : view.query().account();
            var avatar = new PlayerAvatar(name);
            draw(g -> {
                avatar.draw(g,x+30,cy-9,18);
                g.drawString(font,name,x+56,cy-4,TEXT,false);
                if (view.page().profile() != null) {
                    String state = view.page().profile().status();
                    badge(g,font,status(state).getString(),x+64+font.width(name),cy,tint(state));
                }
            });
        } else {
            draw(g -> {
                crest(g,left,cy-10);
                g.drawString(font,"SecureLogin",left+26,cy-4,TEXT,false);
                int divider = left+33+font.width("SecureLogin");
                g.fill(divider,cy-6,divider+1,cy+6,0xff696284);
                g.drawString(font,title,divider+8,cy-4,LILAC,false);
            });
        }
        draw(g -> rounded(g,right-17,cy-9,right+1,cy+9,0xbc1b192d));
        iconButton(Component.translatable("securelogin.center.close"),Icon.CLOSE,right-18,cy-10,20,this::onClose);
    }

    private int markerX() {
        return markerFrom + Math.round((markerTo-markerFrom)*ease(markerAt,180));
    }

    private void tabs(List<Tab> tabs) {
        int width = (w-2) / tabs.size();
        int first = x+1, bar = y+38;
        draw(g -> g.fill(first,bar,x+w-1,bar+25,0xff252337));
        for (int i=0; i<tabs.size(); i++) {
            Tab item = tabs.get(i);
            int start = first+i*width;
            int span = i==tabs.size()-1 ? x+w-1-start : width;
            boolean active = tab == item;
            button(label("tab."+item.name()),item.icon,active ? Style.ACTIVE_TAB : Style.TAB,
                    start,bar,span,25,() -> choose(item));
        }
        int target = first + tabs.indexOf(tab)*width;
        if (target != markerTo || markerWidth != width) {
            markerFrom = markerWidth == width ? markerX() : target;
            markerTo = target;
            markerWidth = width;
            markerAt = Util.getMillis();
        }
        draw(g -> {
            g.fill(first,bar+25,x+w-1,bar+26,EDGE);
            int pos = markerX();
            g.fill(pos+1,bar+24,pos+width-1,bar+26,LILAC);
        });
    }

    private AuthEditBox input(int y, int width, String key, String value) {
        field = addRenderableWidget(new AuthEditBox(font,left,y,width,label(key),key));
        field.setMaxLength(16);
        field.setFilter(s -> s.matches("[a-zA-Z0-9_]{0,16}"));
        field.setValue(value);
        setInitialFocus(field);
        return field;
    }

    private void accounts() {
        int searchWidth = Math.max(55,font.width(label("search"))+23);
        int fieldWidth = inner-searchWidth-26;
        var input = input(top,fieldWidth,"admin_search",search);
        button(label("search"),Icon.SEARCH,Style.PRIMARY,left+fieldWidth+4,top,searchWidth,18,() -> send(Action.SEARCH,-1));
        var history = iconButton(label("lookup"),Icon.HISTORY,right-18,top,18,() -> send(Action.AUDIT,-1));
        history.active = !search.isEmpty();
        input.setResponder(value -> {
            search = value;
            history.active = !value.isEmpty();
        });
        rows(top+25,true);
    }

    private void rows(int start, boolean accounts) {
        var page = view.page();
        int step = (bottom-21-start)/AdminPanel.PAGE_SIZE;
        if (page.rows().isEmpty()) empty(accounts ? "empty_accounts" : "empty_devices",start);
        for (int i=0; i<page.rows().size(); i++) {
            int index = i;
            Row row = page.rows().get(i);
            var avatar = accounts ? new PlayerAvatar(row.name()) : null;
            String state = status(row.status()).getString();
            var message = Component.literal(row.name()+"  "+state);
            var element = Button.builder(message,b -> {
                if (accounts) send(Action.SELECT,index);
                else { selected = index; refresh(); }
            }).bounds(left,start+i*step,inner,step-3);
            addRenderableWidget(element.build(builder -> new Control(builder,null,Style.ROW,false) {
                @Override protected void content(GuiGraphics g, Font font, int ink, float hover) {
                    int cy = getY()+getHeight()/2;
                    int end = right-21-font.width(state)-15;
                    int dx = Math.round(2*hover);
                    if (avatar != null) avatar.draw(g,left+7+dx,cy-7,14);
                    else Icon.DEVICE.draw(g,left+8+dx,cy-6,LILAC);
                    String name = fit(font,row.name(),end-left-35);
                    g.drawString(font,name,left+29+dx,cy-4,TEXT,false);
                    if (!accounts) {
                        int idX = left+38+font.width(name);
                        String id = row.id().toString().substring(0,8);
                        if (idX+font.width(id)<end-4) g.drawString(font,id,idX,cy-4,MUTED,false);
                    }
                    badge(g,font,state,end,cy,tint(row.status()));
                    Icon.NEXT.draw(g,right-17+dx,cy-6,hover > .5f ? LILAC : MUTED);
                }
            }));
        }
        pager(view.query().page(),page.more());
        if (accounts) {
            button(label("refresh"),Icon.REFRESH,Style.GHOST,left,bottom-18,72,18,() -> send(Action.SEARCH,-1));
        } else {
            text(label("trusted",page.profile().trusted()),left+3,bottom-13,MUTED);
        }
    }

    private void empty(String key, int start) {
        int mid = (start + bottom-22)/2;
        draw(g -> {
            Icon.SEARCH.draw(g,width/2-6,mid-13,MUTED);
            g.drawCenteredString(font,label(key),width/2,mid+5,MUTED);
        });
    }

    private void pager(int page, boolean more) {
        if (page == 0 && !more) return;
        int y = bottom-18;
        iconButton(Component.translatable("securelogin.center.prev"),Icon.PREV,right-92,y,18,() -> changePage(-1)).active = page>0;
        text(label("page",page+1),right-46-font.width(label("page",page+1))/2,y+5,MUTED);
        iconButton(Component.translatable("securelogin.center.next"),Icon.NEXT,right-18,y,18,() -> changePage(1)).active = more;
    }

    private void changePage(int direction) {
        if (tab == Tab.AUDIT) {
            int next = auditPage+direction;
            if (next < 0 || next*AdminPanel.PAGE_SIZE >= ((Audit)view.report()).entries().size()) return;
            auditPage = next;
            refresh();
        } else if (tab == Tab.SESSIONS) {
            var sessions = (Sessions)view.report();
            int next = sessions.page()+direction;
            if (next >= 0 && next*AdminPanel.SESSION_PAGE_SIZE < sessions.online()) send(Action.SESSIONS,next);
        } else if (tab == Tab.ACCOUNTS || tab == Tab.DEVICES) {
            if (direction < 0 && view.query().page() > 0) send(Action.PREV,-1);
            if (direction > 0 && view.page().more()) send(Action.NEXT,-1);
        }
    }

    private void stats(String[] titles, String[] values, int[] colors) {
        int cell = (inner+5)/3;
        for (int i=0; i<3; i++) {
            int x = left+i*cell;
            int end = i == 2 ? right : x+cell-5;
            String caption = fit(font,label(titles[i]).getString(),end-x-8);
            String value = values[i];
            int ink = colors[i];
            draw(g -> {
                rounded(g,x,top,end,top+34,SURFACE);
                g.drawString(font,caption,x+6,top+5,MUTED,false);
                g.drawString(font,value,x+6,top+19,ink,false);
            });
        }
    }

    private void sessions() {
        var sessions = (Sessions)view.report();
        stats(new String[]{"online","pending","leases"},
                new String[]{""+sessions.online(),""+sessions.pending(),""+sessions.reservedOrOnline()},
                new int[]{MINT,AMBER,LILAC});
        int step = (bottom-top-60)/4;
        int column = (inner+6)/2;
        for (int i=0; i<sessions.players().size(); i++) {
            String name = sessions.players().get(i);
            int x = left+i%2*column;
            int cy = top+39+step*(i/2)+step/2;
            var avatar = new PlayerAvatar(name);
            draw(g -> {
                avatar.draw(g,x+5,cy-6,12);
                g.drawString(font,name,x+24,cy-4,TEXT,false);
            });
        }
        if (sessions.players().isEmpty()) empty("empty_sessions",top+40);
        button(label("refresh"),Icon.REFRESH,Style.GHOST,left,bottom-18,72,18,() -> send(Action.SESSIONS,sessions.page()));
        pager(sessions.page(),(sessions.page()+1)*AdminPanel.SESSION_PAGE_SIZE < sessions.online());
    }

    private void invitation() {
        int inset = (bottom-top-124)/2;
        text(label("invite_player"),left,top+inset,LILAC);
        var input = input(top+inset+16,inner,"admin_invite",invite);
        paragraph(label("invite_hint"),top+inset+45,MUTED);
        var issue = button(label("INVITE"),Icon.MAIL,Style.PRIMARY,left,bottom-22,inner,22,() -> confirm(Action.INVITE));
        issue.active = !invite.isEmpty();
        input.setResponder(value -> {
            invite = value;
            issue.active = !value.isEmpty();
        });
    }

    private void config() {
        text(Component.literal("config/securelogin/"),left+2,top+3,LILAC);
        int step = (bottom-top-46)/3;
        int i=0;
        for (String file : List.of("accounts","management","approvals")) {
            int y = top+19+i++*step;
            int cy = y+(step-3)/2;
            draw(g -> {
                rounded(g,left,y,right,y+step-3,SURFACE);
                Icon.FILE.draw(g,left+7,cy-6,LILAC);
                g.drawString(font,file+".properties",left+25,cy-4,TEXT,false);
                var topic = label("file."+file);
                g.drawString(font,topic,right-8-font.width(topic),cy-4,MUTED,false);
            });
        }
        button(label("RELOAD"),Icon.REFRESH,Style.PRIMARY,left,bottom-22,inner,22,() -> confirm(Action.RELOAD));
    }

    private void profile() {
        var profile = view.page().profile();
        stats(new String[]{"domain","trusted_count","totp"},
                new String[]{label(profile.onlineMode() ? "online_mode" : "offline_mode").getString(),
                        ""+profile.trusted(),Component.translatable("securelogin.center."+(profile.totp() ? "on" : "off")).getString()},
                new int[]{LILAC,MINT,profile.totp() ? MINT : MUTED});
        int step = (bottom-top-66)/2;
        copyRow("account_id",profile.accountId().toString(),top+40,step-4);
        copyRow("minecraft_id",profile.minecraftId().toString(),top+40+step,step-4);
        if (profile.status().equals("LOCKED")) {
            button(label("UNLOCK"),Icon.UNLOCK,Style.PRIMARY,left,bottom-22,inner,22,() -> confirm(Action.UNLOCK));
        } else {
            Action issue = profile.status().equals("ACTIVE") ? Action.RECOVERY : Action.ENROLL;
            int half = (inner-6)/2;
            button(label("LOCK"),Icon.LOCK,Style.DANGER,left,bottom-22,half,22,() -> confirm(Action.LOCK));
            button(label(issue.name()),Icon.KEY,Style.NORMAL,left+half+6,bottom-22,inner-half-6,22,() -> confirm(issue));
        }
    }

    private void copy(String value) {
        minecraft.keyboardHandler.setClipboard(value);
        notifyUser(label("copied"));
    }

    private void copyRow(String key, String value, int y, int height) {
        Component caption = label(key);
        int slash = key.equals("actor") ? value.indexOf('/') : -1;
        String name = slash < 0 ? caption.getString() : caption.getString()+" · "+value.substring(0,slash);
        String detail = value.substring(slash+1);
        var builder = Button.builder(caption,b -> copy(value)).bounds(left,y,inner,height);
        var row = addRenderableWidget(builder.build(b -> new Control(b,null,Style.ROW,false) {
            @Override protected void content(GuiGraphics g, Font font, int ink, float hover) {
                int cy = getY()+getHeight()/2;
                if (font.width(name)+font.width(detail)+43 <= inner) {
                    g.drawString(font,name,left+7,cy-4,MUTED,false);
                    g.drawString(font,detail,right-26-font.width(detail),cy-4,TEXT,false);
                } else {
                    g.drawString(font,fit(font,name,inner-32),left+7,cy-10,MUTED,false);
                    g.drawString(font,fit(font,detail,inner-32),left+7,cy+2,TEXT,false);
                }
                Icon.COPY.draw(g,right-19,cy-6,hover > .5f ? TEXT : LILAC);
            }
        }));
        if (font.width(detail)>inner-32) row.setTooltip(Tooltip.create(label("copy_value",value)));
    }

    private void devices() {
        text(label("device_list"),left+2,top+4,MUTED);
        rows(top+20,false);
    }

    private void device() {
        Row row = view.page().rows().get(selected);
        button(CommonComponents.GUI_BACK,Icon.BACK,Style.GHOST,left,top,68,18,this::back);
        int middle = (top+bottom)/2;
        draw(g -> {
            Icon.DEVICE.draw(g,left+4,middle-31,LILAC);
            String state = status(row.status()).getString();
            int badgeX = right-font.width(state)-18;
            g.drawString(font,fit(font,row.name(),badgeX-left-27),left+22,middle-29,TEXT,false);
            badge(g,font,state,badgeX,middle-25,tint(row.status()));
        });
        copyRow("device_id",row.id().toString(),middle-10,30);
        int half = (inner-6)/2;
        button(label("REVOKE"),Icon.KEY,Style.NORMAL,left,bottom-22,half,22,() -> confirm(Action.REVOKE))
                .active = row.status().equals("TRUSTED") || row.status().equals("PENDING");
        button(label("BLOCK"),Icon.BLOCK,Style.DANGER,left+half+6,bottom-22,inner-half-6,22,() -> confirm(Action.BLOCK))
                .active = !row.status().equals("BLOCKED");
    }

    private static Component eventName(Entry entry) {
        return Component.translatableWithFallback("securelogin.admin.event."+entry.action(),entry.action());
    }

    private void audit() {
        var report = (Audit)view.report();
        text(label("recent",report.entries().size()),left+2,top+4,MUTED);
        int step = (bottom-21-top-19)/AdminPanel.PAGE_SIZE;
        int start = auditPage*AdminPanel.PAGE_SIZE;
        if (report.entries().isEmpty()) empty("empty_audit",top+20);
        for (int i=0; i<AdminPanel.PAGE_SIZE && start+i<report.entries().size(); i++) {
            int index = start+i;
            Entry entry = report.entries().get(index);
            String when = DATE.format(Instant.ofEpochMilli(entry.time()));
            String caption = eventName(entry).getString();
            var button = Button.builder(Component.literal(when+" "+caption),b -> {
                selected = index;
                refresh();
            }).bounds(left,top+19+i*step,inner,step-3);
            addRenderableWidget(button.build(builder -> new Control(builder,null,Style.ROW,false) {
                @Override protected void content(GuiGraphics g, Font font, int ink, float hover) {
                    int cy = getY()+getHeight()/2;
                    g.drawString(font,when,left+8,cy-4,MUTED,false);
                    int startX = left+font.width(when)+20;
                    g.drawString(font,fit(font,caption,right-startX-22),startX,cy-4,TEXT,false);
                    Icon.NEXT.draw(g,right-17+Math.round(2*hover),cy-6,LILAC);
                }
            }));
        }
        pager(auditPage,start+AdminPanel.PAGE_SIZE<report.entries().size());
        button(label("refresh"),Icon.REFRESH,Style.GHOST,left,bottom-18,72,18,() -> send(Action.AUDIT,-1));
    }

    private void event() {
        var entry = ((Audit)view.report()).entries().get(selected);
        button(CommonComponents.GUI_BACK,Icon.BACK,Style.GHOST,left,top,68,18,this::back);
        String time = Instant.ofEpochMilli(entry.time()).toString();
        text(Component.literal(time),right-font.width(time)-2,top+5,MUTED);
        text(eventName(entry),left+3,top+26,LILAC);
        int step = (bottom-top-41)/3;
        copyRow("action",entry.action(),top+41,step-3);
        copyRow("actor",entry.actor(),top+41+step,step-3);
        if (!entry.target().isEmpty()) copyRow("target",entry.target(),top+41+2*step,step-3);
    }

    private void banner(Icon icon, Component name, int color) {
        draw(g -> {
            rounded(g,left,top,right,top+29,SURFACE);
            icon.draw(g,left+9,top+8,color);
            g.drawString(font,fit(font,name.getString(),inner-33),left+28,top+10,color,false);
        });
    }

    private void confirmation() {
        boolean danger = confirm == Action.BLOCK || confirm == Action.LOCK || confirm == Action.REVOKE;
        banner(danger ? Icon.WARNING : Icon.SHIELD,label(confirm.name()),danger ? ROSE : LILAC);
        int y = top+41;
        if (confirm != Action.RELOAD) {
            String name = confirm == Action.INVITE ? invite : view.query().account();
            text(label("account",name),left+4,y,TEXT);
            y += 16;
        }
        if (selected >= 0) {
            var row = view.page().rows().get(selected);
            text(Component.literal(fit(font,row.name(),inner-8)),left+4,y,TEXT);
            text(Component.literal(row.id().toString()),left+4,y+14,MUTED);
            y += 32;
        }
        if (confirm == Action.BLOCK && supportsBlockKick()) {
            paragraph(label("confirm_block_kick"),y+3,AMBER);
            int cell = (inner-12)/3;
            button(CommonComponents.GUI_CANCEL,null,Style.NORMAL,left,bottom-22,cell,22,this::back);
            button(label("block_kick"),Icon.BLOCK,Style.DANGER,left+cell+6,bottom-22,cell,22,
                    () -> send(Request.blockAndKick(view.nonce(),selected)));
            button(label("block_only"),Icon.CHECK,Style.NORMAL,left+2*cell+12,bottom-22,inner-2*cell-12,22,
                    () -> send(Action.BLOCK,selected));
            return;
        }
        paragraph(label("confirm_"+confirm.name()),y+3,AMBER);
        int half = (inner-6)/2;
        button(CommonComponents.GUI_CANCEL,null,Style.NORMAL,left,bottom-22,half,22,this::back);
        button(label(confirm.name()),Icon.CHECK,danger ? Style.DANGER : Style.PRIMARY,
                left+half+6,bottom-22,inner-half-6,22,() -> send(confirm,selected));
    }

    private void receipt() {
        if (view.report() instanceof Handoff file) {
            banner(Icon.CHECK,label("issued",file.name()),MINT);
            paragraph(label("handoff"),top+39,TEXT);
            int split = file.path().lastIndexOf('/')+1;
            text(Component.literal(file.path().substring(0,split)),left+4,top+79,MUTED);
            text(Component.literal(file.path().substring(split)),left+4,top+93,LILAC);
            int half = (inner-6)/2;
            button(label("copy_path"),Icon.COPY,Style.NORMAL,left,bottom-22,half,22,() -> copy(file.path()));
            button(CommonComponents.GUI_DONE,Icon.CHECK,Style.PRIMARY,left+half+6,bottom-22,inner-half-6,22,this::back);
        } else {
            banner(Icon.WARNING,label("failed"),ROSE);
            paragraph(label(tab == Tab.CONFIG ? "reload_failed" : "tool_failed"),top+45,TEXT);
            button(CommonComponents.GUI_BACK,Icon.BACK,Style.NORMAL,left,bottom-22,inner,22,this::back);
        }
    }

    private void terminal() {
        paragraph(label(view.notice()),top+24,AMBER);
        button(Component.translatable("securelogin.center.close"),Icon.CLOSE,Style.NORMAL,left,bottom-22,inner,22,this::onClose);
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if (key == 256) { back(); return true; }
        if (pending != null) return true;
        if ((key==257 || key==335) && field!=null && field.isFocused()) {
            if (tab == Tab.ACCOUNTS) send(Action.SEARCH,-1);
            else if (!invite.isEmpty()) confirm(Action.INVITE);
            return true;
        }
        return super.keyPressed(key,scan,mods);
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (pending != null) return true;
        boolean handled = super.mouseClicked(mx,my,button);
        // A button can rebuild the page while Minecraft is dispatching the click.
        if (getFocused() != null && !children().contains(getFocused())) {
            setDragging(false);
            setFocused(field);
        }
        return handled;
    }

    @Override public boolean charTyped(char c, int mods) {
        return pending != null || super.charTyped(c,mods);
    }

    @Override public boolean mouseScrolled(double mx,double my,double delta) {
        if (pending != null || confirm != null || receipt || ended() || selected >= 0 || delta == 0) return false;
        if (mx < left || mx >= right || my < top || my >= bottom) return false;
        changePage(delta > 0 ? -1 : 1);
        return true;
    }

    @Override public void tick() {
        if (field!=null) field.tick();
        if (minecraft.getConnection()==null || minecraft.getConnection().getConnection()!=connection ||
                Util.getMillis()-receivedAt>=TimeUnit.MINUTES.toMillis(2)) onClose();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void render(GuiGraphics g, int mx, int my, float delta) {
        renderBackground(g);
        g.fillGradient(0,0,width,height,0x60211a3e,0x95131223);
        g.pose().pushPose();
        g.pose().translate(0,7*(1-ease(openedAt,215)),0);
        window(g,x,y,w,h);
        super.render(g,mx,my,delta);
        long now = Util.getMillis();
        if (pending != null && now-sentAt > 100) {
            int length = Math.round((w-4) * (.18f + .72f*ease(sentAt,1200)));
            g.fill(x+2,y+37,x+2+length,y+38,LILAC);
        }
        if (toast != null && now < toastUntil) {
            int tw = font.width(toast);
            int tx = right-32-tw;
            int ty = y+19;
            rounded(g,tx-9,ty-9,tx+tw+9,ty+9,0xff183a35);
            g.drawString(font,toast,tx,ty-4,MINT,false);
        }
        g.pose().popPose();
    }
}
