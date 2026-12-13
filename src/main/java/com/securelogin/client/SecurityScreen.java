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
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

import static com.securelogin.client.AuthPanel.*;

public final class SecurityScreen extends PlayerScreen {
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
    private int rowHeight;
    private boolean denied;
    private final List<Runnable> clear = new ArrayList<>();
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
    private EditBox box(String key, int x, int y, int w, boolean masked) {
        var name=label(key);
        var b=masked ? new SecretEditBox(font,x,y,w,name,key,k -> error=Component.translatable(k))
                : new AuthEditBox(font,x,y,w,name,key);
        if (b instanceof SecretEditBox secret) addRenderableWidget(secret.visibilityButton());
        else b.setMaxLength(33);
        clear.add(() -> b.setValue(""));
        return addRenderableWidget(b);
    }
    private void edit(Action a) {
        form = a;
        rebuildWidgets();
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
    }
    private void wipe() {
        clear.forEach(Runnable::run); clear.clear(); password=null; value=null; confirmation=null; error=null;
    }
    @Override public void removed() { wipe(); }

    private static boolean isView(Action action) {
        return switch (action) {
            case HOME, DEVICES, HISTORY, ALERTS, BEGIN_TOTP, BEGIN_CODES -> true;
            default -> false;
        };
    }

    @Override protected void init() {
        wipe();
        denied = "denied".equals(view.notice()) || !isView(view.action())
                || (view.action() == Action.BEGIN_TOTP && qr == null)
                || (view.action() == Action.BEGIN_CODES && !CredentialInput.validCodes(view.rows()));
        if (sent || denied) {
            layout(title, 312, 134);
            if (!sent) button(label("close"), null, Style.NORMAL, left, bottom - 20, inner, this::onClose);
            return;
        }
        if (form != null) {
            initForm();
            return;
        }
        switch (view.action()) {
            case HOME -> initHome();
            case DEVICES, HISTORY, ALERTS -> initList();
            case BEGIN_TOTP -> {
                layout(label("BEGIN_TOTP"), 344, 228);
                value = box("six", left + 138, top + 102, inner - 138, true);
                setInitialFocus(value);
                footer(label("confirm_totp"), Icon.CHECK, Style.PRIMARY,
                        () -> request(Action.CONFIRM_TOTP, 0), () -> request(Action.HOME, 0));
            }
            case BEGIN_CODES -> {
                layout(Component.translatable("securelogin.codes_title"), 336, 228);
                addRenderableWidget(Button.builder(label("copy"), b -> {
                    RecoveryCodeCopy.copy(view.rows());
                    b.setMessage(Component.translatable("securelogin.codes_copied"));
                }).bounds(left, bottom - 44, inner / 2 - 2, 20).build(b -> new Control(b, Icon.COPY, Style.NORMAL, false)));
                button(label("saved_codes"), Icon.CHECK, Style.PRIMARY, left + inner / 2 + 2, bottom - 44, inner / 2 - 2,
                        () -> request(Action.CONFIRM_CODES, 0));
                button(label("back"), Icon.BACK, Style.GHOST, left, bottom - 20, inner, () -> request(Action.HOME, 0));
            }
        }
    }

    private void initHome() {
        layout(title, 334, 222);
        Action[] actions = {Action.DEVICES, Action.PASSWORD, Action.HISTORY, Action.ALERTS,
                view.enabled() ? Action.DISABLE_TOTP : Action.BEGIN_TOTP, Action.BEGIN_CODES};
        Icon[] icons = {Icon.DEVICE, Icon.KEY, Icon.HISTORY, Icon.WARNING, Icon.SHIELD, Icon.FILE};
        int half = (inner - 6) / 2;
        for (int i = 0; i < actions.length; i++) {
            Action a = actions[i];
            Icon icon = icons[i];
            int x = left + (i % 2) * (half + 6);
            int y = top + 48 + (i / 2) * 31;
            addRenderableWidget(Button.builder(label(a.name()), b -> {
                if (a.needsPassword()) edit(a);
                else request(a, 0);
            }).bounds(x, y, half, 26).build(builder -> new Control(builder, icon, Style.ROW, false) {
                @Override protected void content(GuiGraphics g, Font font, int ink, float hover) {
                    icon.draw(g, getX() + 7, getY() + 7, LILAC);
                    int tx = getX() + 25;
                    if (font.width(getMessage()) <= getWidth() - 30)
                        g.drawString(font, getMessage(), tx, getY() + 9, ink, false);
                    else renderScrollingString(g, font, getMessage(), tx, getY(), getX() + getWidth() - 4, getY() + getHeight(), ink);
                }
            }));
        }
        button(label("close"), Icon.CLOSE, Style.GHOST, left, bottom - 20, inner, this::onClose);
    }

