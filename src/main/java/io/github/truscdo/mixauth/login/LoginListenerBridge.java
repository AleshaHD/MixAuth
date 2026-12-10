package io.github.truscdo.mixauth.login;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

/**
 * {@code ServerLoginPacketListenerImplMixin} 与 {@link LoginFlowCoordinator} 之间的版本桥梁。
 * 所有方法使用 {@code mixAuth$} 前缀以避免与原版服务端监听器方法签名冲突。
 */
public interface LoginListenerBridge {
    MinecraftServer mixAuth$server();

    Connection mixAuth$connection();

    String mixAuth$requestedUsername();

    void mixAuth$setRequestedUsername(String username);

    String mixAuth$handshakeServerId();

    void mixAuth$disconnect(Component reason);

    default void mixAuth$clearPendingCryptoState() {
    }

    void mixAuth$finishOnlineLogin(GameProfile profile, Object encryptionPayload);

    void mixAuth$finishOfflineLogin(GameProfile profile);
}
