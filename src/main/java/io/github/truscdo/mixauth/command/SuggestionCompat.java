package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;

import java.util.concurrent.CompletableFuture;

/**
 * 版本无关的命令补全提供器适配器（主目录基础版，覆盖 &lt; 26.4）。
 *
 * <p>
 * 26.4 起原版 {@code SuggestionBox} 对 {@code SuggestionProvider} 强制要求实现
 * {@code CustomSuggestion}；26.4 起的覆盖实现由 {@code src/neo-26.4} 承载。
 */
final class SuggestionCompat {
    @FunctionalInterface
    interface ServerSuggestionHandler {
        CompletableFuture<Suggestions> getSuggestions(
                MinecraftServer server,
                CommandContext<?> context,
                SuggestionsBuilder builder);
    }

    private SuggestionCompat() {
    }

    static SuggestionProvider<CommandSourceStack> serverOnly(ServerSuggestionHandler handler) {
        return (context, builder) -> handler.getSuggestions(context.getSource().getServer(), context, builder);
    }
}
