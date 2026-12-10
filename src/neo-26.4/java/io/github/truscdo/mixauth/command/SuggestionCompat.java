package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.server.MinecraftServer;

import java.util.concurrent.CompletableFuture;

/**
 * 26.4+ 版本特定实现：通过 {@link SuggestionProviders#serverOnly} 包装为
 * {@code CustomSuggestion}，满足 {@code SuggestionBox} 校验要求。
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
        return SuggestionProviders.serverOnly(handler::getSuggestions);
    }
}
