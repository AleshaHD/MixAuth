package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;

/**
 * 版本无关的字符串命令参数适配器（主目录基础版，覆盖 &lt; 26.4）。
 *
 * <p>
 * 26.4 起原版 {@code SuggestionBox} 对 {@code ArgumentType} 强制要求可序列化的
 * {@code StringArgument} 包装；26.4 起的覆盖实现由 {@code src/neo-26.4} 承载。
 */
final class StringArgumentCompat {
    private StringArgumentCompat() {
    }

    static ArgumentType<String> word() {
        return StringArgumentType.word();
    }

    static ArgumentType<String> string() {
        return StringArgumentType.string();
    }

    static ArgumentType<String> greedyString() {
        return StringArgumentType.greedyString();
    }

    static String getString(CommandContext<?> context, String name) {
        return StringArgumentType.getString(context, name);
    }
}
