package com.securelogin.fixture;

import com.mojang.logging.LogUtils;
import com.mojang.blaze3d.platform.InputConstants;
import com.securelogin.client.ClientPinPrompt;
import com.securelogin.client.LoginScreen;
import com.securelogin.network.Center;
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
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.controls.KeyBindsList;
import net.minecraft.client.gui.screens.controls.KeyBindsScreen;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/** Drives the native screens through ordinary UI actions against a fixed loopback test world. */
@Mod.EventBusSubscriber(modid = "secureloginfixture", value = Dist.CLIENT)
public final class ClientDriver {
    private static final java.util.Map<String, net.minecraft.network.chat.Style> chatActions = new java.util.HashMap<>();
    @SubscribeEvent
    public static void chat(ClientChatReceivedEvent event) {
        if (event instanceof ClientChatReceivedEvent.System) logNotice(event.getMessage());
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

    private static void logNotice(Component message) {
        if (message.getContents() instanceof TranslatableContents translated) {
            switch (translated.getKey()) {
                case "securelogin.notice.credentials", "securelogin.notice.factor",
                        "securelogin.notice.reset", "securelogin.notice.takeover" ->
                    LogUtils.getLogger().info("SLTEST notice={}", translated.getKey().substring("securelogin.notice.".length()));
                case "securelogin.notice.summary" -> {
                    Object[] args = translated.getArgs();
                    // Chat component serialization can turn a number into a string.
                    if (args.length == 1 && String.valueOf(args[0]).matches("[0-9]{1,10}"))
                        LogUtils.getLogger().info("SLTEST notice=summary count={}", args[0]);
                }
            }
        }
        message.getSiblings().forEach(ClientDriver::logNotice);
    }

    private static long next;
    private static boolean scanFrame;
    private static Screen capturePassword;
    private static Screen captureHidden;
    private static Screen captureTotpHidden;
    private record CapsCapture(Screen form, String action, long requested, SpaceFixture restore,
                               boolean selected, int corrections) {
        CapsCapture(Screen form, String action, long requested, SpaceFixture restore) {
            this(form, action, requested, restore, false, 0);
        }
        String fileName() {
            if (selected) return action + "-selected.png";
            return action + switch (corrections) {
                case 0 -> ".png";
                case 1 -> "-one.png";
                case 2 -> "-last.png";
                case 3 -> "-clean.png";
                default -> throw new IllegalStateException("Unexpected correction count");
            };
        }
    }
    private static CapsCapture captureCaps;
    private static WarningBinding captureBinding;
    private static KeyBindsScreen captureBindingsMenu;
    private static String previous = "";
    private static Screen submittedForm;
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
        if (command.startsWith("admin-select-")) {
            String account = command.substring("admin-select-".length());
            clickAdmin(mc.screen, name -> name.startsWith(account + "  "));
            LogUtils.getLogger().info("SLTEST client admin-select");
            return;
        }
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
            case "reset-code", "reset-otp", "enter-factor" -> {
                String value = handoff(command.equals("reset-otp") ? "otp now" : "read 0");
                if (value == null) throw new IOException("Fixture recovery factor unavailable");
                if (command.equals("enter-factor")) {
                    submitByEnter(mc.screen, "securelogin.reset_verify", List.of(value), 257);
                } else {
                    field(mc.screen).setValue(value);
                    press(mc.screen,"securelogin.reset_verify");
                }
            }
            case "inspect-new-password" -> {
                if (!mc.screen.getTitle().equals(Component.translatable("securelogin.reset_new")))
                    throw new IllegalStateException("Expected new password form");
            }
            case "reset-new", "reset-original", "enter-reset" -> {
                var fields = mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
                String pw = fixturePassword();
                if (!command.equals("reset-original")) pw += "-rotated";
                if (command.equals("enter-reset")) {
                    submitByEnter(mc.screen, "securelogin.reset_save", List.of(pw, pw), 335);
                } else {
                    fields.get(0).setValue(pw);
                    fields.get(1).setValue(pw);
                    press(mc.screen,"securelogin.reset_save");
                }
            }
            case "focus-check", "dismiss-check", "enter-check" -> {
                try {
                    if (command.equals("enter-check")) checkEnterNavigation(mc.screen);
                    else checkValidationFocus(mc.screen, command.equals("dismiss-check"));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated form navigation fixture unavailable");
                }
            }
            case "toggle-input" -> {
                var editBox = field(mc.screen);
                editBox.setValue("visibility test");
                press(mc.screen,"securelogin.show_input");
                press(mc.screen,"securelogin.hide_input");
                if (!editBox.getValue().equals("visibility test")) throw new IllegalStateException("Toggle changed text");
                editBox.setValue("");
            }
            case "caps-check", "caps-excluded", "caps-on", "caps-off", "caps-unavailable" -> {
                try {
                    checkCapsAction(mc.screen, command);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated password warning fixture unavailable");
                }
            }
            case "invite-edge", "invite-inner", "invite-invisible", "invite-wide", "invite-crlf", "invite-line", "invite-clean",
                    "otp-edge", "otp-inner", "otp-invisible", "otp-wide", "otp-crlf", "otp-line", "otp-clean",
                    "factor-edge", "factor-inner", "factor-invisible", "factor-wide", "factor-crlf", "factor-line", "factor-clean",
                    "invite-supplementary", "otp-supplementary", "factor-supplementary",
                    "invite-multi", "otp-multi", "factor-multi",
                    "invite-custom", "otp-custom", "factor-custom",
                    "invite-disabled", "otp-disabled", "factor-disabled",
                    "invite-conflict", "otp-conflict", "factor-conflict" -> {
                try {
                    beginCodeCapture(mc.screen, command);
                    return;
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated code capture unavailable", e);
                }
            }
            case "capture-caps-login", "capture-caps-register" -> {
                requireCapsCapture(mc, command);
                captureCaps = new CapsCapture(mc.screen, command, System.nanoTime(), null);
                return;
            }
            case "confirmation-check", "confirmation-submit" -> {
                try {
                    checkConfirmation(mc, command.equals("confirmation-submit"));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated password confirmation fixture unavailable");
                }
            }
            case "code-length-check", "code-format-check" -> {
                try {
                    if (command.equals("code-format-check")) checkCodeFormats(mc.screen);
                    else checkCodeLengths(mc.screen);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated code input fixture unavailable");
                }
            }
            case "length-check", "length-submit" -> {
                try {
                    checkLength(mc, command.equals("length-submit"));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated password length fixture unavailable");
                }
            }
            case "space-check", "capture-space-register", "capture-confirmation",
                    "capture-length-short", "capture-length-ok", "capture-length-long" -> {
                try {
                    if (command.equals("space-check")) checkSpaces(mc.screen);
                    else {
                        beginSpaceCapture(mc, command);
                        return;
                    }
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated password spacing fixture unavailable");
                }
            }
            case "secret-check", "secret-resize", "secret-begin", "secret-visible", "secret-hidden",
                    "secret-reveal-filled", "secret-submit-filled" -> {
                try {
                    checkSecretAction(mc, command);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Isolated secret input fixture unavailable");
                }
            }
            case "inspect-registration" -> {
                if (!(mc.screen instanceof LoginScreen form)
                        || !form.getTitle().equals(Component.translatable("securelogin.register"))) throw new IllegalStateException(state);
                long fields = form.children().stream().filter(EditBox.class::isInstance).count();
                LogUtils.getLogger().info("SLTEST registration fields={}", fields);
            }
            case "submit", "submit-new", "wrong", "omit-spaces", "mismatch", "fill", "migrate",
                    "enter-register", "enter-login", "keypad-login" -> {
                if (!(mc.screen instanceof LoginScreen form)) throw new IllegalStateException(state);
                String password = command.equals("wrong") ? UUID.randomUUID().toString() : System.getenv("SECURELOGIN_FIXTURE_PASSWORD");
                if (password == null || password.isEmpty()) throw new IllegalStateException("Fixture password missing");
                if (command.equals("submit-new")) password += "-rotated";
                if (command.equals("omit-spaces")) {
                    if (!form.getTitle().equals(Component.translatable("securelogin.login"))
                            || password.length() < 14 || !Character.isSpaceChar(password.charAt(0))
                            || !Character.isSpaceChar(password.charAt(password.length() - 1))) {
                        throw new IllegalStateException("Expected a padded synthetic login");
                    }
                    password = password.substring(1, password.length() - 1);
                }
                observedFields = form.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
                boolean registering = form.getTitle().equals(Component.translatable("securelogin.register"));
                boolean migrating = form.getTitle().equals(Component.translatable("securelogin.bind_device"));
                if (registering) LogUtils.getLogger().info("SLTEST registration fields={}",observedFields.size());
                if (command.equals("enter-register")) {
                    if (!registering) throw new IllegalStateException("Expected registration form");
                    String token = System.getenv().getOrDefault("SECURELOGIN_FIXTURE_INVITE", "");
                    var entries = observedFields.size() == 3 ? List.of(password, password, token) : List.of(password, password);
                    submitByEnter(form, "securelogin.register", entries, 335);
                    break;
                }
                if (command.equals("enter-login") || command.equals("keypad-login")) {
                    if (registering || migrating) throw new IllegalStateException("Expected single password login");
                    submitByEnter(form, "securelogin.login", List.of(password), command.equals("enter-login") ? 257 : 335);
                    break;
                }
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
            case "codes-hidden", "codes-visible" -> requireCodes(mc.screen, command.equals("codes-hidden"));
            case "clip-blur", "clip-focus", "clip-advance", "clip-next", "clip-empty", "clip-kept",
                    "clip-fail", "clip-normal", "clip-present", "codes-copy", "codes-copy-fail" -> {
                try {
                    // Only run these actions in the isolated client with the memory clipboard installed.
                    var fake = Class.forName("com.securelogin.client.FixtureClipboard");
                    if (command.startsWith("codes-copy")) {
                        Screen screen = mc.screen;
                        var codes = requireCodes(screen, hasButton(screen, "securelogin.codes_show"));
                        press(screen, screen.getClass().getSimpleName().equals("RecoveryCodesScreen")
                                ? "securelogin.copy_codes" : "securelogin.center.copy");
                        if (screen != mc.screen || !codes.equals(requireCodes(screen, true)))
                            throw new IllegalStateException("Copy changed the recovery screen");
                        var field = screen.getClass().getDeclaredField("codeVisibility");
                        field.setAccessible(true);
                        var choice = field.get(screen);
                        var failure = choice.getClass().getDeclaredField("copyFailed");
                        failure.setAccessible(true);
                        if (failure.getBoolean(choice) != command.equals("codes-copy-fail"))
                            throw new IllegalStateException("Incorrect copy status");
                        if (command.equals("codes-copy")) fake.getMethod("verify", List.class).invoke(null, codes);
                    } else fake.getMethod("action", String.class).invoke(null, command);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Clipboard fixture check failed");
                }
            }
            case "codes-hide", "codes-show" -> {
                Screen screen = mc.screen;
                boolean hide = command.equals("codes-hide");
                var original = requireCodes(screen, !hide);
                press(screen, hide ? "securelogin.codes_hide" : "securelogin.codes_show");
                if (mc.screen != screen || !original.equals(requireCodes(screen, hide)))
                    throw new IllegalStateException("Visibility toggle changed the recovery codes");
            }
            case "codes-resize" -> {
                Screen screen = mc.screen;
                var original = requireCodes(screen, true);
                int width = screen.width, height = screen.height;
                screen.resize(mc, 320, 240);
                if (mc.screen != screen || !original.equals(requireCodes(screen, true)))
                    throw new IllegalStateException("Recovery privacy changed at minimum GUI size");
                screen.resize(mc, width, height);
                if (mc.screen != screen || !original.equals(requireCodes(screen, true)))
                    throw new IllegalStateException("Recovery privacy changed on restoring GUI size");
            }
            case "capture-hidden" -> {
                requireHiddenRegistration(mc);
                captureHidden = mc.screen;
                return; // Only capture after this same hidden registration screen has rendered.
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
            case "takeover-reason", "password-cleared-reason", "key-changed-reason", "key-busy-reason" -> {
                String expected = switch (command) {
                    case "takeover-reason" -> "securelogin.notice.replaced";
                    case "key-changed-reason" -> "securelogin.key_changed";
                    case "key-busy-reason" -> "securelogin.key_busy";
                    default -> "securelogin.center.password_cleared";
                };
                if (!(mc.screen instanceof net.minecraft.client.gui.screens.DisconnectedScreen)
                        || mc.screen.getNarrationMessage().getSiblings().stream().noneMatch(part ->
                                part.getContents() instanceof TranslatableContents text
                                        && text.getKey().equals(expected)))
                    throw new IllegalStateException("Unexpected disconnect reason");
                if (command.equals("takeover-reason")) LogUtils.getLogger().info("SLTEST takeover-reason=replaced");
                else if (command.equals("key-changed-reason")) LogUtils.getLogger().info("SLTEST key-changed-reason=confirmed");
                else if (command.equals("key-busy-reason")) LogUtils.getLogger().info("SLTEST key-busy-reason=confirmed");
                else LogUtils.getLogger().info("SLTEST password-cleared-reason=confirmed");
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
            case "shortcut-save-f8", "shortcut-save-off", "shortcut-save-default", "shortcut-save-recommend",
                    "shortcut-save-undo-f8", "shortcut-new-session",
                    "shortcut-check-f8", "shortcut-check-off", "shortcut-check-default", "shortcut-menu" -> {
                shortcutOptions(mc, command);
                if (captureBindingsMenu != null) return;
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
            case "admin-ui" -> mc.player.connection.sendCommand("securelogin admin ui");
            case "admin-devices" -> clickAdmin(mc.screen, "securelogin.admin.tab.DEVICES");
            case "admin-sole-trusted" -> clickAdmin(mc.screen, name -> name.endsWith("  " +
                    Component.translatable("securelogin.center.TRUSTED").getString()));
            case "admin-block" -> clickAdmin(mc.screen, "securelogin.admin.BLOCK");
            case "admin-cancel" -> clickAdmin(mc.screen, "gui.cancel");
            case "admin-block-only" -> clickAdmin(mc.screen, "securelogin.admin.block_only");
            case "admin-block-kick" -> clickAdmin(mc.screen, "securelogin.admin.block_kick");
            case "capture-admin-legacy", "capture-admin-block" -> {
                boolean modern = command.equals("capture-admin-block");
                if (!(mc.screen instanceof com.securelogin.client.AdminScreen)
                        || !hasButton(mc.screen, "gui.cancel")
                        || hasButton(mc.screen, "securelogin.admin.BLOCK") == modern
                        || hasButton(mc.screen, "securelogin.admin.block_only") != modern
                        || hasButton(mc.screen, "securelogin.admin.block_kick") != modern)
                    throw new IllegalStateException("Unexpected device block confirmation");
                try (var frame = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    frame.writeToFile(Path.of(command + ".png").toFile());
                }
            }
            case "admin-info" -> mc.player.connection.sendCommand("securelogin admin info " + mc.player.getGameProfile().getName());
            case "admin-reload" -> mc.player.connection.sendCommand("securelogin admin reload");
            case "command-access" -> {
                var root=mc.player.connection.getCommands().getRoot().getChild("securelogin");
                if(root==null || root.getChild("status")==null || root.getChild("help")==null)
                    throw new IllegalStateException("Unexpected player command tree");
                var admin=root.getChild("admin");
                var expected = java.util.Set.of("ui", "info", "audit", "devices", "invite", "enroll", "recovery",
                        "lock", "unlock", "revoke", "blockdevice", "blockkick", "sessions", "reload");
                if (mc.player.hasPermissions(4) ? admin == null || admin.getChildren().size() != expected.size()
                        || expected.stream().anyMatch(name -> admin.getChild(name) == null) : admin != null)
                    throw new IllegalStateException("Unexpected administrator command tree");
                LogUtils.getLogger().info("SLTEST player command permissions verified");
            }
            case "view" -> {
                var v = centerView(mc.screen);
                LogUtils.getLogger().info("SLTEST view={} rows={} enabled={} notice={}",v.action(),v.rows().size(),v.enabled(),v.notice());
            }
            case "recovery-left" -> {
                var view = centerView(mc.screen);
                if (view.action() != Center.Action.HOME || !hasButton(mc.screen, "securelogin.center.PASSWORD"))
                    throw new IllegalStateException("Expected security center home");
                String count = "unknown";
                for (String row : view.rows()) {
                    if (!row.startsWith("RECOVERY_LEFT=")) continue;
                    if (!count.equals("unknown") || !row.matches("RECOVERY_LEFT=([0-9]|10)"))
                        throw new IllegalStateException("Unexpected remaining recovery code count");
                    count = row.substring("RECOVERY_LEFT=".length());
                }
                LogUtils.getLogger().info("SLTEST recovery-left={}", count);
            }
            case "local-check" -> press(mc.screen, "securelogin.center.local_check");
            case "check-retry" -> press(mc.screen, "securelogin.check.retry");
            case "check-status", "check-resize", "capture-check", "capture-partial" -> {
                Screen screen = mc.screen;
                if (screen == null || !screen.getClass().getName().equals("com.securelogin.client.DeviceDiagnosticsScreen")
                        || screen.children().stream().noneMatch(child -> child instanceof Button b && b.visible
                            && b.getMessage().equals(Component.translatable("securelogin.check.retry")))
                        || screen.children().stream().anyMatch(EditBox.class::isInstance))
                    throw new IllegalStateException("Expected local diagnostics");
                try {
                    var file = screen.getClass().getDeclaredField("file");
                    var signing = screen.getClass().getDeclaredField("signing");
                    file.setAccessible(true);
                    signing.setAccessible(true);
                    var key = (Enum<?>) file.get(screen);
                    var test = (Enum<?>) signing.get(screen);
                    if (command.equals("check-resize")) {
                        int width = screen.width, height = screen.height;
                        screen.resize(mc, 320, 240);
                        screen.resize(mc, width, height);
                        if (mc.screen != screen || key != file.get(screen) || test != signing.get(screen))
                            throw new IllegalStateException("Resizing cleared diagnostics");
                    }
                    if (command.equals("capture-check") || command.equals("capture-partial")) {
                        boolean partial = command.equals("capture-partial");
                        if (mc.getOverlay() != null || (partial ? (key == null) == (test == null) : key == null || test == null))
                            throw new IllegalStateException("Local diagnostics not ready");
                        try (var frame = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                            frame.writeToFile(Path.of(partial ? "capture-partial.png" : "capture-check.png").toFile());
                        }
                    }
                    LogUtils.getLogger().info("SLTEST diagnostic={}/{}", key, test);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Cannot read local diagnostics", e);
                }
            }
            case "protection" -> {
                if (centerView(mc.screen).action() != Center.Action.HOME || mc.getConnection() == null)
                    throw new IllegalStateException("Expected connected security center home");
                try {
                    var method = Class.forName("com.securelogin.client.DeviceSession")
                            .getDeclaredMethod("protection", net.minecraft.network.Connection.class);
                    method.setAccessible(true);
                    String protection = (String) method.invoke(null, mc.getConnection().getConnection());
                    if (!List.of("protection_tpm", "protection_dpapi", "protection_file", "protection_unknown").contains(protection))
                        throw new IllegalStateException("Unexpected device protection category");
                    LogUtils.getLogger().info("SLTEST protection={}", protection);
                } catch (ReflectiveOperationException e) { throw new IllegalStateException("Device protection unavailable", e); }
            }
            case "history-check" -> checkHistory(centerView(mc.screen));
            case "next-page" -> press(mc.screen, "securelogin.center.next");
            case "begin-totp", "disable-totp", "regenerate", "devices", "history", "alerts", "back", "close-center", "saved-codes" -> {
                String key = switch(command) {
                    case "begin-totp" -> "BEGIN_TOTP"; case "disable-totp" -> "DISABLE_TOTP";
                    case "regenerate" -> "BEGIN_CODES"; case "devices" -> "DEVICES"; case "history" -> "HISTORY";
                    case "alerts" -> "ALERTS"; case "close-center" -> "close"; case "saved-codes" -> "saved_codes"; default -> "back";
                };
                press(mc.screen,"securelogin.center."+key);
            }
            case "change" -> press(mc.screen,"securelogin.center.PASSWORD");
            case "clear-quick-off", "clear-quick-on", "clear-quick-absent" -> {
                String actual = clearQuickState(mc.screen);
                if (!command.equals("clear-quick-" + actual))
                    throw new IllegalStateException("Unexpected clear-quick state " + actual);
                LogUtils.getLogger().info("SLTEST clear-quick={}", actual);
            }
            case "toggle-clear-quick" -> {
                String before = clearQuickState(mc.screen);
                if (before.equals("absent")) throw new IllegalStateException("Missing clear-quick toggle");
                press(mc.screen, "securelogin.center.clear_quick_" + before);
                String expected = before.equals("on") ? "off" : "on";
                if (!clearQuickState(mc.screen).equals(expected))
                    throw new IllegalStateException("Clear-quick toggle did not change");
            }
            case "capture-password" -> {
                requireEmptyPasswordForm(mc.screen);
                capturePassword = mc.screen;
                return; // Wait for this blank form to render before capturing the framebuffer.
            }
            case "legacy-home" -> {
                if (!(mc.screen instanceof com.securelogin.client.SecurityScreen)
                        || !hasButton(mc.screen, "securelogin.center.DEVICES")
                        || hasButton(mc.screen, "securelogin.center.SIGN_OUT_OTHERS"))
                    throw new IllegalStateException("Unexpected legacy security center");
            }
            case "sign-out-others" -> press(mc.screen, "securelogin.center.SIGN_OUT_OTHERS");
            case "legacy-20-home" -> {
                if (!hasButton(mc.screen, "securelogin.center.SIGN_OUT_OTHERS")
                        || hasButton(mc.screen, "securelogin.center.ROTATE_KEY"))
                    throw new IllegalStateException("Unexpected 1.0.20 security center");
            }
            case "rotate" -> press(mc.screen, "securelogin.center.ROTATE_KEY");
            case "wrong-reauth" -> {
                field(mc.screen).setValue(UUID.randomUUID().toString());
                press(mc.screen, "securelogin.center.submit");
            }
            case "recover-locked" -> press(mc.screen, "securelogin.key_recover");
            case "use-backup" -> press(mc.screen, "securelogin.key_use_backup");
            case "reenroll" -> press(mc.screen, "securelogin.key_reenroll");
            case "resume-key" -> press(mc.screen, "securelogin.key_resume");
            case "original-key" -> press(mc.screen, "securelogin.key_original");
            case "capture-damaged", "capture-backup" -> {
                boolean backup = command.equals("capture-backup");
                if (!"DeviceRecoveryScreen".equals(state) || mc.getOverlay() != null
                        || !mc.screen.getTitle().equals(Component.translatable("securelogin.key_damaged"))
                        || !hasButton(mc.screen, "securelogin.key_reenroll")
                        || !hasButton(mc.screen, "gui.cancel")
                        || hasButton(mc.screen, "securelogin.key_use_backup") != backup
                        || mc.screen.children().size() != (backup ? 3 : 2)
                        || mc.screen.children().stream().anyMatch(EditBox.class::isInstance))
                    throw new IllegalStateException("Unexpected damaged key recovery options");
                try (var frame = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    frame.writeToFile(Path.of(command + ".png").toFile());
                }
            }
            case "capture-rotate", "capture-locked", "capture-pending" -> {
                String required = switch (command) {
                    case "capture-rotate" -> "securelogin.center.ROTATE_KEY";
                    case "capture-locked" -> "securelogin.key_recovery";
                    default -> "securelogin.key_pending";
                };
                boolean rotation = command.equals("capture-rotate");
                if (rotation ? !(mc.screen instanceof com.securelogin.client.SecurityScreen)
                        || !hasButton(mc.screen, "securelogin.center.submit")
                        || !field(mc.screen).getValue().isEmpty()
                        : !"DeviceRecoveryScreen".equals(state) || !mc.screen.getTitle().equals(Component.translatable(required)))
                    throw new IllegalStateException("Expected empty key confirmation");
                try (var frame = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    frame.writeToFile(Path.of(command + ".png").toFile());
                }
            }
            case "capture-history", "capture-alerts" -> {
                var v = centerView(mc.screen);
                if (!(command.equals("capture-history") ? historyView(v) : v.action() == Center.Action.ALERTS)
                        || mc.screen.children().stream().anyMatch(EditBox.class::isInstance)
                        || !hasButton(mc.screen, "securelogin.center.back"))
                    throw new IllegalStateException("Expected security center event list");
                try (var frame = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    frame.writeToFile(Path.of(command + ".png").toFile());
                }
            }
            case "capture-home", "capture-sign-out" -> {
                if (!(mc.screen instanceof com.securelogin.client.SecurityScreen))
                    throw new IllegalStateException("Expected security center");
                var fields = mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
                boolean confirm = command.equals("capture-sign-out");
                String key = confirm ? "submit" : "SIGN_OUT_OTHERS";
                if (fields.size() != (confirm ? 1 : 0) || fields.stream().anyMatch(e -> !e.getValue().isEmpty())
                        || mc.screen.children().stream().noneMatch(b -> b instanceof Button btn
                            && btn.getMessage().equals(Component.translatable("securelogin.center." + key))))
                    throw new IllegalStateException("Expected non-secret device action");
                try (var frame = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    frame.writeToFile(Path.of(command + ".png").toFile());
                }
            }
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
            case "reauth-change", "reauth-restore", "wrong-change", "enter-change" -> {
                var fields = passwordFields(mc.screen);
                String original = fixturePassword();
                String rotated = original + "-rotated";
                String current = switch (command) {
                    case "reauth-restore" -> rotated;
                    case "wrong-change" -> UUID.randomUUID().toString();
                    default -> original;
                };
                String replacement = command.equals("reauth-restore") ? original : rotated;
                if (command.equals("enter-change")) {
                    submitByEnter(mc.screen, "securelogin.center.submit", List.of(current, replacement, replacement), 257);
                    break;
                }
                fields.get(0).setValue(current);
                fields.get(1).setValue(replacement);
                fields.get(2).setValue(replacement);
                press(mc.screen,"securelogin.center.submit");
            }
            case "reauth-rename" -> {
                var fields=mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
                fields.get(0).setValue(fixturePassword());
                fields.get(1).setValue("Fixture laptop");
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
            case "reauth", "reauth-new" -> {
                field(mc.screen).setValue(fixturePassword() + (command.equals("reauth-new") ? "-rotated" : ""));
                press(mc.screen,"securelogin.center.submit");
            }
            case "totp-qr", "totp-key" -> {
                boolean qr = command.equals("totp-qr");
                String suffix = qr ? "qr" : "key";
                boolean showing = hasButton(mc.screen, "securelogin.center.hide_" + suffix);
                press(mc.screen, "securelogin.center." + (showing ? "hide_" : "show_") + suffix);
                requireEnrollment(mc.screen, showing ? "HIDDEN" : qr ? "QR" : "KEY");
            }
            case "totp-hidden" -> requireEnrollment(mc.screen, "HIDDEN");
            case "totp-qr-visible" -> requireEnrollment(mc.screen, "QR");
            case "totp-key-visible" -> requireEnrollment(mc.screen, "KEY");
            case "totp-resize" -> {
                Screen form = mc.screen;
                requireEnrollment(form, hasButton(form, "securelogin.center.hide_qr") ? "QR" : "KEY");
                if (!field(form).getValue().isEmpty()) throw new IllegalStateException("Expected blank test input");
                int width = form.width, height = form.height;
                field(form).setValue("123");
                for (int[] size : new int[][]{{320, 240}, {width, height}}) {
                    form.resize(mc, size[0], size[1]);
                    requireEnrollment(form, "HIDDEN");
                    if (mc.screen != form || !"123".equals(field(form).getValue()))
                        throw new IllegalStateException("Enrollment input changed on resize");
                }
                field(form).setValue("");
            }
            case "capture-totp-hidden" -> {
                requireBlankHiddenEnrollment(mc);
                captureTotpHidden = mc.screen;
                return; // Read back only after this same hidden screen has rendered.
            }
            case "scan" -> {
                // Legacy clients already show the QR code on entry.
                if (hasButton(mc.screen, "securelogin.center.show_qr"))
                    press(mc.screen, "securelogin.center.show_qr");
                if (hasButton(mc.screen, "securelogin.center.hide_qr")) requireEnrollment(mc.screen, "QR");
                scanFrame = true;
            }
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
        if (captureBindingsMenu != null) {
            var mc = Minecraft.getInstance();
            if (mc.screen != captureBindingsMenu || event.getScreen() != captureBindingsMenu || mc.getOverlay() != null)
                return;
            event.getGuiGraphics().flush();
            try (var frame = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                frame.writeToFile(Path.of("shortcut-menu.png"));
            }
            var menu = captureBindingsMenu;
            captureBindingsMenu = null;
            menu.onClose();
            LogUtils.getLogger().info("SLTEST client shortcut-menu");
            return;
        }
        if (captureCaps != null) {
            var pending = captureCaps;
            var client = Minecraft.getInstance();
            // Wait for the panel's slide-in animation to finish before cropping below the identity card.
            if (System.nanoTime() - pending.requested() < 250_000_000L) return;
            captureCaps = null;
            try {
                if (event.getScreen() != pending.form() || client.screen != pending.form())
                    throw new IllegalStateException("Login form changed before capture");
                if (pending.action().startsWith("capture-")) {
                    requireCapsCapture(client, pending.action());
                    event.getGuiGraphics().flush();
                    captureWarningRows(client, pending);
                } else {
                    event.getGuiGraphics().flush();
                    captureCodeRow(client, pending);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Isolated code capture unavailable", e);
            } finally {
                if (captureCaps == null) {
                    restoreCaptureBinding();
                    if (pending.restore() != null) pending.restore().restore();
                }
            }
            if (captureCaps != null) return; // The next rendered frame will show the selection or correction.
            LogUtils.getLogger().info("SLTEST client {}", pending.action());
            return;
        }
        if (captureTotpHidden != null) {
            Screen form = captureTotpHidden;
            captureTotpHidden = null;
            var client = Minecraft.getInstance();
            if (event.getScreen() != form || client.screen != form)
                throw new IllegalStateException("Enrollment screen changed before capture");
            requireBlankHiddenEnrollment(client);
            event.getGuiGraphics().flush();
            // Only the opaque interior of the panel may leave memory. Discard all HUD pixels.
            int w = Math.min(344, form.width - 16), h = Math.min(228, form.height - 12);
            int x = (form.width - w) / 2, y = (form.height - h) / 2;
            try (var frame = net.minecraft.client.Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                double sx = (double) frame.getWidth() / form.width, sy = (double) frame.getHeight() / form.height;
                int l = (int) Math.ceil((x + 4) * sx), t = (int) Math.ceil((y + 7) * sy);
                int r = (int) Math.floor((x + w - 4) * sx), b = (int) Math.floor((y + h - 4) * sy);
                try (var panel = new com.mojang.blaze3d.platform.NativeImage(r - l, b - t, false)) {
                    for (int j = t; j < b; j++) for (int i = l; i < r; i++)
                        panel.setPixelRGBA(i - l, j - t, frame.getPixelRGBA(i, j));
                    panel.writeToFile(Path.of("capture-totp-hidden.png"));
                }
            }
            LogUtils.getLogger().info("SLTEST client capture-totp-hidden");
            return;
        }
        if (captureHidden != null) {
            Screen form = captureHidden;
            captureHidden = null;
            var client = Minecraft.getInstance();
            if (event.getScreen() != form || client.screen != form)
                throw new IllegalStateException("Recovery screen changed before capture");
            requireHiddenRegistration(client);
            event.getGuiGraphics().flush();
            try (var frame = net.minecraft.client.Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                frame.writeToFile(Path.of("capture-hidden.png").toFile());
            }
            LogUtils.getLogger().info("SLTEST client capture-hidden");
            return;
        }
        if (capturePassword != null) {
            Screen form = capturePassword;
            capturePassword = null;
            var client = Minecraft.getInstance();
            if (event.getScreen() != form || client.screen != form)
                throw new IllegalStateException("Password form changed before capture");
            requireEmptyPasswordForm(form);
            event.getGuiGraphics().flush();
            try (var frame = net.minecraft.client.Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                frame.writeToFile(Path.of("capture-password.png").toFile());
            }
            LogUtils.getLogger().info("SLTEST client capture-password");
            return;
        }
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

    private static Center.View centerView(Screen screen) {
        if (!(screen instanceof com.securelogin.client.SecurityScreen))
            throw new IllegalStateException("Expected security center");
        try {
            var field = screen.getClass().getDeclaredField("view");
            field.setAccessible(true);
            return (Center.View) field.get(screen);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException("Test view unavailable", e); }
    }

    private static void requireBlankHiddenEnrollment(Minecraft client) {
        try {
            Class.forName("com.securelogin.client.FixtureClipboard");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Isolated enrollment fixture required");
        }
        requireEnrollment(client.screen, "HIDDEN");
        if (client.getOverlay() != null || !field(client.screen).getValue().isEmpty()
                || client.screen.width < 320 || client.screen.height < 240)
            throw new IllegalStateException("Expected unobstructed blank enrollment form");
    }

    private static void requireEnrollment(Screen screen, String expected) {
        var view = centerView(screen);
        if (view.action() != Center.Action.BEGIN_TOTP || view.rows().size() != 1
                || !view.rows().get(0).matches("[A-Z2-7]{32}"))
            throw new IllegalStateException("Expected authenticator enrollment");
        String seed = view.rows().get(0);
        try {
            var field = screen.getClass().getDeclaredField("enrollment");
            field.setAccessible(true);
            var state = field.get(screen);
            var mode = state.getClass().getDeclaredMethod("mode");
            var seconds = state.getClass().getDeclaredMethod("secondsLeft");
            mode.setAccessible(true);
            seconds.setAccessible(true);
            int left = (int) seconds.invoke(state);
            if (!expected.equals(mode.invoke(state).toString())
                    || (expected.equals("HIDDEN") ? left != 0 : left < 1 || left > 30))
                throw new IllegalStateException("Unexpected enrollment visibility or time remaining");
            var heading = screen.getClass().getSuperclass().getDeclaredField("heading");
            heading.setAccessible(true);
            checkEnrollmentLabel(((Component) heading.get(screen)).getString(), seed);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Enrollment state unavailable");
        }
        checkEnrollmentLabel(screen.getTitle().getString(), seed);
        if (!hasButton(screen, "securelogin.center." + (expected.equals("QR") ? "hide_qr" : "show_qr"))
                || !hasButton(screen, "securelogin.center." + (expected.equals("KEY") ? "hide_key" : "show_key"))
                || !hasButton(screen, "securelogin.center.confirm_totp") || !hasButton(screen, "securelogin.center.back")
                || screen.children().stream().filter(EditBox.class::isInstance).count() != 1
                || !field(screen).getMessage().equals(Component.translatable("securelogin.center.six")))
            throw new IllegalStateException("Unexpected enrollment controls");
        for (var child : screen.children()) {
            if (!(child instanceof net.minecraft.client.gui.components.AbstractWidget widget)
                    || !widget.active || !widget.visible || widget.getX() < 0 || widget.getY() < 0
                    || widget.getX() + widget.getWidth() > screen.width || widget.getY() + widget.getHeight() > screen.height)
                throw new IllegalStateException("Enrollment control unavailable or out of bounds");
            checkEnrollmentLabel(widget.getMessage().getString(), seed);
            if (widget.getTooltip() != null) {
                var text = new StringBuilder();
                for (var line : widget.getTooltip().toCharSequence(Minecraft.getInstance()))
                    line.accept((i, style, cp) -> { text.appendCodePoint(cp); return true; });
                checkEnrollmentLabel(text.toString(), seed);
            }
        }
    }

    private static void checkEnrollmentLabel(String label, String seed) {
        if (label.contains(seed.substring(0, 16)) || label.contains(seed.substring(16)) || label.contains("otpauth:"))
            throw new IllegalStateException("Sensitive enrollment label");
    }

    private static void requireHiddenRegistration(Minecraft client) {
        // The in-world center can have chat or other HUD content behind it. Never capture it here.
        if (client.screen == null || !client.screen.getClass().getName().equals("com.securelogin.client.RecoveryCodesScreen")
                || client.level != null || client.player != null || client.getOverlay() != null)
            throw new IllegalStateException("Expected isolated registration recovery screen");
        requireCodes(client.screen, true);
    }

    private static List<?> requireCodes(Screen screen, boolean hidden) {
        if (screen == null) throw new IllegalStateException("Missing recovery screen");
        boolean registration = screen.getClass().getName().equals("com.securelogin.client.RecoveryCodesScreen");
        try {
            List<?> codes;
            if (registration) {
                var field = screen.getClass().getDeclaredField("codes");
                field.setAccessible(true);
                codes = (List<?>) field.get(screen);
            } else {
                var view = centerView(screen);
                if (view.action() != Center.Action.BEGIN_CODES) throw new IllegalStateException("Expected recovery code renewal");
                codes = view.rows();
            }
            if (codes.size() != 10 || codes.stream().distinct().count() != 10
                    || !codes.stream().allMatch(c -> c instanceof String s && s.matches("[A-Za-z0-9_-]{22}")))
                throw new IllegalStateException("Invalid recovery code set");
            var field = screen.getClass().getDeclaredField("codeVisibility");
            field.setAccessible(true);
            var choice = field.get(screen);
            var display = choice.getClass().getDeclaredMethod("displayedCodes", List.class);
            display.setAccessible(true);
            var shown = (List<?>) display.invoke(choice, codes);
            if (hidden ? !shown.isEmpty() : !codes.equals(shown))
                throw new IllegalStateException("Unexpected recovery code rendering state");
            if (screen.children().size() != 4 || screen.children().stream().anyMatch(child ->
                    !(child instanceof Button b) || !b.visible || !b.active || b.getTooltip() != null
                            || b.getX() < 0 || b.getY() < 0 || b.getX() + b.getWidth() > screen.width
                            || b.getY() + b.getHeight() > screen.height)
                    || !hasButton(screen, hidden ? "securelogin.codes_show" : "securelogin.codes_hide")
                    || !hasButton(screen, registration ? "securelogin.codes_saved" : "securelogin.center.saved_codes")
                    || !hasButton(screen, registration ? "gui.cancel" : "securelogin.center.back")
                    || (!hasButton(screen, registration ? "securelogin.copy_codes" : "securelogin.center.copy")
                        && !hasButton(screen, "securelogin.codes_copied")))
                throw new IllegalStateException("Unexpected recovery code controls");
            return codes;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Recovery display unavailable");
        }
    }

    private static String fixturePassword() {
        String password = System.getenv("SECURELOGIN_FIXTURE_PASSWORD");
        if (password == null || password.isEmpty()) throw new IllegalStateException("Fixture password missing");
        return password;
    }

    private static List<EditBox> passwordFields(Screen screen) {
        if (centerView(screen).action() != Center.Action.HOME || !hasButton(screen, "securelogin.center.submit"))
            throw new IllegalStateException("Expected password change form");
        var fields = screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
        if (fields.size() != 3) throw new IllegalStateException("Expected three password fields");
        return fields;
    }

    private static void requireEmptyPasswordForm(Screen screen) {
        if (passwordFields(screen).stream().anyMatch(box -> !box.getValue().isEmpty()))
            throw new IllegalStateException("Refusing to capture a populated password form");
    }

    private static String clearQuickState(Screen screen) {
        passwordFields(screen);
        boolean off = hasButton(screen, "securelogin.center.clear_quick_off");
        boolean on = hasButton(screen, "securelogin.center.clear_quick_on");
        if (on && off) throw new IllegalStateException("Ambiguous clear-quick state");
        return on ? "on" : off ? "off" : "absent";
    }

    private static boolean historyView(Center.View view) {
        return view.action() == Center.Action.HISTORY || view.action().name().equals("DEVICE_HISTORY");
    }

    private static void checkHistory(Center.View view) {
        if (!historyView(view) || view.rows().isEmpty())
            throw new IllegalStateException("Expected login history");
        var methods = List.of("INITIAL_ENROLLMENT", "ADMIN_ENROLLMENT", "ADMIN_RECOVERY", "TOTP",
                "RECOVERY_CODE", "ONLINE_APPROVAL", "PASSWORDLESS_LOGIN", "DEVICE_LOGIN");
        for (String row : view.rows()) {
            String[] fields = row.split("[|]", -1);
            if (fields.length < 2 || !fields[0].matches("[0-9]{1,19}") || !fields[1].equals("JOINED"))
                throw new IllegalStateException("Unexpected login event");
            if (fields.length == 2) {
                LogUtils.getLogger().info("SLTEST history method=legacy takeover=unknown current=unknown");
                continue;
            }
            if (view.action() == Center.Action.HISTORY || fields.length != 6
                    || !fields[2].matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
                    || fields[3].isBlank() || !methods.contains(fields[4]) || !fields[5].matches("[01]"))
                throw new IllegalStateException("Unexpected login device details");
            LogUtils.getLogger().info("SLTEST history method={} takeover={} current={}",
                    fields[4], fields[5].equals("1"), UUID.fromString(fields[2]).equals(view.device()));
        }
    }

    private static final String SAMPLE_INPUT = "123456";

    private static List<EditBox> secretFields(Screen screen) {
        var boxes = screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .filter(b -> b.getClass().getName().equals("com.securelogin.client.SecretEditBox")).toList();
        if (boxes.isEmpty()) throw new IllegalStateException("No secret inputs in test form");
        return boxes;
    }

    private static java.lang.reflect.Field secretField(EditBox box, String name) throws ReflectiveOperationException {
        var property = box.getClass().getDeclaredField(name);
        property.setAccessible(true);
        return property;
    }

    private static Button eye(EditBox box) throws ReflectiveOperationException {
        var button = (Button) secretField(box, "visibility").get(box);
        if (button == null || !button.visible || !Minecraft.getInstance().screen.children().contains(button))
            throw new IllegalStateException("Missing input visibility control");
        return button;
    }

    @SuppressWarnings("unchecked")
    private static void checkFormatter(EditBox box, boolean visible) throws ReflectiveOperationException {
        // Resolve by type so the check works with either mapped or remapped Minecraft field names.
        for (var f : EditBox.class.getDeclaredFields()) {
            if (f.getType() != java.util.function.BiFunction.class || !f.trySetAccessible()) continue;
            var formatter = (java.util.function.BiFunction<String, Integer, net.minecraft.util.FormattedCharSequence>) f.get(box);
            var rendered = new StringBuilder();
            formatter.apply(SAMPLE_INPUT, 0).accept((index, style, cp) -> { rendered.appendCodePoint(cp); return true; });
            if (!(visible ? SAMPLE_INPUT : "*".repeat(SAMPLE_INPUT.length())).contentEquals(rendered))
                throw new IllegalStateException("Unexpected input masking");
            return;
        }
    }

    private static void requireSecret(EditBox box, String expected, boolean visible, boolean enabled, boolean rejected)
            throws ReflectiveOperationException {
        var button = eye(box);
        var reveal = secretField(box, "reveal").get(box);
        var shown = reveal.getClass().getDeclaredMethod("shown");
        var secondsLeft = reveal.getClass().getDeclaredMethod("secondsLeft");
        shown.setAccessible(true);
        secondsLeft.setAccessible(true);
        int remaining = (int) secondsLeft.invoke(reveal);
        if (!box.getValue().equals(expected) || secretField(box, "rejected").getBoolean(box) != rejected
                || !box.visible || box.active != enabled || button.active != enabled
                || button.getTooltip() == null
                || !button.getMessage().equals(Component.translatable(visible ? "securelogin.hide_input" : "securelogin.show_input"))
                || (boolean) shown.invoke(reveal) != visible || (visible ? remaining < 1 || remaining > 10 : remaining != 0))
            throw new IllegalStateException("Unexpected input state, contents or visibility timer");
        checkFormatter(box, visible);
    }

    private static boolean passwordInput(EditBox box) {
        if (!(box.getMessage().getContents() instanceof TranslatableContents key))
            throw new IllegalStateException("Expected a translated input label");
        return switch (key.getKey()) {
            case "securelogin.password", "securelogin.confirm_password", "securelogin.center.current_password",
                    "securelogin.center.new_password", "securelogin.center.confirm_password" -> true;
            case "securelogin.recovery_code", "securelogin.center.six", "securelogin.invite_required_label",
                    "securelogin.binding_token" -> false;
            default -> throw new IllegalStateException("Unrecognized secret input label");
        };
    }

    private static boolean capsWarning(EditBox box) throws ReflectiveOperationException {
        var warning = box.getClass().getDeclaredMethod("capsWarning");
        warning.setAccessible(true);
        return (boolean) warning.invoke(box);
    }

    private static void requireCaps(List<EditBox> boxes, EditBox expected) throws ReflectiveOperationException {
        for (var box : boxes) {
            box.tick();
            if (capsWarning(box) != (box == expected))
                throw new IllegalStateException("Unexpected password warning or focus");
        }
    }

    private static void checkCapsAction(Screen form, String command) throws ReflectiveOperationException {
        var fixture = Class.forName("com.securelogin.client.FixtureClipboard");
        var mode = fixture.getField("capsMode");
        var boxes = secretFields(form);
        if (command.equals("caps-on") || command.equals("caps-off") || command.equals("caps-unavailable")) {
            mode.setInt(null, command.equals("caps-unavailable") ? 2 : command.equals("caps-on") ? 1 : 0);
            boxes.forEach(EditBox::tick);
            if (!command.equals("caps-on")) requireCaps(boxes, null);
            return;
        }
        for (var box : boxes) requireSecret(box, "", false, true, false);
        if (boxes.stream().anyMatch(ClientDriver::passwordInput) != command.equals("caps-check"))
            throw new IllegalStateException("Expected a different secret input category");
        var action = fixture.getMethod("action", String.class);
        var focus = fixture.getDeclaredField("focused");
        focus.setAccessible(true);
        boolean previousWindowFocus = focus.getBoolean(null);
        int previousMode = mode.getInt(null);
        var previousField = form.getFocused();
        String sample = "aBcDeF";
        try {
            action.invoke(null, "clip-focus");
            mode.setInt(null, 1);
            for (var box : boxes) {
                form.setFocused(box);
                if (!box.isFocused()) throw new IllegalStateException("Secret input did not receive focus");
                var expected = passwordInput(box) ? box : null;
                requireCaps(boxes, expected);
                box.setValue(sample);
                mode.setInt(null, 0);
                requireCaps(boxes, null);
                requireSecret(box, sample, false, true, false);
                eye(box).onPress();
                mode.setInt(null, 1);
                requireCaps(boxes, expected);
                requireSecret(box, sample, true, true, false);
                mode.setInt(null, 2);
                requireCaps(boxes, null);
                requireSecret(box, sample, true, true, false);
                mode.setInt(null, 1);
                requireCaps(boxes, expected);
                action.invoke(null, "clip-blur");
                requireCaps(boxes, null);
                action.invoke(null, "clip-focus");
                requireCaps(boxes, expected);
                requireSecret(box, sample, false, true, false);
                box.setEditable(false);
                requireCaps(boxes, null);
                requireSecret(box, sample, false, false, false);
                box.setEditable(true);
                requireCaps(boxes, expected);
                requireSecret(box, sample, false, true, false);
                box.setValue("");
            }
            form.setFocused(null);
            requireCaps(boxes, null);
        } finally {
            mode.setInt(null, previousMode);
            action.invoke(null, previousWindowFocus ? "clip-focus" : "clip-blur");
            for (var box : boxes) {
                box.setEditable(true);
                box.setValue("");
            }
            form.setFocused(previousField);
            boxes.forEach(EditBox::tick);
        }
    }

    private static final String SPACE_SAMPLE = "  TestOnly  ";
    private static final String DIFFERENT_SAMPLE = "  testOnly  ";
    private static final String MISMATCH_KEY = "securelogin.password_mismatch";

    private record SpaceFixture(Screen form, List<EditBox> boxes, List<String> original,
                                net.minecraft.client.gui.components.events.GuiEventListener focus,
                                java.lang.reflect.Field caps, int capsMode,
                                java.lang.reflect.Field window, boolean active) {
        static SpaceFixture save(Screen form, boolean empty) throws ReflectiveOperationException {
            var fixture = Class.forName("com.securelogin.client.FixtureClipboard");
            var caps = fixture.getField("capsMode");
            var window = fixture.getDeclaredField("focused");
            window.setAccessible(true);
            var boxes = secretFields(form);
            for (var box : boxes) requireSecret(box, empty ? "" : box.getValue(), false, true, false);
            return new SpaceFixture(form, boxes, boxes.stream().map(EditBox::getValue).toList(),
                    form.getFocused(), caps, caps.getInt(null), window, window.getBoolean(null));
        }

        void restore() {
            try {
                caps.setInt(null, capsMode);
                window.setBoolean(null, active);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Could not restore simulated keyboard state");
            }
            if (Minecraft.getInstance().screen != form) return;
            for (int i = 0; i < boxes.size(); i++) {
                var box = boxes.get(i);
                box.setEditable(true);
                box.setValue(original.get(i));
            }
            form.setFocused(focus);
            boxes.forEach(EditBox::tick);
        }
    }

    private static boolean spaceWarning(EditBox box) throws ReflectiveOperationException {
        var method = box.getClass().getDeclaredMethod("spaceWarning");
        method.setAccessible(true);
        return (boolean) method.invoke(box);
    }

    private static boolean newPasswordInput(Screen form, EditBox box) {
        if (!passwordInput(box)) return false;
        return box.getMessage().equals(Component.translatable("securelogin.center.new_password"))
                || box.getMessage().equals(Component.translatable("securelogin.center.confirm_password"))
                || box.getMessage().equals(Component.translatable("securelogin.confirm_password"))
                || (form instanceof LoginScreen && form.getTitle().equals(Component.translatable("securelogin.register")));
    }

    private static void requireSpace(EditBox box, String sample, boolean expected) throws ReflectiveOperationException {
        box.tick();
        requireSecret(box, sample, false, box.active, false);
        if (spaceWarning(box) != expected) throw new IllegalStateException("Unexpected password spacing warning");
    }

    private static void checkSpaces(Screen form) throws ReflectiveOperationException {
        var saved = SpaceFixture.save(form, false);
        try {
            saved.window().setBoolean(null, true);
            saved.caps().setInt(null, 0);
            for (var box : saved.boxes()) {
                boolean eligible = newPasswordInput(form, box);
                form.setFocused(box);
                for (String space : List.of(" ", "\u3000", "\u00a0")) {
                    for (String edge : List.of(space + "aB", "aB" + space)) {
                        box.setValue(edge);
                        requireSpace(box, edge, eligible);
                        box.setValue("aB");
                        requireSpace(box, "aB", false);
                    }
                    String middle = "a" + space + "B";
                    box.setValue(middle);
                    requireSpace(box, middle, false);
                }
                box.setValue(SPACE_SAMPLE);
                saved.caps().setInt(null, 1);
                requireSpace(box, SPACE_SAMPLE, eligible);
                if (capsWarning(box) != passwordInput(box))
                    throw new IllegalStateException("Spacing warning changed Caps Lock indicator");
                form.setFocused(null);
                requireSpace(box, SPACE_SAMPLE, eligible);
                if (capsWarning(box)) throw new IllegalStateException("Caps Lock warning remained after focus moved");
                saved.caps().setInt(null, 0);
                saved.window().setBoolean(null, false);
                requireSpace(box, SPACE_SAMPLE, false);
                saved.window().setBoolean(null, true);
                box.setEditable(false);
                requireSpace(box, SPACE_SAMPLE, false);
                box.setEditable(true);
                requireSpace(box, SPACE_SAMPLE, eligible);
                box.setValue("");
                requireSpace(box, "", false);
            }
        } finally {
            saved.restore();
        }
    }

    private static void requireConfirmationError(Screen form, boolean mismatch) throws ReflectiveOperationException {
        // The one-factor device recovery page has no password comparison or visibleError method.
        if (form.getClass().getName().equals("com.securelogin.client.RecoveryScreen")) {
            var key = form.getClass().getDeclaredField("errorKey");
            key.setAccessible(true);
            if (mismatch || key.get(form) != null) throw new IllegalStateException("Unexpected recovery form error");
            return;
        }
        var method = form.getClass().getDeclaredMethod("visibleError");
        method.setAccessible(true);
        var message = (Component) method.invoke(form);
        if (mismatch ? message == null || !(message.getContents() instanceof TranslatableContents text)
                || !text.getKey().equals(MISMATCH_KEY) : message != null)
            throw new IllegalStateException("Unexpected password confirmation message");
    }

    private static void requireComparison(Screen form, List<EditBox> pair, String first, String second, boolean mismatch)
            throws ReflectiveOperationException {
        pair.forEach(EditBox::tick);
        requireConfirmationError(form, mismatch);
        requireSecret(pair.get(0), first, false, pair.get(0).active, false);
        requireSecret(pair.get(1), second, false, pair.get(1).active, false);
    }

    private static void enter(Screen form, int key) {
        if (Minecraft.getInstance().screen != form || !(form.getFocused() instanceof EditBox)
                || !form.keyPressed(key, 0, 0))
            throw new IllegalStateException("Form did not handle Enter from the focused field");
    }

    private static void moveByEnter(Screen form, List<EditBox> fields, int key, int target)
            throws ReflectiveOperationException {
        var values = fields.stream().map(EditBox::getValue).toList();
        enter(form, key);
        if (Minecraft.getInstance().screen != form || form.getFocused() != fields.get(target))
            throw new IllegalStateException("Unexpected Enter focus target");
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i).isFocused() != (i == target))
                throw new IllegalStateException("Inconsistent field focus after Enter");
            requireSecret(fields.get(i), values.get(i), false, true, false);
        }
    }

    private static void submitByEnter(Screen form, String button, List<String> values, int submitKey) {
        var fields = secretFields(form);
        if (fields.size() != values.size() || values.stream().anyMatch(String::isEmpty)
                || !hasButton(form, button) || fields.stream().anyMatch(box -> !box.getValue().isEmpty()))
            throw new IllegalStateException("Expected empty fixture form and all required inputs");
        boolean change = form instanceof com.securelogin.client.SecurityScreen;
        String quick = change ? clearQuickState(form) : null;
        form.setFocused(fields.get(0));
        try {
            for (int i = 0; i < fields.size(); i++) {
                var box = fields.get(i);
                box.setValue(values.get(i));
                requireSecret(box, values.get(i), false, true, false);
                if (i + 1 < fields.size()) moveByEnter(form, fields, i == 0 ? 257 : 335, i + 1);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to verify keyboard form entry");
        }
        if (change && !quick.equals(clearQuickState(form)))
            throw new IllegalStateException("Enter changed the passwordless option");
        observedFields = fields;
        submittedForm = form;
        enter(form, submitKey);
        if (Minecraft.getInstance().screen == form && hasButton(form, button))
            throw new IllegalStateException("Enter did not submit the completed form");
    }

    private record ValidationForm(SpaceFixture saved, java.lang.reflect.Field error,
                                  java.lang.reflect.Field submitted, boolean dismiss) {}

    private static void checkValidationFocus(Screen form, boolean dismiss) throws ReflectiveOperationException {
        var saved = SpaceFixture.save(form, true);
        var boxes = saved.boxes();
        boolean center = form instanceof com.securelogin.client.SecurityScreen;
        boolean reset = form.getClass().getName().equals("com.securelogin.client.PasswordResetScreen");
        var error = form.getClass().getDeclaredField(center || reset ? "error" : "errorKey");
        var submitted = form.getClass().getDeclaredField(center ? "sent" : "submitted");
        error.setAccessible(true);
        submitted.setAccessible(true);
        if (error.get(form) != null || submitted.getBoolean(form) || Minecraft.getInstance().getOverlay() != null)
            throw new IllegalStateException("Expected a blank unsubmitted test form");
        var probe = new ValidationForm(saved, error, submitted, dismiss);
        String shortPassword = "x".repeat(11), sample = "FixtureValue42", other = "fixtureValue42";
        String length = "securelogin.password_length", factor = "securelogin.recovery_invalid";
        try {
            saved.window().setBoolean(null, true);
            if (form instanceof LoginScreen && hasButton(form, "securelogin.login") && boxes.size() == 1) {
                rejectOnForm(probe, "securelogin.login", length, 0, shortPassword);
            } else if (form instanceof LoginScreen && hasButton(form, "securelogin.register") && boxes.size() == 3) {
                String key = "securelogin.register";
                rejectOnForm(probe, key, length, 0, shortPassword, shortPassword, "A".repeat(32));
                rejectOnForm(probe, key, MISMATCH_KEY, 1, sample, other, "A".repeat(32));
                rejectOnForm(probe, key, "securelogin.invite_invalid", 2, sample, sample, "bad");
            } else if (boxes.size() == 2 && (form instanceof LoginScreen || reset)) {
                String key = reset ? "securelogin.reset_save" : "securelogin.register";
                rejectOnForm(probe, key, length, 0, shortPassword, shortPassword);
                rejectOnForm(probe, key, MISMATCH_KEY, 1, sample, other);
            } else if (center && boxes.size() == 3) {
                String quick = clearQuickState(form);
                String key = "securelogin.center.submit", current = "FixtureCurrent42";
                rejectOnForm(probe, key, length, 0, shortPassword, sample, sample);
                rejectOnForm(probe, key, length, 1, current, shortPassword, shortPassword);
                rejectOnForm(probe, key, MISMATCH_KEY, 2, current, sample, other);
                if (!quick.equals(clearQuickState(form)))
                    throw new IllegalStateException("Failed validation changed the passwordless option");
            } else if (center && boxes.size() == 1 && centerView(form).action() == Center.Action.BEGIN_TOTP) {
                rejectOnForm(probe, "securelogin.center.confirm_totp", "securelogin.center.six", 0, "12345");
            } else if (reset && boxes.size() == 1) {
                rejectOnForm(probe, "securelogin.reset_verify", factor, 0, "12345");
            } else if (form.getClass().getName().equals("com.securelogin.client.RecoveryScreen") && boxes.size() == 1) {
                rejectOnForm(probe, "securelogin.authorize_device", factor, 0, "12345");
            } else throw new IllegalStateException("Unsupported validation focus test form");
        } finally {
            saved.restore();
            error.set(form, null); // Only this test's local validation errors were present.
        }
    }

    private static void rejectOnForm(ValidationForm probe, String key, String expectedError, int target, String... values)
            throws ReflectiveOperationException {
        Screen form = probe.saved().form();
        var fields = probe.saved().boxes();
        var button = form.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.visible && b.active && b.getMessage().equals(Component.translatable(key)))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing expected local validation button"));
        // A recovery-code field accepts either an authenticator code or a longer recovery code.
        int[] triggers = !probe.dismiss() ? new int[]{0, 257, 335}
                : expectedError.equals("securelogin.recovery_invalid") ? new int[]{0, 257} : new int[]{0};
        for (int trigger : triggers) {
            if (!probe.dismiss()) probe.error().set(form, null);
            for (int i = 0; i < fields.size(); i++) fields.get(i).setValue(values[i]);
            var other = fields.get((target + 1) % fields.size());
            form.setFocused(other);
            eye(other).onPress();
            for (int i = 0; i < fields.size(); i++)
                requireSecret(fields.get(i), values[i], fields.get(i) == other, true, false);
            if (trigger == 0) {
                double x = button.getX() + button.getWidth() / 2.0;
                double y = button.getY() + button.getHeight() / 2.0;
                boolean clicked = form.mouseClicked(x, y, 0);
                form.mouseReleased(x, y, 0);
                if (!clicked) throw new IllegalStateException("Submit button ignored test click");
            } else if (key.equals("securelogin.center.confirm_totp")) {
                // The TOTP field has no Enter shortcut. Use the actual keyboard-focused submit button.
                form.setFocused(button);
                if (!form.keyPressed(trigger, 0, 0)) throw new IllegalStateException("TOTP button ignored Enter");
            } else enter(form, trigger);
            Object problem = probe.error().get(form);
            String translation = problem instanceof Component c && c.getContents() instanceof TranslatableContents t
                    ? t.getKey() : problem instanceof String s ? s : null;
            if (Minecraft.getInstance().screen != form || probe.submitted().getBoolean(form) || !hasButton(form, key)
                    || !expectedError.equals(translation) || form.getFocused() != fields.get(target))
                throw new IllegalStateException("Local validation or focused control failed at field " + target + " trigger " + trigger);
            for (int i = 0; i < fields.size(); i++) {
                var box = fields.get(i);
                if (box.isFocused() != (i == target))
                    throw new IllegalStateException("Inconsistent input focus after local rejection");
                requireSecret(box, values[i], false, true, false);
            }
            if (probe.dismiss()) checkDismissal(probe, key, expectedError, target, trigger);
        }
    }

    private static void checkDismissal(ValidationForm probe, String button, String error, int target, int trigger)
            throws ReflectiveOperationException {
        var fields = probe.saved().boxes();
        boolean change = button.equals("securelogin.center.submit");
        switch (error) {
            case "securelogin.password_length" -> {
                editAndExpect(probe, button, target, "x".repeat(129), error);
                editAndExpect(probe, button, target, "x".repeat(10), error);
                if (change) {
                    // Both fields use the same translation. Fixing the other one must not retire this error.
                    int unrelated = target == 0 ? 1 : 0;
                    String original = fields.get(unrelated).getValue();
                    editAndExpect(probe, button, unrelated, "short", error);
                    editAndExpect(probe, button, unrelated, original, error);
                }
                String corrected = "x".repeat(12);
                if (fields.size() > 1 && (!change || target == 1))
                    editAndExpect(probe, button, target + 1, corrected, error);
                editAndExpect(probe, button, target, corrected, null);
            }
            case MISMATCH_KEY -> {
                String match = fields.get(target - 1).getValue();
                editAndExpect(probe, button, target, "Z".repeat(match.length()), error);
                editAndExpect(probe, button, target, match, null);
            }
            case "securelogin.invite_invalid" -> {
                editAndExpect(probe, button, target, "A".repeat(31), error);
                editAndExpect(probe, button, 0, "EditedSample42", error);
                editAndExpect(probe, button, 1, "EditedSample42", error);
                editAndExpect(probe, button, target, "B".repeat(32), null);
            }
            case "securelogin.center.six", "securelogin.recovery_invalid" -> {
                editAndExpect(probe, button, target, "12345a", error);
                editAndExpect(probe, button, target, "A".repeat(21), error);
                editAndExpect(probe, button, target, trigger == 0 ? "123456" : "A".repeat(22), null);
            }
            default -> throw new IllegalStateException("Unsupported local validation error");
        }
    }

    private static void editAndExpect(ValidationForm probe, String button, int index, String replacement, String expected)
            throws ReflectiveOperationException {
        Screen form = probe.saved().form();
        var boxes = probe.saved().boxes();
        var before = boxes.stream().map(EditBox::getValue).toList();
        var box = boxes.get(index);
        form.setFocused(box);
        box.moveCursorToEnd();
        box.setHighlightPos(0);
        box.insertText(replacement);
        boxes.forEach(EditBox::tick);
        if (Minecraft.getInstance().screen != form || form.getFocused() != box || probe.submitted().getBoolean(form)
                || !hasButton(form, button))
            throw new IllegalStateException("Editing a local error shifted focus or retried submission");
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.get(i).isFocused() != (index == i)) throw new IllegalStateException("Unexpected edit focus");
            requireSecret(boxes.get(i), index == i ? replacement : before.get(i), false, true, false);
        }
        Object stored = probe.error().get(form);
        Object visible = stored;
        if (!form.getClass().getName().equals("com.securelogin.client.RecoveryScreen")) {
            var method = form.getClass().getDeclaredMethod("visibleError");
            method.setAccessible(true);
            visible = method.invoke(form);
        }
        String key = visible instanceof Component c && c.getContents() instanceof TranslatableContents t
                ? t.getKey() : visible instanceof String s ? s : null;
        if (expected == null ? stored != null || visible != null : !expected.equals(key))
            throw new IllegalStateException("Unexpected validation message after editing field " + index);
    }

    private static void checkEnterNavigation(Screen form) throws ReflectiveOperationException {
        var saved = SpaceFixture.save(form, true);
        var fields = saved.boxes();
        var pair = fields.stream().filter(box -> newPasswordInput(form, box)).toList();
        boolean change = form instanceof com.securelogin.client.SecurityScreen;
        if (pair.size() != 2 || fields.size() > 3 || (change && fields.size() != 3))
            throw new IllegalStateException("Expected an empty password creation form");
        String quick = change ? clearQuickState(form) : null;
        String current = "FixtureCurrent42", sample = "FixtureValue42", different = "fixtureValue42";
        int last = fields.size() - 1;
        var first = fields.get(0);
        try {
            saved.window().setBoolean(null, true);
            requireConfirmationError(form, false);
            form.setFocused(first);
            moveByEnter(form, fields, 257, 0);
            moveByEnter(form, fields, 335, 0);
            for (int i = 0; i < last; i++) {
                var box = fields.get(i);
                String value = i == 0 && change ? current : sample;
                box.setValue(value);
                eye(box).onPress();
                requireSecret(box, value, true, true, false);
                moveByEnter(form, fields, i == 0 ? 257 : 335, i + 1);
            }
            moveByEnter(form, fields, 335, last);
            if (last == 2) {
                form.setFocused(first);
                moveByEnter(form, fields, 257, last); // Skip the completed middle field.
            }
            first.setValue("");
            fields.get(last).setValue(fields.get(last) == pair.get(1) ? different : "A".repeat(32));
            moveByEnter(form, fields, 335, 0); // Wrap back to the first missing value.
            first.setValue(change ? current : sample);
            pair.get(1).setValue(different);
            form.setFocused(fields.get(last));
            eye(fields.get(last)).onPress();
            enter(form, 335);
            if (Minecraft.getInstance().screen != form || fields.stream().anyMatch(box -> !box.active)
                    || form.getFocused() != pair.get(1) || !pair.get(1).isFocused()
                    || !hasButton(form, change ? "securelogin.center.submit"
                    : form instanceof LoginScreen ? "securelogin.register" : "securelogin.reset_save"))
                throw new IllegalStateException("Enter accepted a mismatched password or locked the form");
            requireComparison(form, pair, sample, different, true);
            if (change) {
                requireSecret(first, current, false, true, false);
                if (!quick.equals(clearQuickState(form)))
                    throw new IllegalStateException("Navigation changed the passwordless option");
            } else if (last == 2) requireSecret(fields.get(last), "A".repeat(32), false, true, false);
            pair.get(1).setValue(sample);
            requireComparison(form, pair, sample, sample, false);
        } finally {
            saved.restore();
        }
    }

    private static void checkConfirmation(Minecraft mc, boolean submit) throws ReflectiveOperationException {
        Screen form = mc.screen;
        var saved = SpaceFixture.save(form, true);
        var pair = saved.boxes().stream().filter(b -> newPasswordInput(form, b)).toList();
        try {
            saved.window().setBoolean(null, true);
            requireConfirmationError(form, false);
            if (submit && (!(form instanceof LoginScreen) || mc.level != null || mc.player != null
                    || mc.getOverlay() != null || !form.getTitle().equals(Component.translatable("securelogin.register"))
                    || !hasButton(form, "securelogin.register") || saved.boxes().size() != 2 || pair.size() != 2))
                throw new IllegalStateException("Expected isolated registration with two password fields");
            if (pair.isEmpty()) {
                for (var box : saved.boxes()) {
                    form.setFocused(box);
                    box.setValue(SAMPLE_INPUT);
                    box.tick();
                    requireConfirmationError(form, false);
                    form.setFocused(null);
                    requireConfirmationError(form, false);
                    requireSecret(box, SAMPLE_INPUT, false, true, false);
                }
                return;
            }
            if (pair.size() != 2) throw new IllegalStateException("Expected a password and its confirmation");
            var first = pair.get(0);
            var second = pair.get(1);
            String sample = "FixtureValue42", different = "fixtureValue42";
            form.setFocused(second);
            first.setValue(sample);
            requireComparison(form, pair, sample, "", false);
            if (submit) {
                second.setValue(different);
                requireComparison(form, pair, sample, different, true);
                press(form, "securelogin.register");
                var submitted = LoginScreen.class.getDeclaredField("submitted");
                submitted.setAccessible(true);
                if (mc.screen != form || submitted.getBoolean(form) || !hasButton(form, "securelogin.register")
                        || !first.active || !second.active)
                    throw new IllegalStateException("Mismatched registration accepted or locked the form");
                requireComparison(form, pair, sample, different, true);
                second.setValue(sample);
                requireComparison(form, pair, sample, sample, false);
                return;
            }
            second.setValue("Fixture");
            requireComparison(form, pair, sample, "Fixture", false);
            form.setFocused(first);
            requireComparison(form, pair, sample, "Fixture", true);
            first.setValue("");
            requireComparison(form, pair, "", "Fixture", false);
            first.setValue(sample);
            form.setFocused(second);
            second.setValue(different);
            requireComparison(form, pair, sample, different, true);
            saved.window().setBoolean(null, false);
            requireComparison(form, pair, sample, different, false);
            saved.window().setBoolean(null, true);
            requireComparison(form, pair, sample, different, true);
            for (var box : pair) {
                box.setEditable(false);
                requireComparison(form, pair, sample, different, false);
                box.setEditable(true);
                requireComparison(form, pair, sample, different, true);
            }
            second.setValue(sample + " ");
            requireComparison(form, pair, sample, sample + " ", true);
            second.setValue(sample);
            requireComparison(form, pair, sample, sample, false);
            form.setFocused(first);
            first.setValue(" " + sample);
            requireComparison(form, pair, " " + sample, sample, true);
            first.setValue(sample);
            requireComparison(form, pair, sample, sample, false);
        } finally {
            saved.restore();
        }
    }

    private static void requireLength(EditBox box, String sample, boolean expected) throws ReflectiveOperationException {
        box.tick();
        var method = box.getClass().getDeclaredMethod("lengthStatus");
        method.setAccessible(true);
        var status = method.invoke(box);
        if (!sample.equals(box.getValue()) || (status != null) != expected)
            throw new IllegalStateException("Unexpected password length display or changed input");
        if (box.visible) requireSecret(box, sample, false, box.active, secretField(box, "rejected").getBoolean(box));
        if (status == null) return;
        var count = status.getClass().getDeclaredMethod("count");
        var state = status.getClass().getDeclaredMethod("state");
        count.setAccessible(true);
        state.setAccessible(true);
        int points = sample.codePointCount(0, sample.length());
        String category = points < 12 ? "TOO_SHORT" : points > 128 ? "TOO_LONG" : "IN_RANGE";
        if ((int) count.invoke(status) != points || !category.equals(((Enum<?>) state.invoke(status)).name()))
            throw new IllegalStateException("Unexpected code point count or length category");
    }

    private static Object codeProperty(Object status, String name) throws ReflectiveOperationException {
        var method = status.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(status);
    }

    private static void requireCodeLength(EditBox box, String sample, int target) throws ReflectiveOperationException {
        box.tick();
        Object status = codeProperty(box, "codeLengthStatus");
        boolean expected = target != 0 && !sample.isEmpty();
        if (!box.getValue().equals(sample) || (status != null) != expected)
            throw new IllegalStateException("Unexpected code length display or transformed input");
        if (box.visible) requireSecret(box, sample, false, box.active, secretField(box, "rejected").getBoolean(box));
        if (!expected) return;
        int count = sample.codePointCount(0, sample.length());
        boolean dual = target == 22 && count <= 6;
        String label = (dual ? count + "/6 · " : "") + count + "/" + target;
        if ((int) codeProperty(status, "count") != count || (int) codeProperty(status, "target") != target
                || (boolean) codeProperty(status, "dual") != dual || !label.equals(codeProperty(status, "label"))
                || (boolean) codeProperty(status, "complete") != (count == target || dual && count == 6)
                || (boolean) codeProperty(status, "tooLong") != (count > target))
            throw new IllegalStateException("Unexpected code length, label or completion state");
    }

    // Infer the purpose from the displayed control, independently of the production hint key.
    private static int codeTarget(EditBox box) {
        return passwordInput(box) ? 0 : switch (((TranslatableContents) box.getMessage().getContents()).getKey()) {
            case "securelogin.center.six" -> 6;
            case "securelogin.recovery_code" -> 22;
            case "securelogin.invite_required_label", "securelogin.binding_token" -> 32;
            default -> throw new IllegalStateException("Unknown code entry label");
        };
    }

    private static void insertSample(EditBox box, String sample) {
        box.moveCursorToEnd();
        box.setHighlightPos(0);
        box.insertText(sample);
    }

    private static void requireCodeFormat(ValidationForm probe, EditBox box, String value, int target,
                                          String expected, int position, boolean rejected) throws ReflectiveOperationException {
        requireCodeFormat(probe, box, value, target, expected, position, 0, rejected);
    }

    private static void requireCodeFormat(ValidationForm probe, EditBox box, String value, int target,
                                          String expected, int position, int remaining, boolean rejected)
            throws ReflectiveOperationException {
        Screen form = probe.saved().form();
        requireCodeLength(box, value, rejected ? 0 : target);
        Object warning = codeProperty(box, "codeFormatWarning");
        String name = warning == null ? null : ((Enum<?>) warning).name();
        if (!java.util.Objects.equals(expected, name) || (boolean) codeProperty(box, "rejectedInput") != rejected)
            throw new IllegalStateException("Unexpected code formatting or rejection state");
        if ((int) codeProperty(box, "codeFormatPosition") != (target == 0 ? 0 : position))
            throw new IllegalStateException("Unexpected code point position for code warning");
        if ((int) codeProperty(box, "codeFormatRemaining") != (target == 0 ? 0 : remaining))
            throw new IllegalStateException("Unexpected number of additional code warnings");
        Object error = probe.error().get(form);
        String key = error instanceof Component c && c.getContents() instanceof TranslatableContents text
                ? text.getKey() : error instanceof String s ? s : null;
        if (rejected ? !"securelogin.input_rejected".equals(key) : error != null)
            throw new IllegalStateException("Unexpected local validation state after editing");
        if (Minecraft.getInstance().screen != form || probe.submitted().getBoolean(form)
                || form.getFocused() != box || (box.active && box.visible && !box.isFocused()))
            throw new IllegalStateException("Editing changed focus or submitted a credential");
    }

    private static KeyMapping warningKey() {
        var matches = java.util.Arrays.stream(Minecraft.getInstance().options.keyMappings)
                .filter(k -> k.getName().equals("key.securelogin.select_warning")).toList();
        if (matches.size() != 1) throw new IllegalStateException("Expected one warning binding");
        var key = matches.get(0);
        if (key.getKeyConflictContext() != KeyConflictContext.GUI
                || !key.getCategory().equals("key.categories.securelogin")
                || key.getDefaultKey().getValue() != GLFW.GLFW_KEY_F6 || key.getDefaultKeyModifier() != KeyModifier.NONE)
            throw new IllegalStateException("Invalid warning key registration");
        return key;
    }

    private record WarningBinding(KeyMapping mapping, InputConstants.Key key, KeyModifier modifier,
                                  IKeyConflictContext context) implements AutoCloseable {
        WarningBinding(KeyMapping mapping) {
            this(mapping, mapping.getKey(), mapping.getKeyModifier(), mapping.getKeyConflictContext());
        }
        void bind(int code, KeyModifier modifier) {
            var input = code < 0 ? InputConstants.UNKNOWN : InputConstants.Type.KEYSYM.getOrCreate(code);
            mapping.setKeyModifierAndCode(modifier, input);
            KeyMapping.resetMapping();
            if (!input.equals(mapping.getKey()) || modifier != mapping.getKeyModifier())
                throw new IllegalStateException("Fixture could not rebind key");
        }
        @Override public void close() {
            mapping.setKeyConflictContext(context);
            mapping.setKeyModifierAndCode(modifier, key);
            KeyMapping.resetMapping();
        }
    }

    private static void restoreCaptureBinding() {
        if (captureBinding != null) {
            captureBinding.close();
            captureBinding = null;
        }
    }

    private static Button bindingButton(Screen screen, Component label) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.getMessage().equals(label)).findFirst().orElseThrow();
    }

