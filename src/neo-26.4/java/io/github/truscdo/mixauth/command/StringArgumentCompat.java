package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.arguments.StringArgument;

/**
 * 26.4+ 版本特定实现：委托至可序列化的 {@link StringArgument}，
 * 满足 {@code SuggestionBox} 的 {@code SerializableArgument} 校验要求。
 */
final class StringArgumentCompat {
    private StringArgumentCompat() {
    }

    static ArgumentType<String> word() {
        return StringArgument.word();
    }

    static ArgumentType<String> string() {
        return StringArgument.string();
    }

    static ArgumentType<String> greedyString() {
        return StringArgument.greedyString();
    }

    static String getString(CommandContext<?> context, String name) {
        return StringArgument.getString(context, name);
    }
}
