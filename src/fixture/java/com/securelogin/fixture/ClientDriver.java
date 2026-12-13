package com.securelogin.fixture;

import com.mojang.logging.LogUtils;
import com.securelogin.client.ClientPinPrompt;
import com.securelogin.client.LoginScreen;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Drives the native screens through ordinary UI actions against a fixed loopback test world. */
@Mod.EventBusSubscriber(modid = "secureloginfixture", value = Dist.CLIENT)
public final class ClientDriver {
    private static final java.util.Map<String, net.minecraft.network.chat.Style> chatActions = new java.util.HashMap<>();
    @SubscribeEvent
    public static void chat(net.minecraftforge.client.event.ClientChatReceivedEvent event) {
        var found = new java.util.HashMap<String, net.minecraft.network.chat.Style>();
        event.getMessage().visit((style, text) -> {
            var click = style.getClickEvent();
            if (click != null && click.getAction() == net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND
                    && click.getValue().startsWith("/securelogin approval ")) found.put(click.getValue().split(" ")[2], style);
            return java.util.Optional.empty();
        }, net.minecraft.network.chat.Style.EMPTY);
        if (!found.isEmpty()) {
            chatActions.clear();
            chatActions.putAll(found);
            var screen=Minecraft.getInstance().screen;
            LogUtils.getLogger().info("SLTEST approval chat actions={} screen={}",found.size(),screen==null ? "game" : screen.getClass().getSimpleName());
        }
    }
    private static long next;
    private static boolean scanFrame;
    private static String previous = "";
    private static LoginScreen submittedForm;
    private static List<EditBox> observedFields = List.of();
    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) throws IOException {
        if (event.phase != TickEvent.Phase.END || System.nanoTime() - next < 0) return;
        next = System.nanoTime() + 500_000_000L;
        Minecraft mc = Minecraft.getInstance();
        if (submittedForm != null && mc.screen != submittedForm) {
            if (observedFields.stream().anyMatch(box -> !box.getValue().isEmpty())) {
                throw new IllegalStateException("Credential field was retained after closing");
            }
            LogUtils.getLogger().info("SLTEST credentials cleared");
            submittedForm = null;
            observedFields = List.of();
        }
        String state = mc.screen == null ? "game" : mc.screen.getClass().getSimpleName();
        if (!state.equals(previous)) {
            LogUtils.getLogger().info("SLTEST screen={} world={}", state, mc.player != null);
            previous = state;
        }
        Path action = Path.of("fixture-action");
        if (!Files.isRegularFile(action)) return;
        String command = Files.readString(action).strip();
        Files.delete(action);
        switch (command) {
            case "singleplayer-new" -> net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.openFresh(mc, new TitleScreen());
            case "singleplayer-create" -> {
                var create = (net.minecraft.client.gui.screens.worldselection.CreateWorldScreen) mc.screen;
                create.getUiState().setName("SecureLogin regression");
                press(create, "selectWorld.create");
            }
            case "singleplayer-reopen" -> mc.createWorldOpenFlows().loadLevel(new TitleScreen(), "SecureLogin regression");
            case "singleplayer-leave" -> {
                if (!mc.hasSingleplayerServer() || mc.level == null) throw new IllegalStateException(state);
                mc.level.disconnect();
                mc.clearLevel();
                mc.setScreen(new TitleScreen());
            }
            case "join" -> {
                var address = "127.0.0.1:" + System.getenv().getOrDefault("SECURELOGIN_FIXTURE_PORT","38991");
                var data = new ServerData("Local integration", address, false);
                ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(address), data, false);
            }
            case "trust", "replace" -> {
                if (!(mc.screen instanceof ClientPinPrompt pin)) throw new IllegalStateException(state);
                press(pin, command.equals("trust") ? "securelogin.trust" : "securelogin.replace_pin");
            }
            case "multiplayer-leave" -> {
                if (mc.hasSingleplayerServer() || mc.level == null) throw new IllegalStateException(state);
                mc.level.disconnect();
                mc.clearLevel();
                mc.setScreen(new TitleScreen());
            }
            case "forgot" -> press(mc.screen,"securelogin.forgot");
            case "reset-code", "reset-otp" -> {
                String value = handoff(command.equals("reset-code") ? "read 0" : "otp now");
                if (value == null) throw new IOException("Fixture recovery factor unavailable");
                field(mc.screen).setValue(value);
                press(mc.screen,"securelogin.reset_verify");
            }
            case "inspect-new-password" -> {
                if (!mc.screen.getTitle().equals(Component.translatable("securelogin.reset_new")))
                    throw new IllegalStateException("Expected new password form");
            }
            case "reset-new", "reset-original" -> {
                var fields = mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
                String pw = System.getenv("SECURELOGIN_FIXTURE_PASSWORD");
                if (command.equals("reset-new")) pw += "-rotated";
                fields.get(0).setValue(pw);
                fields.get(1).setValue(pw);
                press(mc.screen,"securelogin.reset_save");
            }
            case "toggle-input" -> {
                var editBox = field(mc.screen);
                editBox.setValue("visibility test");
                press(mc.screen,"securelogin.show_input");
                press(mc.screen,"securelogin.hide_input");
                if (!editBox.getValue().equals("visibility test")) throw new IllegalStateException("Toggle changed text");
                editBox.setValue("");
            }
            case "inspect-registration" -> {
                if (!(mc.screen instanceof LoginScreen form)
                        || !form.getTitle().equals(Component.translatable("securelogin.register"))) throw new IllegalStateException(state);
                long fields = form.children().stream().filter(EditBox.class::isInstance).count();
                LogUtils.getLogger().info("SLTEST registration fields={}", fields);
            }
            case "submit", "submit-new", "wrong", "mismatch", "fill", "migrate" -> {
                if (!(mc.screen instanceof LoginScreen form)) throw new IllegalStateException(state);
                String password = command.equals("wrong") ? UUID.randomUUID().toString() : System.getenv("SECURELOGIN_FIXTURE_PASSWORD");
                if (password == null || password.isEmpty()) throw new IllegalStateException("Fixture password missing");
                if (command.equals("submit-new")) password += "-rotated";
                observedFields = form.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
                boolean registering = form.getTitle().equals(Component.translatable("securelogin.register"));
                boolean migrating = form.getTitle().equals(Component.translatable("securelogin.bind_device"));
                if (registering) LogUtils.getLogger().info("SLTEST registration fields={}",observedFields.size());
                observedFields.get(0).setValue(password);
                if (registering) {
                    observedFields.get(1).setValue(command.equals("mismatch") ? password + "x" : password);
                    if (observedFields.size()==3) {
                        String token=System.getenv("SECURELOGIN_FIXTURE_INVITE");
                        observedFields.get(2).setValue(token==null ? "" : token);
                    }
                }
                if (migrating) {
                    String token = System.getenv("SECURELOGIN_FIXTURE_INVITE");
                    if (command.equals("migrate")) {
                        var privateDir = Path.of("../phase4-legacy/config/securelogin/private-invites");
                        try (var files = Files.newDirectoryStream(privateDir, "*.txt")) {
                            var iterator = files.iterator();
                            var file = iterator.next();
                            if (iterator.hasNext()) throw new IOException("Expected one isolated migration credential");
                            token = Files.readString(file).strip();
                        }
                    }
                    observedFields.get(1).setValue(token);
                }
                submittedForm = form;
                if (!command.equals("fill"))
                    press(form, registering ? "securelogin.register" : migrating ? "securelogin.bind_device" : "securelogin.login");
            }
            case "savecodes", "ackcodes" -> {
                if (!"RecoveryCodesScreen".equals(state)) throw new IllegalStateException(state);
                try {
                    var field = mc.screen.getClass().getDeclaredField("codes");
                    field.setAccessible(true);
                    List<?> codes = (List<?>) field.get(mc.screen);
                    if (codes.size() != 10 || !codes.stream().allMatch(c -> c instanceof String s && s.matches("[A-Za-z0-9_-]{22}")))
                        throw new IllegalStateException("Unexpected number or format of test codes");
                    if (command.equals("savecodes") && !"ok".equals(handoff("save " + String.join(" ", codes.stream().map(String.class::cast).toList()))))
                        throw new IOException("Test handoff failed");
                } catch (ReflectiveOperationException ex) { throw new IllegalStateException("Test screen changed", ex); }
                press(mc.screen, "securelogin.codes_saved");
            }
            case "recover", "recover-next", "admin-recovery" -> {
                if (!"RecoveryScreen".equals(state)) throw new IllegalStateException(state);
                var code = handoff(command.equals("admin-recovery") ? "admin recovery" : command.equals("recover") ? "read 0" : "read 1");
                if (code == null || !code.matches("[A-Za-z0-9_-]{22}")) throw new IOException("Test recovery code unavailable");
                mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                        .findFirst().orElseThrow().setValue(code);
                press(mc.screen, "securelogin.authorize_device");
            }
            case "online-reason" -> {
                if (!(mc.screen instanceof net.minecraft.client.gui.screens.DisconnectedScreen)) throw new IllegalStateException(state);
                // Compare only known vanilla authentication translations. Never print raw server-provided text.
                String narration=mc.screen.getNarrationMessage().getString();
                String category="unclassified";
                for (String key : List.of("invalidSession","serversUnavailable","insufficientPrivileges","userBanned")) {
                    if(narration.contains(Component.translatable("disconnect.loginFailedInfo."+key).getString())) category=key;
                }
                LogUtils.getLogger().info("SLTEST vanilla online-login result={}",category);
            }
            case "center", "rebind-center" -> {
                var key=java.util.Arrays.stream(mc.options.keyMappings).filter(k -> k.getName().equals("key.securelogin.security_center"))
                        .findFirst().orElseThrow();
                if (command.equals("rebind-center")) {
                    key.setKey(com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM.getOrCreate(org.lwjgl.glfw.GLFW.GLFW_KEY_F8));
                    net.minecraft.client.KeyMapping.resetMapping();
                    mc.options.save();
                }
                LogUtils.getLogger().info("SLTEST security center binding={}",key.getKey().getName());
                net.minecraft.client.KeyMapping.click(key.getKey());
            }
            case "device-command" -> mc.player.connection.sendCommand("securelogin devices");
            case "admin-info" -> mc.player.connection.sendCommand("securelogin admin info " + mc.player.getGameProfile().getName());
            case "admin-reload" -> mc.player.connection.sendCommand("securelogin admin reload");
            case "command-access" -> {
                var root=mc.player.connection.getCommands().getRoot().getChild("securelogin");
                if(root==null || root.getChild("status")==null || root.getChild("help")==null)
                    throw new IllegalStateException("Unexpected player command tree");
                var admin=root.getChild("admin");
                var expected = java.util.Set.of("ui", "info", "audit", "devices", "invite", "enroll", "recovery",
                        "lock", "unlock", "revoke", "blockdevice", "sessions", "reload");
                if (mc.player.hasPermissions(4) ? admin == null || admin.getChildren().size() != expected.size()
                        || expected.stream().anyMatch(name -> admin.getChild(name) == null) : admin != null)
                    throw new IllegalStateException("Unexpected administrator command tree");
                LogUtils.getLogger().info("SLTEST player command permissions verified");
            }
            case "view" -> {
                try {
                    var f=mc.screen.getClass().getDeclaredField("view");
                    f.setAccessible(true);
                    var v=(com.securelogin.network.Center.View)f.get(mc.screen);
                    LogUtils.getLogger().info("SLTEST view={} rows={} enabled={} notice={}",v.action(),v.rows().size(),v.enabled(),v.notice());
                } catch (ReflectiveOperationException e) { throw new IllegalStateException("Test view unavailable",e); }
            }
            case "begin-totp", "disable-totp", "regenerate", "devices", "history", "alerts", "back", "close-center", "saved-codes" -> {
                String key = switch(command) {
                    case "begin-totp" -> "BEGIN_TOTP"; case "disable-totp" -> "DISABLE_TOTP";
                    case "regenerate" -> "BEGIN_CODES"; case "devices" -> "DEVICES"; case "history" -> "HISTORY";
                    case "alerts" -> "ALERTS"; case "close-center" -> "close"; case "saved-codes" -> "saved_codes"; default -> "back";
                };
                press(mc.screen,"securelogin.center."+key);
            }
            case "change" -> press(mc.screen,"securelogin.center.PASSWORD");
            case "enable-quick", "disable-quick" -> press(mc.screen, "securelogin.center."+
                    (command.equals("enable-quick") ? "ALLOW_PASSWORDLESS" : "REQUIRE_PASSWORD"));
            case "capture-devices" -> {
                if (mc.screen == null || !mc.screen.getClass().getSimpleName().equals("SecurityScreen")
                        || mc.screen.children().stream().noneMatch(b -> b instanceof Button button
                            && button.getMessage().equals(Component.translatable("securelogin.center.REVOKE"))))
                    throw new IllegalStateException("Expected non-secret device list");
                try (var frame=net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    frame.writeToFile(Path.of("device-management.png").toFile());
                }
            }
            case "unblock" -> press(mc.screen,"securelogin.center.UNBLOCK");
            case "revoke-sole-device" -> press(mc.screen,"securelogin.center.REVOKE");
            case "reauth-change", "reauth-rename" -> {
                var fields=mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
                String pw=System.getenv("SECURELOGIN_FIXTURE_PASSWORD");
                fields.get(0).setValue(pw);
                if (command.equals("reauth-change")) { fields.get(1).setValue(pw+"-rotated"); fields.get(2).setValue(pw+"-rotated"); }
                else fields.get(1).setValue("Fixture laptop");
                press(mc.screen,"securelogin.center.submit");
            }
            case "rename-other", "revoke-other" -> {
                var buttons=mc.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
                var other = buttons.stream().filter(b -> b.active
                        && b.getMessage().getSiblings().contains(Component.translatable("securelogin.center.TRUSTED"))
                        && !b.getMessage().getSiblings().contains(Component.translatable("securelogin.center.current")))
                        .findFirst().orElseThrow();
                if (command.equals("rename-other")) other.onPress();
                else buttons.stream().filter(b -> b.getY()==other.getY() && b.getMessage().equals(Component.translatable("securelogin.center.REVOKE"))).findFirst().orElseThrow().onPress();
            }
            case "reauth" -> {
                field(mc.screen).setValue(System.getenv("SECURELOGIN_FIXTURE_PASSWORD"));
                press(mc.screen,"securelogin.center.submit");
            }
            case "scan" -> scanFrame=true;
            case "otp", "binding-code" -> {
                String response=handoff(command.equals("otp") ? "otp now" : "otp binding");
                if (response==null || !response.matches("[0-9]{6}")) throw new IOException("Test authenticator unavailable");
                field(mc.screen).setValue(response); press(mc.screen,"securelogin.authorize_device");
            }
            case "chat-details", "chat-deny", "chat-allow", "chat-block" -> {
                var style = chatActions.get(command.substring(5));
                if (style == null) throw new IllegalStateException("Missing chat link");
                var chat = new net.minecraft.client.gui.screens.ChatScreen("");
                mc.setScreen(chat);
                if (!chat.handleComponentClicked(style)) throw new IllegalStateException("Chat link ignored");
            }
            case "chat-close" -> mc.screen.onClose();
            case "allow" -> press(mc.screen,"securelogin.approval_allow");
            case "block" -> press(mc.screen,"securelogin.approval_block");
            case "deny" -> press(mc.screen,"securelogin.approval_deny");
            case "replace-session" -> press(mc.screen,"securelogin.confirm_replace");
            case "cancel" -> mc.screen.onClose();
            case "status" -> LogUtils.getLogger().info("SLTEST status world={} tick={} player={}", mc.player != null,
                    mc.player == null ? 0 : mc.player.tickCount, mc.player == null ? 0 : mc.player.getId());
            case "quit" -> mc.stop();
            default -> throw new IllegalArgumentException("Unknown fixture action");
        }
        LogUtils.getLogger().info("SLTEST client {}", command);
    }

    @SubscribeEvent
    public static void afterScreen(net.minecraftforge.client.event.ScreenEvent.Render.Post event) throws IOException {
        if (!scanFrame) return;
        scanFrame=false;
        var mc=Minecraft.getInstance();
        String state=event.getScreen().getClass().getSimpleName();
        event.getGuiGraphics().flush();
        String response;
        try (var frame=net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            int guiW=mc.screen.width, guiH=mc.screen.height;
            int top=(guiH-228)/2+46, left=(guiW-Math.min(344,guiW-16))/2+11;
            int w=512, h=512, stride=(w+7)/8, light=0;
            byte[] bits=new byte[stride*h];
            for (int j=0;j<h;j++) for (int i=0;i<w;i++) {
                int sx=(int)((left+(i+0.5)/4)*frame.getWidth()/guiW);
                int sy=(int)((top+(j+0.5)/4)*frame.getHeight()/guiH);
                int pixel=frame.getPixelRGBA(sx,sy);
                if ((pixel&255)+(pixel>>>8&255)+(pixel>>>16&255)>540) {
                    bits[stride*j+i/8]|=(byte)(128>>>(i%8)); light++;
                }
            }
            try {
                var f=mc.screen.getClass().getDeclaredField("qr"); f.setAccessible(true);
                var qr=(com.securelogin.internal.qrcodegen.QrCode)f.get(mc.screen);
                int size=qr.size+8, scale=Math.max(1,Math.min(2,120/size)), mismatches=0;
                for(int j=0;j<size;j++) for(int i=0;i<size;i++) {
                    int inset=(128-size*scale)/2;
                    int ix=inset*4+i*scale*4+scale*2;
                    int iy=inset*4+j*scale*4+scale*2;
                    boolean white=(bits[stride*iy+ix/8]&(128>>>(ix%8)))!=0;
                    if(white==qr.getModule(i-4,j-4)) mismatches++;
                }
                LogUtils.getLogger().info("SLTEST rendered QR module mismatches={} of {} viewport={}x{} gui={}x{}",
                        mismatches,size*size,frame.getWidth(),frame.getHeight(),guiW,guiH);
            } catch (ReflectiveOperationException e) { throw new IllegalStateException("Test QR unavailable",e); }
            LogUtils.getLogger().info("SLTEST scanning screen={} qr-bright-pixels={}",state,light);
            response=handoff("scan "+w+" "+h+" "+java.util.Base64.getEncoder().encodeToString(bits));
        }
        if (response==null || !response.matches("[0-9]{6}")) { LogUtils.getLogger().info("SLTEST QR unreadable"); return; }
        field(mc.screen).setValue(response); press(mc.screen,"securelogin.center.confirm_totp");
        LogUtils.getLogger().info("SLTEST rendered QR decoded and submitted");
    }

    private static EditBox field(Screen screen) {
        return screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).findFirst().orElseThrow();
    }

    private static void press(Screen screen, String key) {
        screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.active && b.getMessage().equals(Component.translatable(key)))
                .findFirst().orElseThrow().onPress();
    }

    private static String handoff(String operation) throws IOException {
        int port = Integer.parseInt(System.getenv("SECURELOGIN_FIXTURE_HANDOFF_PORT"));
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1500);
            socket.setSoTimeout(2000);
            var request = System.getenv("SECURELOGIN_FIXTURE_HANDOFF_KEY") + " " + operation + "\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        }
    }
}
