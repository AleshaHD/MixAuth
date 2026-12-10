package io.github.truscdo.mixauth.validation;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import net.minecraft.server.MinecraftServer;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class OnlineHandshakeValidationService {
    private OnlineHandshakeValidationService() {
    }

    public static boolean shouldIntercept(MinecraftServer server) {
        return !server.usesAuthentication();
    }

    /**
     * 开始正版握手。委托 {@link HandshakeCryptoCompat} 生成本版本对应的密钥协商状态与下行请求报文，
     * 并登记待处理握手。
     */
    public static Packet<?> beginValidation(
            MinecraftServer server,
            Connection connection,
            ServerboundHelloPacket packet,
            String serverId) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(packet, "packet");

        BeginHandshake handshake = HandshakeCryptoCompat.beginHandshake(server, connection, serverId);
        PendingHandshakeRegistry.cleanupExpiredEntries();
        PendingHandshakeRegistry.put(
                connection,
                packet.name(),
                packet.profileId(),
                handshake.cryptoState());
        return handshake.packet();
    }

    public static ValidationResult handleKey(
            Connection connection,
            ServerboundKeyPacket packet) throws HandshakeCryptoException {
        PendingHandshakeRegistry.PendingHandshake pendingHandshake = PendingHandshakeRegistry.remove(connection);
        if (pendingHandshake == null) {
            PendingHandshakeRegistry.cleanupExpiredEntries();
            return ValidationResult.missingPending();
        }

        if (PendingHandshakeRegistry.isExpired(pendingHandshake, System.currentTimeMillis())) {
            PendingHandshakeRegistry.cleanupExpiredEntries();
            return ValidationResult.handshakeTimedOut(pendingHandshake.username());
        }

        VerifiedKey verifiedKey = HandshakeCryptoCompat.verifyAndComputeServerHash(
                connection,
                pendingHandshake.username(),
                pendingHandshake.cryptoState(),
                packet);
        if (!verifiedKey.valid()) {
            return ValidationResult.invalidChallenge(pendingHandshake.username());
        }

        return ValidationResult.readyForHasJoined(
                pendingHandshake.username(),
                pendingHandshake.profileId(),
                verifiedKey.serverHash(),
                verifiedKey.encryptionPayload(),
                pendingHandshake.createdAt());
    }

    /**
     * 根据服务端 {@code prevent-proxy-connections} 配置解析待传递给 Mojang {@code hasJoined}
     * 的客户端 IP（与原版 {@code ServerLoginPacketListenerImpl} 一致）。
     */
    static InetAddress resolveClientAddress(boolean preventProxyConnections, SocketAddress remoteAddress) {
        if (preventProxyConnections && remoteAddress instanceof InetSocketAddress inetSocketAddress) {
            return inetSocketAddress.getAddress();
        }
        return null;
    }

    /** 委托网络层发起 hasJoined 会话校验，按服务端代理检测配置附带客户端 IP。 */
    public static CompletableFuture<MojangClient.HasJoinedResult> requestHasJoined(
            MinecraftServer server,
            Connection connection,
            ValidationResult result) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(result, "result");
        InetAddress clientAddress = resolveClientAddress(
                server.getPreventProxyConnections(),
                connection.getRemoteAddress());
        return MojangClient.requestHasJoined(result.username(), result.serverHash(), clientAddress);
    }

    /** 委托网络层发起 hasJoined 会话校验（不附带客户端 IP）。 */
    public static CompletableFuture<MojangClient.HasJoinedResult> requestHasJoined(ValidationResult result) {
        return MojangClient.requestHasJoined(result.username(), result.serverHash(), null);
    }

    public static GameProfile createOfflineProfile(String username) {
        return UUIDUtil.createOfflineProfile(username);
    }

    public static void clear(Connection connection) {
        PendingHandshakeRegistry.clear(connection);
    }

    record BeginHandshake(Packet<?> packet, Object cryptoState) {
    }

    record VerifiedKey(boolean valid, String serverHash, Object encryptionPayload) {
        static VerifiedKey invalid() {
            return new VerifiedKey(false, "", null);
        }

        static VerifiedKey valid(String serverHash, Object encryptionPayload) {
            return new VerifiedKey(true, serverHash, encryptionPayload);
        }
    }

    public static final class HandshakeCryptoException extends Exception {
        public HandshakeCryptoException(Throwable cause) {
            super(cause);
        }
    }

    public record ValidationResult(
            String username,
            UUID profileId,
            String serverHash,
            Object encryptionPayload,
            Status status,
            AuthLocalizedText failureReason,
            long createdAt) {
        public boolean ready() {
            return status == Status.READY;
        }

        public static ValidationResult readyForHasJoined(
                String username,
                UUID profileId,
                String serverHash,
                Object encryptionPayload,
                long createdAt) {
            return new ValidationResult(
                    username,
                    profileId,
                    serverHash,
                    encryptionPayload,
                    Status.READY,
                    null,
                    createdAt);
        }

        public static ValidationResult invalidChallenge(String username) {
            return new ValidationResult(
                    username,
                    null,
                    "",
                    null,
                    Status.INVALID_CHALLENGE,
                    AuthLocalizedText.of("auth.validation.reason.client_verification_failed"),
                    0L);
        }

        public static ValidationResult handshakeTimedOut(String username) {
            return new ValidationResult(
                    username,
                    null,
                    "",
                    null,
                    Status.HANDSHAKE_TIMED_OUT,
                    AuthLocalizedText.of("auth.validation.reason.handshake_timed_out"),
                    0L);
        }

        public static ValidationResult missingPending() {
            return new ValidationResult(
                    "",
                    null,
                    "",
                    null,
                    Status.MISSING_PENDING,
                    null,
                    0L);
        }

        public enum Status {
            READY,
            MISSING_PENDING,
            HANDSHAKE_TIMED_OUT,
            INVALID_CHALLENGE
        }
    }
}
