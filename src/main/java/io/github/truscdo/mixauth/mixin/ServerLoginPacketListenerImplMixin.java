package io.github.truscdo.mixauth.mixin;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.login.LoginFlowCoordinator;
import io.github.truscdo.mixauth.login.LoginListenerBridge;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLoginPacketListenerImpl.class)
abstract class ServerLoginPacketListenerImplMixin implements LoginListenerBridge {
    @Unique
    private volatile LoginFlowCoordinator auth$flow;

    @Shadow
    @Final
    Connection connection;

    @Shadow
    @Final
    private MinecraftServer server;

    @Shadow
    private String requestedUsername;

    @Shadow
    @Final
    private String serverId;

    @Shadow
    public abstract void disconnect(Component reason);

    @Invoker("startClientVerification")
    abstract void auth$startClientVerification(GameProfile profile);

    @Inject(method = "handleHello", at = @At("HEAD"), cancellable = true)
    private void auth$interceptHello(ServerboundHelloPacket packet, CallbackInfo callbackInfo) {
        if (auth$flow().handleHello(packet)) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "handleKey", at = @At("HEAD"), cancellable = true)
    private void auth$interceptKey(ServerboundKeyPacket packet, CallbackInfo callbackInfo) {
        if (auth$flow().handleKey(packet)) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "disconnect", at = @At("HEAD"))
    private void auth$markDisconnectedOnDisconnect(Component reason, CallbackInfo callbackInfo) {
        auth$flow().onServerDisconnect();
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void auth$cleanupOnDisconnect(DisconnectionDetails details, CallbackInfo callbackInfo) {
        auth$flow().onConnectionClosed();
    }

    @Unique
    private LoginFlowCoordinator auth$flow() {
        LoginFlowCoordinator current = this.auth$flow;
        if (current == null) {
            synchronized (this) {
                current = this.auth$flow;
                if (current == null) {
                    current = new LoginFlowCoordinator(this);
                    this.auth$flow = current;
                }
            }
        }
        return current;
    }

    @Override
    public MinecraftServer mixAuth$server() {
        return this.server;
    }

    @Override
    public Connection mixAuth$connection() {
        return this.connection;
    }

    @Override
    public String mixAuth$requestedUsername() {
        return this.requestedUsername;
    }

    @Override
    public void mixAuth$setRequestedUsername(String username) {
        this.requestedUsername = username;
    }

    @Override
    public String mixAuth$handshakeServerId() {
        return this.serverId;
    }

    @Override
    public void mixAuth$disconnect(Component reason) {
        this.disconnect(reason);
    }

    @Override
    public void mixAuth$finishOnlineLogin(GameProfile profile, Object encryptionPayload) {
        this.auth$startClientVerification(profile);
    }

    @Override
    public void mixAuth$finishOfflineLogin(GameProfile profile) {
        this.auth$startClientVerification(profile);
    }
}