    private void footer(Component caption, Icon icon, Style style, Runnable confirm, Runnable back) {
        button(caption, icon, style, left, bottom - 20, inner * 2 / 3, confirm);
        button(label("back"), Icon.BACK, Style.NORMAL, left + inner * 2 / 3 + 5, bottom - 20, inner / 3 - 5, back);
    }

    private void initForm() {
        boolean device = view.action() == Action.DEVICES;
        boolean delete = form == Action.DELETE_DEVICE;
        layout(label(form.name()), 322, form == Action.PASSWORD ? 222 : form == Action.RENAME ? 210 : device ? 195 : 160);
        int y = top + (device ? 40 : 17);
        password = box("current_password", left, y, inner, true);
        setInitialFocus(password);
        if (form == Action.PASSWORD || form == Action.RENAME)
            value = box(form == Action.PASSWORD ? "new_password" : "new_name", left, y + 37, inner, form == Action.PASSWORD);
        if (form == Action.PASSWORD) confirmation = box("confirm_password", left, y + 74, inner, true);
        boolean danger = delete || form == Action.REVOKE || form == Action.DISABLE_TOTP;
        footer(label(delete ? "DELETE_DEVICE" : "submit"), delete ? Icon.TRASH : Icon.CHECK,
                danger ? Style.DANGER : Style.PRIMARY, () -> request(form, delete ? view.page() : 0), () -> edit(null));
    }

    private void initList() {
        int count = view.rows().size();
        layout(label(view.action().name()), 344, Math.min(228, 108 + 37 * Math.max(1, count)));
        rowHeight = Math.min(39, (bottom - top - 24) / Math.max(1, count) - 3);
        if (view.action() == Action.DEVICES) {
            for (int i = 0; i < count; i++) {
                String[] fields = view.rows().get(i).split("[|]", -1);
                if (fields.length == 4) deviceRow(fields, top + i * (rowHeight + 3));
            }
        }
        int y = bottom - 20;
        button(label("back"), Icon.BACK, Style.GHOST, left, y, 74, () -> request(Action.HOME, 0));
        if (view.page() > 0 || view.more()) {
            int right = left + inner;
            pageButton("prev", Icon.PREV, right - 108, -1).active = view.page() > 0;
            pageButton("next", Icon.NEXT, right - 22, 1).active = view.more();
        }
    }

    private Button pageButton(String key, Icon icon, int x, int change) {
        return addRenderableWidget(Button.builder(label(key), b -> request(view.action(), view.page() + change))
                .bounds(x, bottom - 20, 22, 20).tooltip(Tooltip.create(label(key)))
                .build(b -> new Control(b, icon, Style.NORMAL, true)));
    }

    private void selectDevice(UUID id, String name, Action action) {
        target = id;
        selection = name;
        edit(action);
    }

