package io.github.truscdo.mixauth.mixin;

import io.github.truscdo.mixauth.command.CommandEventCompat;
import io.github.truscdo.mixauth.offline.OfflineAuthSessionService;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.ParseBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(Commands.class)
abstract class CommandsMixin {
    @Inject(method = "performCommand", at = @At("HEAD"), cancellable = true)
    private static void auth$cancelPendingPlayerCommand(
            CommandSourceStack executionContext,
            ParseBox.Result command,
            String commandString,
            CallbackInfo callbackInfo) {
        String rawCommand = command != null ? command.commandString() : commandString;
        if (OfflineAuthSessionService.shouldCancelPendingCommand(executionContext, rawCommand)) {
            callbackInfo.cancel();
        }
    }

    @ModifyArgs(
            method = "performCommand",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/commands/Commands;finishParsing(Lnet/minecraft/commands/ParseBox$Result;Lnet/minecraft/commands/CommandSourceStack;)Lcom/mojang/brigadier/context/ContextChain;"
            )
    )
    private static void auth$normalizeTrailingSpaceBeforeFinishParsing(Args args) {
        ParseBox.Result command = args.get(0);
        CommandSourceStack executionContext = args.get(1);
        ParseBox.Result normalized = CommandEventCompat.normalizeTrailingSpaces(executionContext, command);
        if (normalized != command) {
            args.set(0, normalized);
        }
    }
}
