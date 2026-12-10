package io.github.truscdo.mixauth.command;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.ParseBox;
import net.minecraft.commands.ParseContext;
import net.neoforged.bus.api.IEventBus;

/**
 * 26.4+ 版本特定实现：NeoForge 26.4.0.4-beta 的 {@code CommandEvent} 暂不暴露
 * {@code CommandSourceStack}，事件总线注册退化为空操作，由
 * {@code CommandsMixin} 在 {@code Commands.performCommand} 执行点完成未认证命令拦截与
 * 尾随空格规范化。
 */
public final class CommandEventCompat {
    private CommandEventCompat() {
    }

    /** 26.4 由 {@code CommandsMixin} 拦截 {@code performCommand}，事件总线无需监听。 */
    public static void registerOfflineCommandGuard(IEventBus bus) {
        // no-op
    }

    /** 26.4 由 {@code CommandsMixin} 拦截 {@code performCommand}，事件总线无需监听。 */
    public static void registerTrailingSpaceNormalizer(IEventBus bus) {
        // no-op
    }

    /**
     * 对 26.4 {@code ParseBox.Result} 委托 {@link AuthCommandRegistry} 判断并剥离 MixAuth 命令
     * 末尾连续 ASCII 半角空格，再用 {@code ParseBox} 重解析；无需改写时原样返回 {@code command}。
     */
    public static ParseBox.Result normalizeTrailingSpaces(CommandSourceStack source, ParseBox.Result command) {
        if (source == null || source.getServer() == null || command == null) {
            return command;
        }
        String stripped = AuthCommandRegistry.extractTrailingSpaceStrippedInput(
                command.getParseResults(),
                AuthCommandRegistry::isAuthTrailingSpaceTargetByNames);
        if (stripped == null) {
            return command;
        }
        return source.getServer().getCommands().parseBox().parse(stripped, ParseContext.of(source));
    }
}