    private void deviceRow(String[] fields, int y) {
        UUID id = UUID.fromString(fields[0]);
        String name = fields[1], state = fields[2], shortId = fields[0].substring(0, 8);
        boolean here = id.equals(view.device()), trusted = state.equals("TRUSTED"), blocked = state.equals("BLOCKED");
        boolean quick = fields[3].equals("1");
        Component item = Component.literal(name + " · " + shortId + " ").append(label(state))
                .append(here ? label("current") : Component.empty());
        int right = left + inner;
        int end = right - 28;
        if (trusted) {
            Action toggle = quick ? Action.REQUIRE_PASSWORD : Action.ALLOW_PASSWORDLESS;
            int minCard = 35 + font.width(label(state)) + font.width(shortId);
            int revoke = font.width(label("REVOKE")) + 12;
            int toggleWidth = font.width(label(toggle.name())) + 27;
            int available = end - left - minCard - 6;
            if (toggleWidth + revoke > available) toggleWidth -= 16;
            boolean compact = toggleWidth + revoke > available;
            if (compact) revoke = 23;
            int start = end - revoke - 3 - toggleWidth;
            deviceAction(label(toggle.name()), quick ? Icon.LOCK : Icon.UNLOCK, false,
                    start, y, toggleWidth, () -> selectDevice(id, name, toggle));
            deviceAction(label("REVOKE"), compact ? Icon.BLOCK : null, compact, end - revoke, y, revoke,
                    () -> selectDevice(id, name, Action.REVOKE));
            end = start - 3;
        } else if (blocked) {
            int w = font.width(label("UNBLOCK")) + 28;
            deviceAction(label("UNBLOCK"), Icon.UNLOCK, false, end - w, y, w,
                    () -> selectDevice(id, name, Action.UNBLOCK));
            end -= w + 3;
        }
        var hint = Component.literal(name + "\n" + id).append("\n").append(label(state));
        if (trusted) hint.append(" · ").append(label(quick ? "quick_on" : "quick_off")).append("\n").append(label("rename_hint"));
        var detail = Tooltip.create(hint);
        var caption = Button.builder(item, b -> selectDevice(id, name, Action.RENAME)).bounds(left, y, end - left, rowHeight);
        var card = addRenderableWidget(caption.build(builder -> new Control(builder, null, Style.ROW, false) {
            @Override protected void renderWidget(GuiGraphics g, int mx, int my, float delta) {
                // The cursor starts at screen center. Don't cover adjacent rows when it rests on empty space.
                int textEnd = left + 30 + Math.max(font.width(name), font.width(label(state)) + font.width(shortId) + 6);
                setTooltip(mx < textEnd || isFocused() ? detail : null);
                super.renderWidget(g, mx, my, delta);
            }

            @Override protected void content(GuiGraphics g, Font font, int ink, float hover) {
                int mid = getY() + getHeight() / 2;
                int status = tint(state);
                Icon icon = trusted && hover > .5f ? Icon.EDIT : Icon.DEVICE;
                int summary = font.width(label(state)) + 6 + font.width(shortId);
                boolean showIcon = getWidth() >= summary + 27;
                if (showIcon) icon.draw(g, left + 6, mid - 6, status);
                int tx = left + (showIcon ? 23 : 5);
                String current = here ? label("current").getString() : "";
                String visible = fit(font, name, getX() + getWidth() - tx - 5 - font.width(current));
                g.drawString(font, visible, tx, mid - 10, ink, false);
                if (here) g.drawString(font, current, tx + font.width(visible), mid - 10, LILAC, false);
                var tag = label(state);
                g.drawString(font, tag, tx, mid + 2, status, false);
                g.drawString(font, shortId, tx + font.width(tag) + 6, mid + 2, MUTED, false);
            }
        }));
        card.active = trusted;
        card.setTooltipDelay(450);
        var delete = label("delete_named", name + " · " + shortId);
        addRenderableWidget(Button.builder(delete, b -> {
            deleteHint = here ? "delete_current" : blocked ? "delete_blocked" : trusted ? "delete_trusted" : "delete_record";
            selectDevice(id, name, Action.DELETE_DEVICE);
        }).bounds(right - 25, y, 25, rowHeight).tooltip(Tooltip.create(delete))
                .build(b -> new Control(b, Icon.TRASH, Style.DANGER, true)));
    }

    private void deviceAction(Component caption, Icon icon, boolean compact, int x, int y, int w, Runnable action) {
        var builder = Button.builder(caption, b -> action.run()).bounds(x, y, w, rowHeight);
        if (compact) builder.tooltip(Tooltip.create(caption));
        addRenderableWidget(builder.build(b -> new Control(b, icon, Style.NORMAL, compact)));
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        if (sent) {
            waiting(g, (top + bottom) / 2 - 10);
            return;
        }
        if (denied) {
            paragraph(g, label("denied"), top + 6, ROSE);
            return;
        }
        if (form != null) {
            drawForm(g, mx, my);
        } else switch (view.action()) {
            case HOME -> {
                var state = label(view.enabled() ? "totp_on" : "totp_off");
                int chip = font.width(state) + 22;
                avatar.card(g, font, left, top, inner, 30, label("device", view.device().toString().substring(0, 8)), chip);
                badge(g, font, state.getString(), left + inner - chip, top + 20, view.enabled() ? MINT : AMBER);
            }
            case DEVICES, HISTORY, ALERTS -> drawList(g);
            case BEGIN_TOTP -> drawEnrollment(g);
            case BEGIN_CODES -> {
                paragraph(g, label("save_codes"), top, AMBER);
                drawCodes(g, font, width / 2, top + 23, inner, view.rows());
            }
        }
        if (error != null) paragraph(g, error, bottom - 44, ROSE);
        if (form == null && "saved".equals(view.notice())) {
            int x = left + inner - font.width(label("saved")) - 19;
            badge(g, font, label("saved").getString(), x, top - 27, MINT);
        }
    }