    private static void shortcutOptions(Minecraft mc, String command) {
        if (!Boolean.getBoolean("slfixture.shortcutPersistence") || !(mc.screen instanceof TitleScreen title)
                || mc.level != null || mc.player != null)
            throw new IllegalStateException("Options persistence requires the isolated title-screen fixture");
        var key = warningKey();
        var center = java.util.Arrays.stream(mc.options.keyMappings)
                .filter(k -> k.getName().equals("key.securelogin.security_center")).findFirst().orElseThrow();
        if (!center.isDefault() || center.getKey().getValue() != GLFW.GLFW_KEY_K
                || center.getKeyConflictContext() != KeyConflictContext.IN_GAME)
            throw new IllegalStateException("Security center binding changed");
        int expected = command.endsWith("-f8") ? GLFW.GLFW_KEY_F8
                : command.endsWith("-off") ? GLFW.GLFW_KEY_UNKNOWN : GLFW.GLFW_KEY_F6;
        if (command.equals("shortcut-new-session")) {
            var menu = new KeyBindsScreen(title, mc.options);
            mc.setScreen(menu);
            if (bindingButton(menu, Component.translatable("securelogin.bind_undo")).active)
                throw new IllegalStateException("Recommendation history survived restart");
            menu.onClose();
            return;
        }
        if (command.equals("shortcut-menu") || command.startsWith("shortcut-save-")) {
            var menu = new KeyBindsScreen(title, mc.options);
            mc.setScreen(menu);
            if (command.equals("shortcut-menu")) {
                var list = menu.children().stream().filter(KeyBindsList.class::isInstance)
                        .map(KeyBindsList.class::cast).findFirst().orElseThrow();
                String previousCategory = null;
                int row = 0;
                for (var item : java.util.Arrays.stream(mc.options.keyMappings).sorted().toList()) {
                    if (!item.getCategory().equals(previousCategory)) {
                        previousCategory = item.getCategory();
                        row++;
                    }
                    if (item == key) break;
                    row++;
                }
                list.setScrollAmount(row * 20.0 - (menu.height - 52) / 2.0);
                captureBindingsMenu = menu;
                return;
            }
            boolean undo = command.equals("shortcut-save-undo-f8");
            if (command.equals("shortcut-save-recommend") || undo) {
                var original = key.getKey();
                if (undo ? original.getValue() != GLFW.GLFW_KEY_F8 : !key.isUnbound())
                    throw new IllegalStateException("Unexpected key before suggesting F6");
                bindingButton(menu, Component.translatable("securelogin.bind_suggest")).onPress();
                if (!(mc.screen instanceof net.minecraft.client.gui.screens.ConfirmScreen review) || !key.getKey().equals(original))
                    throw new IllegalStateException("Recommendation must wait for confirmation");
                var apply = Component.translatable("securelogin.bind_apply",
                        InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F6).getDisplayName());
                bindingButton(review, apply).onPress();
                if (mc.screen != menu || !key.isDefault())
                    throw new IllegalStateException("Confirmed suggestion was not applied");
                if (undo) {
                    menu.onClose();
                    menu = new KeyBindsScreen(title, mc.options);
                    mc.setScreen(menu);
                    var revert = bindingButton(menu, Component.translatable("securelogin.bind_undo"));
                    if (!revert.active) throw new IllegalStateException("Reopening controls lost the undo");
                    revert.onPress();
                    if (!(mc.screen instanceof net.minecraft.client.gui.screens.ConfirmScreen confirm) || !key.isDefault())
                        throw new IllegalStateException("Undo must wait for confirmation");
                    bindingButton(confirm, Component.translatable("securelogin.undo_apply", original.getDisplayName())).onPress();
                }
            } else if (expected == GLFW.GLFW_KEY_F6) {
                key.setToDefault();
                KeyMapping.resetMapping();
            } else {
                menu.selectedKey = key;
                int press = expected < 0 ? GLFW.GLFW_KEY_ESCAPE : expected;
                if (!menu.keyPressed(press, 0, 0) || menu.selectedKey != null)
                    throw new IllegalStateException("Controls screen did not apply the binding");
            }
            menu.onClose();
            mc.options.save();
        }
        if (key.getKey().getValue() != expected || key.getKeyModifier() != KeyModifier.NONE
                || key.isUnbound() != (expected < 0) || key.isDefault() != (expected == GLFW.GLFW_KEY_F6)
                || !center.isDefault() || mc.screen != title)
            throw new IllegalStateException("Unexpected persisted binding");
    }

    private static void ignoreWarningShortcut(Screen form, EditBox box, int modifiers)
            throws ReflectiveOperationException {
        ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F6, modifiers);
    }

    private static void ignoreWarningShortcut(Screen form, EditBox box, int key, int modifiers)
            throws ReflectiveOperationException {
        var focus = form.getFocused();
        String value = box.getValue(), selected = box.getHighlighted();
        int cursor = box.getCursorPosition();
        boolean rejected = (boolean) codeProperty(box, "rejectedInput");
        // The parent screen may handle this key for its own reasons, so inspect the field itself.
        form.keyPressed(key, 0, modifiers);
        if (form.getFocused() != focus || !value.equals(box.getValue()) || !selected.equals(box.getHighlighted())
                || cursor != box.getCursorPosition() || rejected != (boolean) codeProperty(box, "rejectedInput"))
            throw new IllegalStateException("Ignored shortcut unexpectedly affected this field");
        requireUnsubmitted(form);
    }

    private static void selectByShortcut(Screen form, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        for (int modifiers : new int[]{0, 0, GLFW.GLFW_MOD_CAPS_LOCK | GLFW.GLFW_MOD_NUM_LOCK}) {
            if (!form.keyPressed(warningKey().getKey().getValue(), 0, modifiers))
                throw new IllegalStateException("Shortcut did not handle a focused credential warning");
            requireSelection(form, box, sample);
            requireCodeSample(form, box, sample);
        }
    }

    private static void checkWarningShortcut(Screen form, EditBox box, int target)
            throws ReflectiveOperationException {
        String multi = target == 32 ? "invite-multi" : target == 22 ? "factor-multi" : "otp-multi";
        var first = CodeSample.forAction(multi, 0);
        insertSample(box, first.value());
        if (target == 0) {
            ignoreWarningShortcut(form, box, 0);
            try (var binding = new WarningBinding(warningKey())) {
                binding.bind(GLFW.GLFW_KEY_F8, KeyModifier.NONE);
                ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, 0);
            }
            requireSecret(box, first.value(), false, true, false);
            return;
        }
        checkBindings(form, box, first);
        checkShortcutConflicts(form, box, first);
        checkShortcutRecommendations(form, box, first);
        for (int modifier : new int[]{ GLFW.GLFW_MOD_SHIFT, GLFW.GLFW_MOD_CONTROL,
                GLFW.GLFW_MOD_ALT, GLFW.GLFW_MOD_SUPER }) {
            ignoreWarningShortcut(form, box, modifier);
        }
        form.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
        if (form.getFocused() == box || box.isFocused() || !box.getHighlighted().isEmpty())
            throw new IllegalStateException("Tab no longer leaves the credential field");
        ignoreWarningShortcut(form, box, 0);
        form.setFocused(box);
        requireCodeSample(form, box, first);
        eye(box).onPress();
        requireSecret(box, first.value(), true, true, false);
        // Resolve all three warnings via the actual screen, without relying on a new render between edits.
        for (int corrected = 0; corrected < 3; corrected++) {
            selectByShortcut(form, box, CodeSample.forAction(multi, corrected));
            if (!form.charTyped('1', 0)) throw new IllegalStateException("F6 replacement ignored");
            requireCodeSample(form, box, CodeSample.forAction(multi, corrected + 1));
        }
        ignoreWarningShortcut(form, box, 0);
        var supplementary = CodeSample.forAction(multi.replace("-multi", "-supplementary"), 0);
        insertSample(box, supplementary.value());
        selectByShortcut(form, box, supplementary);
        if (!form.charTyped('1', 0)) throw new IllegalStateException("F6 supplementary replacement ignored");
        requireCodeSample(form, box, new CodeSample(supplementary.value().replace("\udb40\udd00", "1"),
                null, 0, false));
        LogUtils.getLogger().info("SLTEST F6 selection and corrections passed on {}", form.getClass().getSimpleName());
    }

    private static void checkBindings(Screen form, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        var options = Minecraft.getInstance().options;
        try (var binding = new WarningBinding(warningKey())) {
            if (!binding.mapping().isDefault()) throw new IllegalStateException("Expected default F6");
            for (int code : new int[]{GLFW.GLFW_KEY_F4, GLFW.GLFW_KEY_F5, GLFW.GLFW_KEY_F7,
                    GLFW.GLFW_KEY_F9, GLFW.GLFW_KEY_F10, GLFW.GLFW_KEY_F12, GLFW.GLFW_KEY_F8}) {
                binding.bind(code, KeyModifier.NONE);
                requireCodeSample(form, box, sample);
                ignoreWarningShortcut(form, box, 0);
                ignoreWarningShortcut(form, box, code, GLFW.GLFW_MOD_SHIFT);
                selectByShortcut(form, box, sample);
                box.setCursorPosition(sample.value().length());
                box.setHighlightPos(sample.value().length());
            }
            for (var reserved : List.of(options.keyScreenshot, options.keyFullscreen)) {
                try (var original = new WarningBinding(reserved)) {
                    original.bind(GLFW.GLFW_KEY_F8, KeyModifier.NONE);
                    requireCodeSample(form, box, sample);
                    ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, 0);
                }
            }
            binding.bind(GLFW.GLFW_KEY_UNKNOWN, KeyModifier.NONE);
            requireCodeSample(form, box, sample);
            ignoreWarningShortcut(form, box, 0);
            ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, 0);
            binding.bind(GLFW.GLFW_KEY_F8, KeyModifier.CONTROL);
            requireCodeSample(form, box, sample);
            ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, 0);
            ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, GLFW.GLFW_MOD_CONTROL);
            binding.bind(GLFW.GLFW_KEY_TAB, KeyModifier.NONE);
            requireCodeSample(form, box, sample);
            form.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
            if (form.getFocused() == box || box.isFocused() || !box.getHighlighted().isEmpty())
                throw new IllegalStateException("Unsupported binding consumed Tab navigation");
            form.setFocused(box);
            binding.bind(GLFW.GLFW_KEY_A, KeyModifier.NONE);
            requireCodeSample(form, box, sample);
            ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_A, 0);
            if (!form.charTyped('a', 0) || !box.getValue().equals(sample.value() + "a"))
                throw new IllegalStateException("Unsupported binding blocked ordinary typing");
            insertSample(box, sample.value());
            binding.mapping().setToDefault();
            KeyMapping.resetMapping();
            if (!binding.mapping().isDefault()) throw new IllegalStateException("F6 reset failed");
            requireCodeSample(form, box, sample);
            ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, 0);
            selectByShortcut(form, box, sample);
            box.setCursorPosition(sample.value().length());
            box.setHighlightPos(sample.value().length());
        }
        LogUtils.getLogger().info("SLTEST GUI rebind, reserved shortcuts, unbind and reset passed");
    }

    // A one-way context conflict exercises Forge's reverse check independently of screen activation.
    private record TestKeyContext(boolean active, boolean overlapsGui) implements IKeyConflictContext {
        @Override public boolean isActive() { return active; }
        @Override public boolean conflicts(IKeyConflictContext other) {
            return overlapsGui && other == KeyConflictContext.GUI;
        }
    }

    private static final String OTHER_THAN_F6 = "F4 / F5 / F7 / F8 / F9 / F10 / F12";
    private static final String OTHER_THAN_F8 = "F4 / F5 / F6 / F7 / F9 / F10 / F12";

    private static String recommendation(String available) {
        return available.isEmpty() ? Component.translatable("securelogin.code_select_none").getString()
                : Component.translatable("securelogin.code_select_available", available).getString();
    }

    private static String singleConflictAlternatives() {
        return switch (warningKey().getKey().getValue()) {
            case GLFW.GLFW_KEY_F6 -> OTHER_THAN_F6;
            case GLFW.GLFW_KEY_F8 -> OTHER_THAN_F8;
            default -> throw new IllegalStateException("Unexpected current key for the single-conflict fixture");
        };
    }

    private static String occupiedHint(String available, KeyMapping... expected) {
        var keys = java.util.Arrays.asList(Minecraft.getInstance().options.keyMappings);
        var first = java.util.Arrays.stream(expected).min(java.util.Comparator.comparingInt(keys::indexOf)).orElseThrow();
        var action = Component.translatable(first.getName());
        var key = warningKey().getKey().getDisplayName();
        Component hint = expected.length == 1
                ? Component.translatable("securelogin.code_select_taken", key, action)
                : Component.translatable("securelogin.code_select_taken_more", key, action,
                        Integer.toString(expected.length - 1));
        return hint.getString() + "\n" + Component.translatable("securelogin.source_game").getString()
                + "\n" + recommendation(available) + "\n"
                + Component.translatable("securelogin.code_select_settings").getString();
    }

    private static String globalHint(String available) {
        var options = Minecraft.getInstance().options;
        var key = warningKey().getKey();
        var action = key.equals(options.keyScreenshot.getKey()) ? options.keyScreenshot : options.keyFullscreen;
        // These scenarios borrow either the forward or the backward action for a second conflict.
        boolean another = key.equals(options.keyUp.getKey()) || key.equals(options.keyDown.getKey());
        var name = Component.translatable(action.getName());
        var detail = another
                ? Component.translatable("securelogin.owner_more", name, 1, key.getDisplayName())
                : Component.translatable("securelogin.owner_action", name, key.getDisplayName());
        return Component.translatable("securelogin.code_select_conflict").getString()
                + "\n" + detail.getString() + "\n" + Component.translatable("securelogin.source_game").getString()
                + "\n" + recommendation(available);
    }

    private static void requireOccupied(Screen form, EditBox box, CodeSample sample, KeyMapping... expected)
            throws ReflectiveOperationException {
        String hint = occupiedHint(singleConflictAlternatives(), expected);
        requireCodeSample(form, box, sample, hint);
        ignoreWarningShortcut(form, box, warningKey().getKey().getValue(), 0);
        requireCodeSample(form, box, sample, hint);
    }

    private static void requireShortcutAvailable(Screen form, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        requireCodeSample(form, box, sample);
        selectByShortcut(form, box, sample);
        box.setCursorPosition(sample.value().length());
        box.setHighlightPos(sample.value().length());
    }

    private static void checkShortcutConflicts(Screen form, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        var options = Minecraft.getInstance().options;
        var forward = options.keyUp;
        var back = options.keyDown;
        // Borrow existing mappings so both registration order and all original binding state survive.
        try (var first = new WarningBinding(forward); var second = new WarningBinding(back);
             var shortcut = new WarningBinding(warningKey())) {
            forward.setKeyConflictContext(KeyConflictContext.GUI);
            first.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            requireOccupied(form, box, sample, forward);
            back.setKeyConflictContext(KeyConflictContext.UNIVERSAL);
            second.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            requireOccupied(form, box, sample, forward, back);
            first.bind(GLFW.GLFW_KEY_UNKNOWN, KeyModifier.NONE);
            requireOccupied(form, box, sample, back);
            second.bind(GLFW.GLFW_KEY_F8, KeyModifier.NONE);
            requireShortcutAvailable(form, box, sample);
            shortcut.bind(GLFW.GLFW_KEY_F8, KeyModifier.NONE);
            requireOccupied(form, box, sample, back);
            for (var global : List.of(options.keyScreenshot, options.keyFullscreen)) {
                try (var saved = new WarningBinding(global)) {
                    saved.bind(GLFW.GLFW_KEY_F8, KeyModifier.NONE);
                    // A global shortcut takes priority even when another mapping also uses this key.
                    requireCodeSample(form, box, sample);
                    ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, 0);
                }
                requireOccupied(form, box, sample, back);
            }
            shortcut.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            requireShortcutAvailable(form, box, sample);
            second.bind(GLFW.GLFW_KEY_UNKNOWN, KeyModifier.NONE);
            forward.setKeyConflictContext(KeyConflictContext.IN_GAME);
            first.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            requireShortcutAvailable(form, box, sample);
            forward.setKeyConflictContext(KeyConflictContext.GUI);
            first.bind(GLFW.GLFW_KEY_F6, KeyModifier.CONTROL);
            requireShortcutAvailable(form, box, sample);
            first.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            forward.setKeyConflictContext(new TestKeyContext(false, true));
            requireShortcutAvailable(form, box, sample);
            forward.setKeyConflictContext(new TestKeyContext(true, false));
            requireShortcutAvailable(form, box, sample);
            forward.setKeyConflictContext(new TestKeyContext(true, true));
            requireOccupied(form, box, sample, forward);
        }
        requireShortcutAvailable(form, box, sample);
        LogUtils.getLogger().info("SLTEST GUI shortcut conflicts passed");
    }

    private static void requireAlternatives(Screen form, EditBox box, CodeSample sample, String available)
            throws ReflectiveOperationException {
        var current = warningKey();
        if (!current.isDefault() || current.getKey().getValue() != GLFW.GLFW_KEY_F6)
            throw new IllegalStateException("A recommendation changed the configured key");
        String hint = occupiedHint(available, Minecraft.getInstance().options.keyUp);
        requireCodeSample(form, box, sample, hint);
        ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F6, 0);
        // A suggested key is informational only, even if it is the sole remaining candidate.
        ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F5, 0);
        requireCodeSample(form, box, sample, hint);
    }

    private static void checkShortcutRecommendations(Screen form, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        var options = Minecraft.getInstance().options;
        try (var current = new WarningBinding(options.keyUp); var f4 = new WarningBinding(options.keyRight);
             var f5 = new WarningBinding(options.keyLeft); var f7 = new WarningBinding(options.keyJump);
             var f8 = new WarningBinding(options.keyDown); var f9 = new WarningBinding(options.keyShift);
             var screenshot = new WarningBinding(options.keyScreenshot);
             var fullscreen = new WarningBinding(options.keyFullscreen)) {
            current.mapping().setKeyConflictContext(KeyConflictContext.GUI);
            current.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            requireAlternatives(form, box, sample, OTHER_THAN_F6);
            // Vanilla perspective switching also uses F5, but only in-game.
            f5.mapping().setKeyConflictContext(KeyConflictContext.GUI);
            f5.bind(GLFW.GLFW_KEY_F5, KeyModifier.NONE);
            requireAlternatives(form, box, sample, "F4 / F7 / F8 / F9 / F10 / F12");
            f8.mapping().setKeyConflictContext(KeyConflictContext.UNIVERSAL);
            f8.bind(GLFW.GLFW_KEY_F8, KeyModifier.NONE);
            screenshot.bind(GLFW.GLFW_KEY_F10, KeyModifier.NONE);
            fullscreen.bind(GLFW.GLFW_KEY_F12, KeyModifier.NONE);
            requireAlternatives(form, box, sample, "F4 / F7 / F9");
            f4.mapping().setKeyConflictContext(new TestKeyContext(true, true));
            f4.bind(GLFW.GLFW_KEY_F4, KeyModifier.NONE);
            f7.mapping().setKeyConflictContext(KeyConflictContext.GUI);
            f7.bind(GLFW.GLFW_KEY_F7, KeyModifier.NONE);
            f9.mapping().setKeyConflictContext(KeyConflictContext.GUI);
            f9.bind(GLFW.GLFW_KEY_F9, KeyModifier.NONE);
            requireAlternatives(form, box, sample, "");
            f5.mapping().setKeyConflictContext(KeyConflictContext.IN_GAME);
            requireAlternatives(form, box, sample, "F5");
            f4.mapping().setKeyConflictContext(new TestKeyContext(false, true));
            f7.bind(GLFW.GLFW_KEY_F7, KeyModifier.CONTROL);
            f9.mapping().setKeyConflictContext(new TestKeyContext(true, false));
            requireAlternatives(form, box, sample, "F4 / F5 / F7 / F9");
            f8.bind(GLFW.GLFW_KEY_UNKNOWN, KeyModifier.NONE);
            screenshot.bind(GLFW.GLFW_KEY_F10, KeyModifier.SHIFT);
            fullscreen.bind(GLFW.GLFW_KEY_UNKNOWN, KeyModifier.NONE);
            requireAlternatives(form, box, sample, OTHER_THAN_F6);
            // Global shortcut explanations take precedence and retain their own recommendations.
            screenshot.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            fullscreen.bind(GLFW.GLFW_KEY_F4, KeyModifier.NONE);
            String global = globalHint("F5 / F7 / F8 / F9 / F10 / F12");
            requireCodeSample(form, box, sample, global);
            ignoreWarningShortcut(form, box, 0);
        }
        requireShortcutAvailable(form, box, sample);
        LogUtils.getLogger().info("SLTEST GUI shortcut recommendations passed");
    }

    private static void checkCodeFormats(Screen form) throws ReflectiveOperationException {
        var saved = SpaceFixture.save(form, true);
        boolean center = form instanceof com.securelogin.client.SecurityScreen;
        boolean reset = form.getClass().getName().equals("com.securelogin.client.PasswordResetScreen");
        var error = form.getClass().getDeclaredField(center || reset ? "error" : "errorKey");
        var submitted = form.getClass().getDeclaredField(center ? "sent" : "submitted");
        error.setAccessible(true);
        submitted.setAccessible(true);
        if (error.get(form) != null || submitted.getBoolean(form)) throw new IllegalStateException("Expected clean form");
        var probe = new ValidationForm(saved, error, submitted, false);
        if (!warningKey().isDefault()) throw new IllegalStateException("Expected default binding before checking code formats");
        try {
            saved.window().setBoolean(null, true);
            for (var box : saved.boxes()) {
                form.setFocused(box);
                int target = codeTarget(box);
                String edge = target == 0 ? null : "EDGE_SPACE";
                String inner = target == 0 ? null : "INNER_SPACE";
                String invisible = target == 0 ? null : "INVISIBLE";
                String fullwidth = target == 0 ? null : "FULLWIDTH_DIGIT";
                String valid = target == 6 || target == 22 ? "123456" : "A".repeat(32);
                requireCodeFormat(probe, box, "", target, null, 0, false);
                ignoreWarningShortcut(form, box, 0);
                for (String gap : List.of(" ", "\u00a0", "\u3000")) {
                    for (String sample : List.of(gap + "123456", "123456" + gap)) {
                        insertSample(box, sample);
                        requireCodeFormat(probe, box, sample, target, edge, sample.startsWith(gap) ? 1 : 7, false);
                    }
                    String middle = "123" + gap + "456";
                    insertSample(box, middle);
                    requireCodeFormat(probe, box, middle, target, inner, 4, false);
                }
                for (String gap : List.of("\u200b", "\u200d", "\ufeff", "\u2060", "\u202e", "\u034f",
                        "\ufe0f", "\udb40\udd00")) {
                    for (String sample : List.of(gap + "12345", "123" + gap + "45", "12345" + gap)) {
                        insertSample(box, sample);
                        requireCodeFormat(probe, box, sample, target, invisible, sample.indexOf(gap) + 1, false);
                    }
                    insertSample(box, valid);
                    requireCodeFormat(probe, box, valid, target, null, 0, false);
                }
                for (String sample : List.of("12 \u200b３4", "12\u200b３45")) {
                    insertSample(box, sample);
                    requireCodeFormat(probe, box, sample, target, sample.contains(" ") ? inner : invisible,
                            3, sample.contains(" ") ? 2 : 1, false);
                }
                for (String sample : List.of("１２３４５６", "12３456")) {
                    insertSample(box, sample);
                    requireCodeFormat(probe, box, sample, target, fullwidth,
                            sample.startsWith("１") ? 1 : 3, sample.startsWith("１") ? 5 : 0, false);
                    insertSample(box, valid);
                    requireCodeFormat(probe, box, valid, target, null, 0, false);
                }
                // A supplementary character counts once. Fix the winning warning, then check the next.
                String flower = "\ud83c\udf38";
                String repeated = flower + "\udb40\udd00a\udb40\udd00b\u200b";
                insertSample(box, repeated);
                requireCodeFormat(probe, box, repeated, target, invisible, 2, 2, false);
                insertSample(box, "1 2 3 4");
                requireCodeFormat(probe, box, "1 2 3 4", target, inner, 2, 2, false);
                String mixed = flower + "１\u200b \u00a0x";
                String line = target == 0 ? null : "LINE_BREAK";
                insertSample(box, mixed + " \u2028\u2029 ");
                requireCodeFormat(probe, box, mixed + " \u2028\u2029 ", target, line, 8, 7, false);
                insertSample(box, mixed + " ");
                requireCodeFormat(probe, box, mixed + " ", target, edge, 7, 4, false);
                insertSample(box, mixed);
                requireCodeFormat(probe, box, mixed, target, inner, 4, 3, false);
                insertSample(box, flower + "１\u200b\u2060x");
                requireCodeFormat(probe, box, flower + "１\u200b\u2060x", target, invisible, 3, 2, false);
                insertSample(box, flower + "１２x");
                requireCodeFormat(probe, box, flower + "１２x", target, fullwidth, 2, 1, false);
                insertSample(box, flower + "12x");
                requireCodeFormat(probe, box, flower + "12x", target, null, 0, false);
                insertSample(box, " 1234 ");
                requireCodeFormat(probe, box, " 1234 ", target, edge, 1, 1, false);
                checkWarningShortcut(form, box, target);
                String prior = " １２ \u200b３４５６";
                insertSample(box, prior);
                requireCodeFormat(probe, box, prior, target, edge, 1, 8, false);
                saved.window().setBoolean(null, false);
                requireCodeFormat(probe, box, prior, 0, null, 0, false);
                ignoreWarningShortcut(form, box, 0);
                saved.window().setBoolean(null, true);
                box.setEditable(false);
                requireCodeFormat(probe, box, prior, 0, null, 0, false);
                ignoreWarningShortcut(form, box, 0);
                box.setEditable(true);
                try {
                    box.visible = false;
                    requireCodeFormat(probe, box, prior, 0, null, 0, false);
                    ignoreWarningShortcut(form, box, 0);
                } finally {
                    box.visible = true;
                }
                requireCodeFormat(probe, box, prior, target, edge, 1, 8, false);
                try {
                    // Rejection must preserve even the selected text. Never access the OS clipboard.
                    insertSample(box, "123\r\n456");
                    requireCodeFormat(probe, box, prior, target, line, 0, true);
                    ignoreWarningShortcut(form, box, 0);
                } finally {
                    // Resolve through the real input responder, including on password-only screens.
                    insertSample(box, valid);
                }
                requireCodeFormat(probe, box, valid, target, null, 0, false);
                box.setValue("");
                requireCodeFormat(probe, box, "", target, null, 0, false);
            }
        } finally {
            saved.restore();
        }
    }

    private static void checkCodeLengths(Screen form) throws ReflectiveOperationException {
        var saved = SpaceFixture.save(form, true);
        var submitted = form.getClass().getDeclaredField(
                form instanceof com.securelogin.client.SecurityScreen ? "sent" : "submitted");
        submitted.setAccessible(true);
        if (submitted.getBoolean(form)) throw new IllegalStateException("Expected an unsubmitted form");
        try {
            saved.window().setBoolean(null, true);
            for (var box : saved.boxes()) {
                int target = codeTarget(box);
                form.setFocused(box);
                requireCodeLength(box, "", target);
                for (String sample : List.of("1", "A", "12345", "abcde", "123456", "ABCDEF", "1234567",
                        "A".repeat(21), "9".repeat(22), "A".repeat(22), "A".repeat(23),
                        "x".repeat(31), "x".repeat(32), "x".repeat(33), "A".repeat(129),
                        "\ud83c\udf38".repeat(22), " 1234 ", "中文ABC\ud83c\udf38")) {
                    insertSample(box, sample);
                    requireCodeLength(box, sample, target);
                    if (Minecraft.getInstance().screen != form || submitted.getBoolean(form)
                            || form.getFocused() != box || !box.isFocused())
                        throw new IllegalStateException("Editing code length changed focus or submitted the form");
                }
                String last = box.getValue();
                form.setFocused(null);
                requireCodeLength(box, last, target);
                saved.window().setBoolean(null, false);
                requireCodeLength(box, last, 0);
                saved.window().setBoolean(null, true);
                box.setEditable(false);
                requireCodeLength(box, last, 0);
                box.setEditable(true);
                var rejected = secretField(box, "rejected");
                try {
                    box.visible = false;
                    requireCodeLength(box, last, 0);
                    box.visible = true;
                    rejected.setBoolean(box, true);
                    requireCodeLength(box, last, 0);
                } finally {
                    box.visible = true;
                    rejected.setBoolean(box, false);
                }
                requireCodeLength(box, last, target);
                box.setValue("");
                requireCodeLength(box, "", target);
                if (form.getFocused() != null || submitted.getBoolean(form))
                    throw new IllegalStateException("Code display changed the form after losing focus");
            }
        } finally {
            saved.restore();
        }
    }

    private static void checkLength(Minecraft mc, boolean submit) throws ReflectiveOperationException {
        Screen form = mc.screen;
        var saved = SpaceFixture.save(form, true);
        try {
            saved.window().setBoolean(null, true);
            if (submit) {
                if (!(form instanceof LoginScreen) || mc.level != null || mc.player != null || mc.getOverlay() != null
                        || !form.getTitle().equals(Component.translatable("securelogin.register"))
                        || !hasButton(form, "securelogin.register") || saved.boxes().size() != 2)
                    throw new IllegalStateException("Expected isolated two-field registration");
                checkLengthSubmission(form, saved.boxes());
                return;
            }
            for (var box : saved.boxes()) {
                boolean eligible = newPasswordInput(form, box)
                        && (box.getMessage().equals(Component.translatable("securelogin.password"))
                        || box.getMessage().equals(Component.translatable("securelogin.center.new_password")));
                requireLength(box, "", false);
                form.setFocused(box);
                for (String sample : List.of("a".repeat(11), "a".repeat(12), "a".repeat(128), "a".repeat(129),
                        "中文".repeat(6), "a".repeat(10) + "\ud83c\udf38", "\ud83c\udf38".repeat(128), SPACE_SAMPLE)) {
                    box.setValue(sample);
                    requireLength(box, sample, eligible);
                }
                form.setFocused(saved.boxes().stream().filter(other -> other != box).findFirst().orElse(null));
                requireLength(box, SPACE_SAMPLE, eligible);
                saved.window().setBoolean(null, false);
                requireLength(box, SPACE_SAMPLE, false);
                saved.window().setBoolean(null, true);
                box.setEditable(false);
                requireLength(box, SPACE_SAMPLE, false);
                box.setEditable(true);
                try {
                    box.visible = false;
                    requireLength(box, SPACE_SAMPLE, false);
                } finally {
                    box.visible = true;
                }
                var rejected = secretField(box, "rejected");
                try {
                    rejected.setBoolean(box, true);
                    requireLength(box, SPACE_SAMPLE, false);
                } finally {
                    rejected.setBoolean(box, false);
                }
                requireLength(box, SPACE_SAMPLE, eligible);
                box.setValue("");
                requireLength(box, "", false);
            }
        } finally {
            saved.restore();
        }
    }

    private static void checkLengthSubmission(Screen form, List<EditBox> pair) throws ReflectiveOperationException {
        var submitted = LoginScreen.class.getDeclaredField("submitted");
        var error = LoginScreen.class.getDeclaredMethod("visibleError");
        submitted.setAccessible(true);
        error.setAccessible(true);
        requireConfirmationError(form, false);
        for (int length : new int[]{11, 129}) {
            String sample = "x".repeat(length);
            pair.forEach(box -> box.setValue(sample));
            requireLength(pair.get(0), sample, true);
            requireLength(pair.get(1), sample, false);
            press(form, "securelogin.register");
            var warning = (Component) error.invoke(form);
            if (Minecraft.getInstance().screen != form || submitted.getBoolean(form)
                    || !hasButton(form, "securelogin.register") || warning == null
                    || !(warning.getContents() instanceof TranslatableContents text)
                    || !text.getKey().equals("securelogin.password_length"))
                throw new IllegalStateException("Invalid length accepted or missing registration error");
            for (var box : pair) requireSecret(box, sample, false, true, false);
            String valid = "x".repeat(length == 11 ? 12 : 128);
            pair.forEach(box -> box.setValue(valid));
            requireComparison(form, pair, valid, valid, false);
            requireLength(pair.get(0), valid, true);
            requireLength(pair.get(1), valid, false);
        }
    }

    private static String warningSample(String command, boolean first) {
        return switch (command) {
            case "capture-length-short" -> "x".repeat(8);
            case "capture-length-long" -> "x".repeat(129);
            case "capture-space-register", "capture-length-ok" -> SPACE_SAMPLE;
            case "capture-confirmation" -> first ? SPACE_SAMPLE : DIFFERENT_SAMPLE;
            default -> "";
        };
    }

    private static boolean captureWithCaps(String command) {
        return !command.equals("capture-length-short") && !command.equals("capture-length-long");
    }

    private static void beginSpaceCapture(Minecraft mc, String command) throws ReflectiveOperationException {
        if (!(mc.screen instanceof LoginScreen form) || mc.level != null || mc.player != null
                || mc.getOverlay() != null || !form.getTitle().equals(Component.translatable("securelogin.register"))
                || form.children().stream().filter(EditBox.class::isInstance).count() != 2)
            throw new IllegalStateException("Expected an isolated two-field registration screen");
        var saved = SpaceFixture.save(form, true);
        try {
            saved.window().setBoolean(null, true);
            saved.caps().setInt(null, captureWithCaps(command) ? 1 : 0);
            form.setFocused(saved.boxes().get(0));
            for (var box : saved.boxes()) {
                box.setValue(warningSample(command, box == saved.boxes().get(0)));
                box.tick();
            }
            requireCapsCapture(mc, command);
            captureCaps = new CapsCapture(form, command, System.nanoTime(), saved);
        } finally {
            if (captureCaps == null || captureCaps.restore() != saved) saved.restore();
        }
    }

    private record CodeSample(String value, String warning, int position, int remaining, boolean rejected) {
        CodeSample(String value, String warning, int position, boolean rejected) {
            this(value, warning, position, 0, rejected);
        }

        static CodeSample forAction(String action, int corrections) {
            String clean = "0".repeat(action.startsWith("invite-") ? 32 : 6);
            String prefix = clean.substring(1);
            return switch (action.substring(action.indexOf('-') + 1)) {
                case "multi", "custom", "disabled", "conflict" -> switch (corrections) {
                    case 0 -> new CodeSample("0\u200b0 ５0" + clean.substring(6), "INNER_SPACE", 4, 2, false);
                    case 1 -> new CodeSample("0\u200b01５0" + clean.substring(6), "INVISIBLE", 2, 1, false);
                    case 2 -> new CodeSample("0101５0" + clean.substring(6), "FULLWIDTH_DIGIT", 5, false);
                    case 3 -> new CodeSample("010110" + clean.substring(6), null, 0, false);
                    default -> throw new IllegalStateException("Too many code corrections");
                };
                case "edge" -> new CodeSample(prefix + "\u3000", "EDGE_SPACE", clean.length(), false);
                case "inner" -> new CodeSample("000 " + clean.substring(4), "INNER_SPACE", 4, false);
                case "invisible" -> clean.length() == 32
                        ? new CodeSample("000000\u200b" + clean.substring(7), "INVISIBLE", 7, false)
                        : new CodeSample("00\u200b" + clean.substring(3), "INVISIBLE", 3, false);
                case "supplementary" -> new CodeSample("\ud83c\udf380\udb40\udd00" + clean.substring(3),
                        "INVISIBLE", 3, false);
                case "wide" -> new CodeSample(prefix + "５", "FULLWIDTH_DIGIT", clean.length(), false);
                case "line" -> new CodeSample(prefix + "\u2028", "LINE_BREAK", clean.length(), false);
                case "crlf" -> new CodeSample("000", "LINE_BREAK", 0, true);
                case "clean" -> new CodeSample(clean, null, 0, false);
                default -> throw new IllegalStateException("Unknown capture state");
            };
        }
    }

    private static void beginCodeCapture(Screen form, String action) throws ReflectiveOperationException {
        var saved = SpaceFixture.save(form, true);
        try {
            int target = action.startsWith("invite-") ? 32 : action.startsWith("otp-") ? 6 : 22;
            if (saved.boxes().size() != (target == 32 ? 3 : 1))
                throw new IllegalStateException("Unexpected code form");
            var box = saved.boxes().get(target == 32 ? 2 : 0);
            if (codeTarget(box) != target) throw new IllegalStateException("Unexpected code label");
            saved.window().setBoolean(null, true);
            saved.caps().setInt(null, 0);
            form.setFocused(box);
            if (action.endsWith("-custom") || action.endsWith("-disabled")) {
                captureBinding = new WarningBinding(warningKey());
                captureBinding.bind(action.endsWith("-custom") ? GLFW.GLFW_KEY_F8 : GLFW.GLFW_KEY_UNKNOWN,
                        KeyModifier.NONE);
            } else if (action.endsWith("-conflict")) {
                captureBinding = new WarningBinding(Minecraft.getInstance().options.keyUp);
                captureBinding.mapping().setKeyConflictContext(KeyConflictContext.GUI);
                captureBinding.bind(GLFW.GLFW_KEY_F6, KeyModifier.NONE);
            }
            var sample = CodeSample.forAction(action, 0);
            box.insertText(sample.value());
            if (sample.rejected()) insertSample(box, "999\r\n888");
            captureCaps = new CapsCapture(form, action, System.nanoTime(), saved);
        } finally {
            if (captureCaps == null || captureCaps.restore() != saved) {
                restoreCaptureBinding();
                saved.restore();
            }
        }
    }

    private static String expectedWarningAction() {
        var options = Minecraft.getInstance().options;
        var mapping = warningKey();
        var key = mapping.getKey();
        int code = key.getValue();
        if (mapping.isUnbound()) return Component.translatable("securelogin.code_select_click").getString();
        if (mapping.getKeyModifier() != KeyModifier.NONE || code == GLFW.GLFW_KEY_A || code == GLFW.GLFW_KEY_TAB)
            return Component.translatable("securelogin.code_select_invalid").getString();
        if (key.equals(options.keyScreenshot.getKey()) || key.equals(options.keyFullscreen.getKey()))
            return globalHint(singleConflictAlternatives());
        if (captureBinding != null && captureBinding.mapping() == options.keyUp)
            return occupiedHint(OTHER_THAN_F6, options.keyUp);
        String display = key.getDisplayName().getString();
        String hint = Component.translatable("securelogin.code_select_hint", display).getString();
        if (!hint.contains(display)) throw new IllegalStateException("Missing shortcut name from tooltip");
        return hint;
    }

    private static void requireCodeSample(Screen form, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        requireCodeSample(form, box, sample, sample.position() > 0 ? expectedWarningAction() : null);
    }

    private static void requireCodeSample(Screen form, EditBox box, CodeSample sample, String expected)
            throws ReflectiveOperationException {
        requireUnsubmitted(form);
        if (form.getFocused() != box || !box.isFocused() || !box.visible || !box.active
                || Minecraft.getInstance().getOverlay() != null)
            throw new IllegalStateException("Expected focused synthetic code field");
        var warning = (Enum<?>) codeProperty(box, "codeFormatWarning");
        if (!java.util.Objects.equals(sample.warning(), warning == null ? null : warning.name())
                || sample.position() != (int) codeProperty(box, "codeFormatPosition")
                || sample.remaining() != (int) codeProperty(box, "codeFormatRemaining")
                || sample.rejected() != (boolean) codeProperty(box, "rejectedInput"))
            throw new IllegalStateException("Unexpected code warning, position or additional count");
        if (sample.position() > 0) {
            String hint = ((Component) codeProperty(box, "warningHint")).getString();
            if (sample.remaining() > 0) {
                String key = switch (sample.warning()) {
                    case "INNER_SPACE", "EDGE_SPACE" -> "securelogin.code_at_space";
                    case "INVISIBLE" -> "securelogin.code_at_invisible";
                    case "FULLWIDTH_DIGIT" -> "securelogin.code_at_fullwidth_digit";
                    case "LINE_BREAK" -> "securelogin.code_at_line_break";
                    default -> throw new IllegalStateException("Missing primary warning");
                };
                Component reason = Component.translatable(key, Integer.toString(sample.position()));
                expected = Component.translatable("securelogin.code_more", reason,
                        Integer.toString(sample.remaining())).getString() + "\n" + expected;
            }
            if (!expected.equals(hint)) throw new IllegalStateException("Unexpected warning tooltip");
        }
        requireCodeLength(box, sample.value(), sample.rejected() ? 0 : codeTarget(box));
    }

    private static void captureCodeRow(Minecraft client, CapsCapture pending)
            throws IOException, ReflectiveOperationException {
        var form = pending.form();
        var box = pending.restore().boxes().get(pending.action().startsWith("invite-") ? 2 : 0);
        var sample = CodeSample.forAction(pending.action(), pending.corrections());
        requireCodeSample(form, box, sample);
        int x = box.getX() - 9, w = box.getWidth() + 26 + 18;
        int firstRow = box.getY() - 14, end = box.getY() + box.getHeight() + 3;
        if (firstRow < 0 || end > form.height || x < 0 || x + w > form.width)
            throw new IllegalStateException("Unsafe code crop");
        if (pending.selected()) requireSelection(form, box, sample);
        captureRows(client, pending, x, w, firstRow, end);
        if (pending.selected() && captureBinding != null) return;
        checkWarningClick(pending, box, sample);
    }

    private static void requireUnsubmitted(Screen form) throws ReflectiveOperationException {
        boolean center = form instanceof com.securelogin.client.SecurityScreen;
        var submitted = form.getClass().getDeclaredField(center ? "sent" : "submitted");
        submitted.setAccessible(true);
        if (Minecraft.getInstance().screen != form || submitted.getBoolean(form))
            throw new IllegalStateException("Code warning submitted or closed a form");
    }

    private static void requireSelection(Screen form, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        int start = sample.value().offsetByCodePoints(0, sample.position() - 1);
        int end = sample.value().offsetByCodePoints(start, 1);
        if (form.getFocused() != box || !box.isFocused()
                || !box.getHighlighted().equals(sample.value().substring(start, end)))
            throw new IllegalStateException("Code warning did not select exactly the offending code point");
        requireSecret(box, sample.value(), false, true, false);
        requireUnsubmitted(form);
    }

    private static void missWarning(Screen form, EditBox box, int x, int y, int button)
            throws ReflectiveOperationException {
        boolean handled = form.mouseClicked(x, y, button);
        form.mouseReleased(x, y, button);
        if (handled || !box.getHighlighted().isEmpty())
            throw new IllegalStateException("Inactive code warning or area outside it consumed a click");
        requireUnsubmitted(form);
    }

    private static void checkWarningClick(CapsCapture pending, EditBox box, CodeSample sample)
            throws ReflectiveOperationException {
        var form = pending.form();
        int left = secretField(box, "warningLeft").getInt(box);
        int right = secretField(box, "warningRight").getInt(box);
        int mid = (left + right) / 2, y = box.getY() - 6;
        var eye = eye(box);
        int labelEnd = eye.getX() + eye.getWidth();
        if (!pending.selected()) {
            // moveCursorToEnd() invokes the responder, invalidating the last render and rejected flag.
            box.setCursorPosition(sample.value().length());
            box.setHighlightPos(sample.value().length());
            requireSecret(box, sample.value(), false, true, sample.rejected());
            if (captureBinding != null) {
                ignoreWarningShortcut(form, box, 0);
                if (warningKey().isUnbound()) ignoreWarningShortcut(form, box, GLFW.GLFW_KEY_F8, 0);
            }
            form.setFocused(null);
            if (sample.position() == 0) {
                // A rejected paste keeps the prior value, but its explanation has no target in it.
                missWarning(form, box, labelEnd - 8, y, 0);
                requireSecret(box, sample.value(), false, true, sample.rejected());
                if (sample.rejected()) insertSample(box, "0".repeat(codeTarget(box) == 32 ? 32 : 6));
                return;
            }
            if (left < box.getX() || left >= right || right > labelEnd)
                throw new IllegalStateException("Missing or invalid warning bounds after rendering");
            missWarning(form, box, mid, y, 1);
            missWarning(form, box, left - 1, y, 0);
            missWarning(form, box, right, y, 0);
            missWarning(form, box, mid, box.getY() - 1, 0);
            if (labelEnd - right > 10) missWarning(form, box, labelEnd - 8, y, 0);
            // A label drawn last frame must stop accepting clicks as soon as the field is inactive.
            try {
                pending.restore().window().setBoolean(null, false);
                missWarning(form, box, mid, y, 0);
                pending.restore().window().setBoolean(null, true);
                box.active = false;
                missWarning(form, box, mid, y, 0);
                box.active = true;
                box.visible = false;
                missWarning(form, box, mid, y, 0);
            } finally {
                box.visible = box.active = true;
                pending.restore().window().setBoolean(null, true);
            }
            if (pending.action().endsWith("-wide")) {
                eye.onPress();
                requireSecret(box, sample.value(), true, true, false);
            }
            if (!form.mouseClicked(mid, y, 0)) throw new IllegalStateException("Warning click was ignored");
            form.mouseReleased(mid, y, 0);
            requireSelection(form, box, sample);
            if (!warningKey().isUnbound() && !pending.action().endsWith("-conflict")) {
                // Clear the mouse selection. The next frame records selection by the configured key.
                box.setCursorPosition(sample.value().length());
                box.setHighlightPos(sample.value().length());
                selectByShortcut(form, box, sample);
            }
            if (pending.action().endsWith("-inner") || pending.action().endsWith("-invisible")
                    || pending.action().endsWith("-supplementary") || sample.remaining() == 2) {
                captureCaps = new CapsCapture(form, pending.action(), pending.requested(), pending.restore(),
                        true, pending.corrections());
                return;
            }
        }
        int start = sample.value().offsetByCodePoints(0, sample.position() - 1);
        int end = sample.value().offsetByCodePoints(start, 1);
        String replacement = pending.action().endsWith("-inner") ? "" : "1";
        String fixed = sample.value().substring(0, start) + replacement + sample.value().substring(end);
        if (replacement.isEmpty()) {
            if (!form.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_BACKSPACE, 0, 0))
                throw new IllegalStateException("Backspace ignored");
        } else if (pending.action().endsWith("-supplementary")) {
            if (!form.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_DELETE, 0, 0) || !form.charTyped('1', 0))
                throw new IllegalStateException("Delete or subsequent typing ignored");
        } else if (pending.action().endsWith("-invisible") || pending.action().endsWith("-multi")) {
            if (!form.charTyped('1', 0)) throw new IllegalStateException("Typing over selection ignored");
        } else {
            box.insertText(replacement);
        }
        requireSecret(box, fixed, false, true, false);
        if (pending.action().endsWith("-multi")) {
            int corrections = pending.corrections() + 1;
            var nextSample = CodeSample.forAction(pending.action(), corrections);
            requireCodeSample(form, box, nextSample);
            // Even the next problem in the same field cannot be clicked until its own label is drawn.
            missWarning(form, box, mid, y, 0);
            requireCodeSample(form, box, nextSample);
            captureCaps = new CapsCapture(form, pending.action(), pending.requested(), pending.restore(),
                    false, corrections);
            return;
        }
        if (codeProperty(box, "codeFormatWarning") != null || !box.getHighlighted().isEmpty())
            throw new IllegalStateException("Correction did not clear the selection and warning");
        missWarning(form, box, mid, y, 0);
        // Even if a new warning is pending, the old rectangle is invalid until the next render.
        insertSample(box, sample.value());
        missWarning(form, box, mid, y, 0);
        requireSecret(box, sample.value(), false, true, false);
    }

    private static void captureWarningRows(Minecraft client, CapsCapture pending) throws IOException {
        Screen form = pending.form();
        boolean register = !pending.action().equals("capture-caps-login");
        int w = Math.min(296, form.width - 16), h = register ? 218 : 192;
        int x = (form.width - w) / 2, y = (form.height - h) / 2;
        int firstRow = field(form).getY() - 16, end = y + h - 4;
        if (firstRow <= y + 46 + 34) throw new IllegalStateException("Unsafe login crop");
        if (pending.action().equals("capture-confirmation") || pending.action().startsWith("capture-length-")) {
            end = y + h - 30; // Include the message, stop just before the submit button.
        } else if (pending.restore() != null) {
            var second = secretFields(form).get(1);
            end = second.getY() + second.getHeight() + 4;
        }
        captureRows(client, pending, x, w, firstRow, end);
    }

    private static void captureRows(Minecraft client, CapsCapture pending, int x, int w, int firstRow, int end)
            throws IOException {
        var form = pending.form();
        try (var frame = net.minecraft.client.Screenshot.takeScreenshot(client.getMainRenderTarget())) {
            double sx = (double) frame.getWidth() / form.width, sy = (double) frame.getHeight() / form.height;
            int l = (int) Math.ceil((x + 4) * sx), t = (int) Math.ceil(firstRow * sy);
            int r = (int) Math.floor((x + w - 4) * sx), b = (int) Math.floor(end * sy);
            try (var panel = new com.mojang.blaze3d.platform.NativeImage(r - l, b - t, false)) {
                for (int j = t; j < b; j++) for (int i = l; i < r; i++)
                    panel.setPixelRGBA(i - l, j - t, frame.getPixelRGBA(i, j));
                panel.writeToFile(Path.of(pending.fileName()));
            }
        }
    }

    private static void requireCapsCapture(Minecraft client, String command) {
        boolean comparison = command.equals("capture-confirmation");
        boolean length = command.startsWith("capture-length-");
        boolean caps = captureWithCaps(command);
        boolean space = command.equals("capture-space-register") || comparison || command.equals("capture-length-ok");
        boolean register = command.equals("capture-caps-register") || space || length;
        String key = register ? "securelogin.register" : "securelogin.login";
        if (!(client.screen instanceof LoginScreen form) || client.level != null || client.player != null
                || client.getOverlay() != null || form.width < 320 || form.height < 240
                || !form.getTitle().equals(Component.translatable(key)) || !hasButton(form, key))
            throw new IllegalStateException("Expected a blank isolated login screen");
        try {
            var fixture = Class.forName("com.securelogin.client.FixtureClipboard");
            var boxes = secretFields(form);
            var first = boxes.get(0);
            if (fixture.getField("capsMode").getInt(null) != (caps ? 1 : 0) || boxes.size() != (register ? 2 : 1)
                    || form.children().stream().filter(EditBox.class::isInstance).count() != boxes.size()
                    || form.getFocused() != first || !first.isFocused() || capsWarning(first) != caps)
                throw new IllegalStateException("Unexpected password warning on first input");
            for (var box : boxes) {
                if (!passwordInput(box) || (box != first && capsWarning(box)) || ((space || length) && spaceWarning(box) != space))
                    throw new IllegalStateException("Unexpected password input");
                String sample = warningSample(command, box == first);
                requireSecret(box, sample, false, true, false);
                if (length) requireLength(box, sample, box == first);
            }
            if (comparison) requireConfirmationError(form, true);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Expected isolated password warning fixture");
        }
    }

    private static void checkSecretAction(Minecraft mc, String command) throws ReflectiveOperationException {
        var simulated = Class.forName("com.securelogin.client.FixtureClipboard").getMethod("action", String.class);
        Screen form = mc.screen;
        var boxes = secretFields(form);
        var first = boxes.get(0);
        if (command.equals("secret-reveal-filled") || command.equals("secret-submit-filled")) {
            if (!(form instanceof LoginScreen) || submittedForm != form || boxes.size() != 1
                    || observedFields.size() != 1 || observedFields.get(0) != first
                    || !form.getTitle().equals(Component.translatable("securelogin.login"))
                    || !hasButton(form, "securelogin.login"))
                throw new IllegalStateException("Expected an ordinary filled test login");
            requireSecret(first, fixturePassword(), false, true, false);
            if (command.equals("secret-reveal-filled")) {
                eye(first).onPress();
                requireSecret(first, fixturePassword(), true, true, false);
            } else press(form, "securelogin.login");
            return;
        }
        if (command.equals("secret-visible") || command.equals("secret-hidden")) {
            requireSecret(first, SAMPLE_INPUT, command.equals("secret-visible"), true, false);
            if (command.equals("secret-hidden")) first.setValue("");
            return;
        }
        for (var box : boxes) requireSecret(box, "", false, true, false);
        if (command.equals("secret-begin")) {
            first.setValue(SAMPLE_INPUT);
            eye(first).onPress();
            requireSecret(first, SAMPLE_INPUT, true, true, false);
            return;
        }
        if (command.equals("secret-resize")) {
            if (!(form instanceof LoginScreen)) throw new IllegalStateException("Expected test login form");
            int w = form.width, h = form.height;
            for (int i = 0; i < boxes.size(); i++) boxes.get(i).setValue(SAMPLE_INPUT + i);
            eye(first).onPress();
            requireSecret(first, SAMPLE_INPUT + 0, true, true, false);
            for (int[] size : new int[][]{{320, 240}, {w, h}}) {
                form.resize(mc, size[0], size[1]);
                var current = secretFields(form);
                if (mc.screen != form || current.size() != boxes.size()
                        || boxes.stream().anyMatch(box -> !box.getValue().isEmpty()))
                    throw new IllegalStateException("Login fields not transferred cleanly");
                boxes = current;
                for (int i = 0; i < boxes.size(); i++) requireSecret(boxes.get(i), SAMPLE_INPUT + i, false, true, false);
            }
            boxes.forEach(box -> box.setValue(""));
            return;
        }
        try {
            for (var box : boxes) {
                box.setValue(SAMPLE_INPUT);
                eye(box).onPress();
                requireSecret(box, SAMPLE_INPUT, true, true, false);
                eye(box).onPress();
                requireSecret(box, SAMPLE_INPUT, false, true, false);
            }
            for (var selected : boxes) {
                eye(selected).onPress();
                for (var box : boxes) requireSecret(box, SAMPLE_INPUT, box == selected, true, false);
            }
            simulated.invoke(null, "clip-advance");
            for (var box : boxes) {
                box.tick();
                requireSecret(box, SAMPLE_INPUT, false, true, false);
                eye(box).onPress();
                simulated.invoke(null, "clip-blur");
                box.tick();
                requireSecret(box, SAMPLE_INPUT, false, true, false);
                simulated.invoke(null, "clip-focus");
                box.tick();
                requireSecret(box, SAMPLE_INPUT, false, true, false);
                eye(box).onPress();
                box.setEditable(false);
                requireSecret(box, SAMPLE_INPUT, false, false, false);
                box.setEditable(true);
                requireSecret(box, SAMPLE_INPUT, false, true, false);
                String sample = "x".repeat(1024);
                box.setValue(sample);
                // Model the rejection flag without firing the form's validation callback.
                secretField(box, "rejected").setBoolean(box, true);
                eye(box).onPress();
                requireSecret(box, sample, true, true, true);
                eye(box).onPress();
                requireSecret(box, sample, false, true, true);
                eye(box).onPress();
                box.setValue("");
                requireSecret(box, "", false, true, false);
            }
        } finally {
            simulated.invoke(null, "clip-focus");
            for (var box : boxes) {
                box.setEditable(true);
                box.setValue("");
            }
        }
    }

    private static EditBox field(Screen screen) {
        return screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).findFirst().orElseThrow();
    }

    private static void press(Screen screen, String key) {
        screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.active && b.getMessage().equals(Component.translatable(key)))
                .findFirst().orElseThrow().onPress();
    }

    private static boolean hasButton(Screen screen, String key) {
        return screen.children().stream().anyMatch(child -> child instanceof Button b
                && b.visible && b.active && b.getMessage().equals(Component.translatable(key)));
    }

    private static void clickAdmin(Screen screen, String key) {
        clickAdmin(screen, Component.translatable(key).getString()::equals);
    }

    private static void clickAdmin(Screen screen, java.util.function.Predicate<String> match) {
        if (!(screen instanceof com.securelogin.client.AdminScreen)) throw new IllegalStateException("Expected admin panel");
        var targets = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.visible && b.active && match.test(b.getMessage().getString())).toList();
        if (targets.size() != 1) throw new IllegalStateException("Expected one matching admin control");
        Button button = targets.get(0);
        double x = button.getX() + button.getWidth() / 2.0, y = button.getY() + button.getHeight() / 2.0;
        if (!screen.mouseClicked(x, y, 0)) throw new IllegalStateException("Admin click was ignored");
        screen.mouseReleased(x, y, 0);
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
