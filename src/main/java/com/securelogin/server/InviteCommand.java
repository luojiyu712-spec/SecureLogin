package com.securelogin.server;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.securelogin.network.Center.Action;
import java.util.concurrent.CompletionStage;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;

public final class InviteCommand {
    public static void register(RegisterCommandsEvent event) {
        var auth=Commands.literal("securelogin");
        auth.then(Commands.literal("status").executes(ctx -> open(ctx,Action.HOME)));
        auth.then(Commands.literal("devices").executes(ctx -> open(ctx,Action.DEVICES)));
        auth.then(Commands.literal("help").executes(ctx -> {
            ctx.getSource().sendSuccess(() -> Component.translatable("securelogin.command.help"),false);
            return 1;
        }));
        var approval = Commands.literal("approval").requires(s -> s.getEntity() instanceof net.minecraft.server.level.ServerPlayer
                && s.source == s.getEntity());
        for (String action : new String[]{"allow","deny","block","details"}) {
            approval.then(Commands.literal(action).then(Commands.argument("request",UuidArgument.uuid())
                    .executes(ctx -> com.securelogin.network.ApprovalProtocol.chatAction(ctx.getSource().getPlayerOrException(),
                            UuidArgument.getUuid(ctx,"request"),action))));
        }
        auth.then(approval);
        // Command trees are sent before the player's login ticket becomes active.
        // Check the live session when executing, not while building suggestions.
        var admin=Commands.literal("admin").requires(s -> console(s) || directAdmin(s));
        admin.then(Commands.literal("ui").requires(InviteCommand::directAdmin)
                .executes(ctx -> AdminConsole.open(ctx.getSource().getPlayerOrException())));
        for (String action : new String[]{"info","audit","devices","invite","enroll","recovery","lock","unlock"}) {
            admin.then(Commands.literal(action).then(Commands.argument("name",StringArgumentType.word())
                    .executes(ctx -> run(ctx,action))));
        }
        for (String action : new String[]{"revoke","blockdevice","blockkick"}) {
            admin.then(Commands.literal(action).then(Commands.argument("name",StringArgumentType.word())
                    .then(Commands.argument("device",UuidArgument.uuid()).executes(ctx -> run(ctx,action)))));
        }
        admin.then(Commands.literal("sessions").executes(ctx -> run(ctx,"sessions")));
        admin.then(Commands.literal("reload").executes(ctx -> run(ctx,"reload")));
        event.getDispatcher().register(auth.then(admin));
    }

    private static boolean console(CommandSourceStack s) {
        return s.hasPermission(4) && s.source==s.getServer() && s.getEntity()==null;
    }
    private static boolean directAdmin(CommandSourceStack s) {
        return s.hasPermission(4) && s.getEntity() instanceof ServerPlayer p && s.source==p && p.hasPermissions(4);
    }

    private static int open(CommandContext<CommandSourceStack> ctx,Action page) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        SecurityCenter.open(ctx.getSource().getPlayerOrException(),page);
        return 1;
    }

    private static int run(CommandContext<CommandSourceStack> ctx,String action) {
        var source=ctx.getSource();
        var server=source.getServer();
        var player = source.getEntity() instanceof ServerPlayer p ? p : null;
        var operator = player == null ? null : AdminConsole.operatorTicket(player);
        if (operator == null && !console(source)) {
            source.sendFailure(Component.literal("SecureLogin: an active operator session is required"));
            return 0;
        }
        if (action.equals("sessions")) {
            source.sendSuccess(() -> Component.literal(LoginService.sessions(server)),false);
            return 1;
        }
        var accounts=LoginService.accounts(server);
        if (accounts==null) return 0;
        String name=action.equals("reload") ? "" : StringArgumentType.getString(ctx,"name");
        boolean online=server.usesAuthentication();
        CompletionStage<String> result;
        try {
            result=switch(action) {
                case "info","audit" -> accounts.report(name,online,action.equals("audit"));
                case "reload" -> LoginService.reload(server,operator).thenApply(v -> "Management and approval settings reloaded");
                case "devices" -> accounts.devices(name,online).thenApply(rows -> rows.isEmpty() ? "No matching devices" : String.join("\n",rows));
                case "lock","unlock" -> accounts.lock(name,online,action.equals("lock"),operator).thenApply(ok -> ok ? "Account state updated" : "No matching state change");
                case "revoke","blockdevice" -> accounts.restrictDevice(name,online,UuidArgument.getUuid(ctx,"device"),action.equals("blockdevice"),operator)
                        .thenApply(ok -> ok ? "Device status updated" : "No matching device state change");
                case "blockkick" -> {
                    var device = UuidArgument.getUuid(ctx,"device");
                    yield accounts.restrictDevice(name,online,device,true,operator).thenApplyAsync(changed -> {
                        if (!changed) return "No matching device state change";
                        return LoginService.kickBlockedDevice(server,name,device)
                                ? "Device blocked and disconnected" : "Device blocked. No matching online session";
                    }, server);
                }
                case "enroll" -> accounts.issueEnrollmentFile(name,online,operator).thenApply(Object::toString);
                case "recovery" -> accounts.issueRecovery(name,online,operator).thenApply(Object::toString);
                case "invite" -> accounts.issueInviteFile(name,online,operator).thenApply(Object::toString);
                default -> throw new IllegalArgumentException("Unknown command");
            };
        } catch(RuntimeException invalid) {
            source.sendFailure(Component.literal("SecureLogin: "+action+" failed"));
            return 0;
        }
        result.whenComplete((message,error) -> server.execute(() -> {
            if (player != null && AdminConsole.operatorTicket(player) != operator) return;
            if (error!=null) source.sendFailure(Component.literal("SecureLogin: "+action+" failed"));
            else source.sendSuccess(() -> Component.literal("SecureLogin: "+message),false);
        }));
        return 1;
    }
    private InviteCommand() {}
}