    private void drawForm(GuiGraphics g, int mx, int my) {
        boolean device = view.action() == Action.DEVICES;
        if (device) {
            rounded(g, left, top, left + inner, top + 21, SURFACE);
            Icon.DEVICE.draw(g, left + 6, top + 4, LILAC);
            String suffix = " · " + target.toString().substring(0, 8);
            g.drawString(font, fit(font, selection, inner - 30 - font.width(suffix)) + suffix, left + 23, top + 6, TEXT, false);
            if (mx >= left && mx < left + inner && my >= top && my < top + 21)
                setTooltipForNextRenderPass(Component.literal(selection + "\n" + target));
        }
        String hint = switch (form) {
            case DELETE_DEVICE -> deleteHint;
            case UNBLOCK -> "unblock_hint";
            case ALLOW_PASSWORDLESS -> "passwordless_hint";
            case REQUIRE_PASSWORD -> "password_hint";
            case REVOKE -> target.equals(view.device()) ? "revoke_current" : "revoke_hint";
            case DISABLE_TOTP -> "disable_hint";
            case BEGIN_TOTP -> "setup_hint";
            case BEGIN_CODES -> "save_codes";
            default -> null;
        };
        if (error == null && hint != null) paragraph(g, label(hint), top + (device ? 67 : 42), AMBER);
    }

    private void drawList(GuiGraphics g) {
        if (view.rows().isEmpty()) paragraph(g, label("empty"), top + 23, MUTED);
        if (view.action() == Action.DEVICES) {
            int y = top + view.rows().size() * (rowHeight + 3);
            if (!view.rows().isEmpty() && bottom - 20 - y >= 16) paragraph(g, label("rename_hint"), y + 4, MUTED);
        } else {
            boolean alert = view.action() == Action.ALERTS;
            for (int i = 0; i < view.rows().size(); i++) {
                String[] fields = view.rows().get(i).split("[|]", -1);
                if (fields.length != 2) continue;
                int y = top + i * (rowHeight + 3);
                int cy = y + rowHeight / 2;
                rounded(g, left, y, left + inner, y + rowHeight, SURFACE);
                (alert ? Icon.WARNING : Icon.CHECK).draw(g, left + 7, cy - 6, alert ? AMBER : MINT);
                g.drawString(font, label(fields[1]), left + 26, cy - 10, TEXT, false);
                String when = DATE.format(Instant.ofEpochMilli(Long.parseLong(fields[0])));
                g.drawString(font, when, left + 26, cy + 2, MUTED, false);
            }
        }
        if (view.page() > 0 || view.more()) {
            var page = label("page", view.page() + 1);
            g.drawString(font, page, left + inner - 54 - font.width(page) / 2, bottom - 14, MUTED, false);
        }
    }

    private void drawEnrollment(GuiGraphics g) {
        int size = qr.size + 8;
        int scale = Math.max(1, Math.min(2, 120 / size));
        int x = left + (128 - size * scale) / 2;
        int y = top + (128 - size * scale) / 2;
        // Keep modules on the integer grid. Use disjoint runs so translucent quad sorting cannot cover them.
        for (int row = 0; row < size; row++) {
            int start = 0;
            while (start < size) {
                boolean dark = qr.getModule(start - 4, row - 4);
                int end = start + 1;
                while (end < size && qr.getModule(end - 4, row - 4) == dark) end++;
                g.fill(x + start * scale, y + row * scale, x + end * scale, y + (row + 1) * scale,
                        dark ? 0xff000000 : 0xffffffff);
                start = end;
            }
        }
        int tx = left + 138;
        g.drawWordWrap(font, label("scan"), tx, top + 9, inner - 138, MUTED);
        String seed = view.rows().get(0);
        g.drawString(font, seed.substring(0, 16), tx, top + 45, TEXT, false);
        g.drawString(font, seed.substring(16), tx, top + 58, TEXT, false);
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        boolean handled = super.mouseClicked(mx, my, button);
        // A form switch can remove the clicked widget before Screen sets focus.
        if (getFocused() != null && !children().contains(getFocused())) {
            setDragging(false);
            setFocused(password);
        }
        return handled;
    }

    @Override public boolean mouseScrolled(double mx, double my, double amount) {
        if (form == null && !sent && !denied && (amount < 0 && view.more() || amount > 0 && view.page() > 0)) {
            request(view.action(), view.page() + (amount < 0 ? 1 : -1));
            return true;
        }
        return super.mouseScrolled(mx, my, amount);
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == 256 && form != null && !sent) {
            edit(null);
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override public boolean isPauseScreen() { return false; }
}
