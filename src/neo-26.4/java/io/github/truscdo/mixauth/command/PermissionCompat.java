package io.github.truscdo.mixauth.command;

import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.permissions.Permissions;

import java.util.function.Predicate;

/**
 * 26.4+ 版本特定实现：原版 {@code CommandBox} 转换命令树时仅允许
 * {@code PermissionProviderCheck} 或默认谓词，自定义 lambda / 方法引用会触发
 * {@code UnsupportedOperationException}；且管理员等级常量迁至
 * {@code CommandPermissionLevels.LEVEL_ADMINS}。
 */
final class PermissionCompat {
    private PermissionCompat() {
    }

    /**
     * 检查命令源是否具备管理员权限（等价于旧语义：命令权限等级 &gt;= 3）。
     */
    static boolean isAdmin(CommandSourceStack source) {
        return source.permissions().hasPermission(Permissions.COMMANDS_ADMIN);
    }

    /**
     * 返回符合 26.4 {@code CommandBox} 校验要求的 {@code PermissionProviderCheck}。
     */
    static Predicate<CommandSourceStack> requireAdmin() {
        return Commands.hasPermission(CommandPermissionLevels.LEVEL_ADMINS);
    }
}
