package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import io.github.truscdo.mixauth.offline.OfflineAuthSessionService;
import net.minecraft.commands.CommandSourceStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.CommandEvent;

/**
 * 版本无关的命令拦截与尾随空格规范化事件适配器（主目录基础版，覆盖 &lt; 26.4）。
 *
 * <p>
 * 26.4 起 NeoForge {@code CommandEvent} 改为持有 {@code ParseBox.Result} 且
 * {@code ParseContext} 不再暴露 {@code CommandSourceStack}，同时原版移除
 * {@code Commands.getDispatcher()}；26.4 起的覆盖实现由 {@code src/neo-26.4} 的
 * {@code CommandEventCompat} 与 {@code CommandsMixin} 承载。
 */
public final class CommandEventCompat {
    private CommandEventCompat() {
    }

    /** 注册未认证玩家的命令白名单拦截监听。 */
    public static void registerOfflineCommandGuard(IEventBus bus) {
        bus.addListener(CommandEventCompat::onOfflineCommand);
    }

    /** 注册 MixAuth 命令末尾连续 ASCII 半角空格规范化监听。 */
    public static void registerTrailingSpaceNormalizer(IEventBus bus) {
        bus.addListener(CommandEventCompat::onTrailingSpaceNormalize);
    }

    private static void onOfflineCommand(CommandEvent event) {
        ParseResults<CommandSourceStack> parseResults = event.getParseResults();
        CommandSourceStack source = parseResults.getContext().getSource();
        String rawCommand = parseResults.getReader().getString();
        if (OfflineAuthSessionService.shouldCancelPendingCommand(source, rawCommand)) {
            event.setCanceled(true);
        }
    }

    private static void onTrailingSpaceNormalize(CommandEvent event) {
        if (event.isCanceled()) {
            return;
        }
        ParseResults<CommandSourceStack> parseResults = event.getParseResults();
        CommandSourceStack source = parseResults.getContext().getSource();
        if (source == null || source.getServer() == null) {
            return;
        }
        CommandDispatcher<CommandSourceStack> dispatcher = source.getServer().getCommands().getDispatcher();
        ParseResults<CommandSourceStack> normalized = AuthCommandRegistry.normalizeTrailingSpaces(dispatcher, parseResults);
        if (normalized != parseResults) {
            event.setParseResults(normalized);
        }
    }
}
