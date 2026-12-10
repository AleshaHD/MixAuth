package io.github.truscdo.mixauth.validation;

import net.minecraft.SharedConstants;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.ClientboundKeyPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.crypto.CryptException;
import net.minecraft.util.crypto.PublicPeerInfo;
import net.minecraft.util.crypto.SessionCommonInfo;
import net.minecraft.util.crypto.SessionKeyExchange;
import net.minecraft.util.crypto.SessionKeys;
import net.minecraft.util.crypto.StreamCryptoUtils;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Objects;

/**
 * 26.4+ 版本特定实现：采用原版 X25519 ECDH + HKDF（{@link SessionKeyExchange} / {@link SessionKeys}）
 * 完成密钥协商与完整性校验；连接加密延迟至服务端 {@code applyConnectionEncryption} 阶段激活。
 */
public final class HandshakeCryptoCompat {
    private static final String SERVER_NAME = "server";

    private HandshakeCryptoCompat() {
    }

    static OnlineHandshakeValidationService.BeginHandshake beginHandshake(
            MinecraftServer server,
            Connection connection,
            String serverId) {
        SessionKeyExchange.ServerSideFactory peerFactory = Objects.requireNonNull(
                server.connectionPeerFactory(), "server connectionPeerFactory");
        int protocolVersion = SharedConstants.getCurrentVersion().protocolVersion();
        SessionKeyExchange exchange = peerFactory.createServerSide(
                connection.channelId(), SERVER_NAME, protocolVersion, true);
        SessionCommonInfo commonInfo = exchange.commonInfo();
        ClientboundKeyPacket packet = new ClientboundKeyPacket(
                commonInfo.salt(),
                SERVER_NAME,
                exchange.publicKey(),
                commonInfo.authenticationRequested());
        return new OnlineHandshakeValidationService.BeginHandshake(packet, exchange);
    }

    static OnlineHandshakeValidationService.VerifiedKey verifyAndComputeServerHash(
            Connection connection,
            String username,
            Object cryptoState,
            ServerboundKeyPacket packet) throws OnlineHandshakeValidationService.HandshakeCryptoException {
        if (packet.clientKey() == null || packet.signature() == null) {
            return OnlineHandshakeValidationService.VerifiedKey.invalid();
        }

        SessionKeyExchange exchange = (SessionKeyExchange) cryptoState;
        SessionKeys sessionKeys;
        byte[] integrityDigest;
        try {
            PublicPeerInfo clientPeer = new PublicPeerInfo(packet.clientKey(), username);
            sessionKeys = exchange.createSessionKeys(clientPeer);
            integrityDigest = sessionKeys.computeIntegrityDigest();
        } catch (RuntimeException runtimeException) {
            if (runtimeException.getCause() instanceof GeneralSecurityException) {
                throw new OnlineHandshakeValidationService.HandshakeCryptoException(
                        new CryptException(runtimeException.getCause()));
            }
            throw runtimeException;
        }

        if (!MessageDigest.isEqual(integrityDigest, packet.signature())) {
            return OnlineHandshakeValidationService.VerifiedKey.invalid();
        }

        StreamCryptoUtils.IVPair ivSeeds = new StreamCryptoUtils.IVGenerator(integrityDigest).generatePair();
        String serverHash = sessionKeys.computeKeysAuthenticationDigest();
        return OnlineHandshakeValidationService.VerifiedKey.valid(
                serverHash, new DeferredEncryptionPayload(sessionKeys, ivSeeds));
    }

    public record DeferredEncryptionPayload(SessionKeys sessionKeys, StreamCryptoUtils.IVPair ivSeeds) {
    }
}
