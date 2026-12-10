package io.github.truscdo.mixauth.login;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.AuthLogger;
import io.github.truscdo.mixauth.AuthServerConfig;
import io.github.truscdo.mixauth.KnownPlayerService;
import io.github.truscdo.mixauth.LogUtil;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.db.OfflineClientAliasDao;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import io.github.truscdo.mixauth.offline.OfflineAuthService;
import io.github.truscdo.mixauth.offline.PlayerIdentityService;
import io.github.truscdo.mixauth.online.OnlineAuthService;
import io.github.truscdo.mixauth.validation.MojangClient;
import io.github.truscdo.mixauth.validation.MojangClient.HasJoinedResult;
import io.github.truscdo.mixauth.validation.MojangClient.PreLoginCheckResult;
import io.github.truscdo.mixauth.validation.OfflineModeDetector;
import io.github.truscdo.mixauth.validation.OnlineHandshakeValidationService;
import io.github.truscdo.mixauth.validation.OnlineHandshakeValidationService.HandshakeCryptoException;
import io.github.truscdo.mixauth.validation.OnlineHandshakeValidationService.ValidationResult;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import net.minecraft.server.MinecraftServer;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 版本无关的登录阶段协调器：承载离线/正版身份路由、防重放与断连竞态保护、
 * 离线封禁门禁、Mojang 预检与会话验证结果处理以及登录上下文交接。
 */
public final class LoginFlowCoordinator {
    private static final AuthLogger AUTH_LOGGER = LogUtil.getLogger("login");

    private final LoginListenerBridge bridge;
    private volatile boolean disconnected;
    private final AtomicBoolean helloReceived = new AtomicBoolean(false);
    private final AtomicBoolean keyReceived = new AtomicBoolean(false);

    public LoginFlowCoordinator(LoginListenerBridge bridge) {
        this.bridge = Objects.requireNonNull(bridge, "bridge");
    }

    /**
     * 处理 {@code ServerboundHelloPacket}；仅当拦截生效（离线模式服务器）时返回 {@code true}。
     */
    public boolean handleHello(ServerboundHelloPacket packet) {
        MinecraftServer server = this.bridge.mixAuth$server();
        if (!OnlineHandshakeValidationService.shouldIntercept(server)) {
            return false;
        }

        if (isConnectionClosed()) {
            return true;
        }

        Connection connection = this.bridge.mixAuth$connection();
        if (!this.helloReceived.compareAndSet(false, true)) {
            AUTH_LOGGER.warn("Duplicate Login Start packet from {} (existing user={}), disconnecting",
                    connection.getRemoteAddress(), this.bridge.mixAuth$requestedUsername());
            this.bridge.mixAuth$disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
            return true;
        }

        String username = packet.name();
        UUID clientUuid = packet.profileId();
        if (clientUuid == null || !PlayerIdentityService.isAllowedUsername(username)) {
            AUTH_LOGGER.warn("Invalid Login Start identity from {}: usernameLength={}, clientUuid={}",
                    connection.getRemoteAddress(),
                    username == null ? -1 : username.length(),
                    clientUuid);
            this.bridge.mixAuth$disconnect(AuthTranslations.componentForConfiguredLanguage(
                    "auth.validation.reason.missing_username"));
            return true;
        }

        LoginRequestIdentity identity;
        try {
            // 一个 Login Start 只创建一次 canonical profile 与不可变身份快照，所有下游路径复用它。
            GameProfile canonicalOfflineProfile = PlayerIdentityService.createOfflineProfile(username);
            identity = LoginRequestIdentity.create(username, clientUuid, canonicalOfflineProfile);
        } catch (RuntimeException runtimeException) {
            AUTH_LOGGER.warn("Failed to create canonical offline profile for {}", username, runtimeException);
            this.bridge.mixAuth$disconnect(AuthTranslations.componentForConfiguredLanguage(
                    "auth.validation.reason.mojang_data_error"));
            return true;
        }

        this.bridge.mixAuth$setRequestedUsername(identity.username());

        // 1. 只查询 clientUuid 对应的完整 known_players 记录。
        var knownPlayer = KnownPlayerService.findKnownPlayer(identity.requestedProfileId());
        if (knownPlayer != null) {
            OnlineAuthService.LoginMode knownMode = OnlineAuthService.LoginMode.valueOf(knownPlayer.loginMode());
            AUTH_LOGGER.debug("Known player {} routed by client UUID login mode: {}", identity.username(), knownMode);
            if (knownMode == OnlineAuthService.LoginMode.ONLINE) {
                // ONLINE 优先级最高；后续握手/hasJoined 失败时只拒绝，不降级。
                beginOnlineHandshake(identity, packet);
                return true;
            }
            if (identity.requestedProfileId().equals(identity.canonicalOfflineUuid())) {
                enterOfflineGate(identity);
                return true;
            }
        }

        // 2. 查询精确的 canonicalOfflineUuid + clientUuid alias。
        OfflineClientAliasDao.OfflineClientAliasEntry alias = KnownPlayerService.findOfflineClientAlias(
                identity.canonicalOfflineUuid(), identity.requestedProfileId());
        if (alias != null && identity.username().equalsIgnoreCase(alias.username())) {
            AUTH_LOGGER.debug("Offline player {} routed by client UUID alias", identity.username());
            enterOfflineGate(identity);
            return true;
        }

        // 3. 离线模式 UUID 本地检测：已确认的离线 UUID 跳过 Mojang API。
        OfflineModeDetector.CheckResult detection = OfflineModeDetector.check(
                identity.username(), identity.requestedProfileId());
        if (detection.isConfirmed()) {
            AUTH_LOGGER.debug("Offline UUID confirmed locally for {} ({}), skipping Mojang pre-check",
                    identity.username(), detection.type());
            enterOfflineGate(identity);
            return true;
        }

        // 4. 未知身份执行 Mojang 预检查；API 异常由回调路径直接拒绝。
        MojangClient.asyncPreLoginCheck(identity.username(), identity.requestedProfileId())
                .whenComplete((result, throwable) -> executeOnServer(identity.username(), () -> {
                    if (isConnectionClosed()) {
                        AUTH_LOGGER.debug("auth precheck result ignored — client already disconnected");
                        return;
                    }

                    if (throwable != null) {
                        Throwable cause = unwrapCompletion(throwable);
                        if (cause instanceof RejectedExecutionException) {
                            AUTH_LOGGER.debug("Precheck rejected by saturated executor for {}", identity.username());
                        } else {
                            AUTH_LOGGER.warn("Precheck failed for {}: {}",
                                    identity.username(), LogUtil.summarizeThrowable(cause));
                            AUTH_LOGGER.debug("Precheck failure detail for {}", identity.username(), cause);
                        }
                        disconnectBeforeHandshake(
                                AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"));
                        return;
                    }

                    switch (result) {
                        case PreLoginCheckResult.Online r -> beginOnlineHandshake(identity, packet);
                        case PreLoginCheckResult.RateLimitedFallback r -> {
                            AUTH_LOGGER.debug(
                                    "Mojang profile lookup rate limited; routing {} to online handshake via offline-UUID classification fallback",
                                    identity.username());
                            beginOnlineHandshake(identity, packet);
                        }
                        case PreLoginCheckResult.Offline r -> {
                            AUTH_LOGGER.debug("Precheck routing {} to offline login", identity.username());
                            enterOfflineGate(identity);
                        }
                        case PreLoginCheckResult.Disconnect r -> {
                            AUTH_LOGGER.debug("Precheck disconnect for {}: {}",
                                    identity.username(), failureText(r.reason()));
                            disconnectBeforeHandshake(r.reason());
                        }
                    }
                }));
        return true;
    }

    /**
     * 处理 {@code ServerboundKeyPacket}；正版服放行返回 {@code false}，离线服接管并返回 {@code true}。
     */
    public boolean handleKey(ServerboundKeyPacket packet) {
        MinecraftServer server = this.bridge.mixAuth$server();
        // 正版服：vanilla 全程自管，必须放行，否则会破坏 vanilla 在线验证
        if (!OnlineHandshakeValidationService.shouldIntercept(server)) {
            return false;
        }

        // 离线服：key 包一律由本 Mod 接管，vanilla handleKey 永不执行
        if (isConnectionClosed()) {
            return true;
        }

        Connection connection = this.bridge.mixAuth$connection();
        if (!this.keyReceived.compareAndSet(false, true)) {
            OnlineHandshakeValidationService.clear(connection);
            AUTH_LOGGER.warn("Duplicate key packet from {} ({}), disconnecting",
                    this.bridge.mixAuth$requestedUsername(), connection.getRemoteAddress());
            this.bridge.mixAuth$disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
            return true;
        }

        try {
            ValidationResult validationResult = OnlineHandshakeValidationService.handleKey(connection, packet);
            if (validationResult.status() == ValidationResult.Status.MISSING_PENDING) {
                AUTH_LOGGER.warn("Unexpected key packet from {}, no pending handshake",
                        this.bridge.mixAuth$requestedUsername());
                this.bridge.mixAuth$disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
                return true;
            }
            if (!validationResult.ready()) {
                AUTH_LOGGER.warn("Key validation failed for {}: {}",
                        validationResult.username(), failureText(validationResult.failureReason()));
                this.bridge.mixAuth$disconnect(AuthTranslations.componentForConfiguredLanguage(
                        "auth.validation.failed_with_reason",
                        failureText(validationResult.failureReason())));
                return true;
            }

            OnlineHandshakeValidationService.requestHasJoined(server, connection, validationResult)
                    .whenComplete((result, throwable) -> executeOnServer(
                            validationResult.username(),
                            () -> finishValidation(validationResult, result, throwable)));
        } catch (HandshakeCryptoException cryptException) {
            OnlineHandshakeValidationService.clear(connection);
            AUTH_LOGGER.error("Failed to process online authentication key response", cryptException.getCause());
            this.bridge.mixAuth$disconnect(AuthTranslations
                    .componentForConfiguredLanguage("auth.validation.reason.client_verification_failed"));
        } catch (RuntimeException runtimeException) {
            OnlineHandshakeValidationService.clear(connection);
            AUTH_LOGGER.error("Unexpected failure while processing online authentication key response",
                    runtimeException);
            this.bridge.mixAuth$disconnect(
                    AuthTranslations.componentForConfiguredLanguage("auth.validation.reason.server_internal_error"));
        }
        return true;
    }

    public void onServerDisconnect() {
        if (!OnlineHandshakeValidationService.shouldIntercept(this.bridge.mixAuth$server())) {
            return;
        }
        markDisconnectedAndCleanup();
    }

    public void onConnectionClosed() {
        markDisconnectedAndCleanup();
    }

    private void markDisconnectedAndCleanup() {
        this.disconnected = true;
        this.bridge.mixAuth$clearPendingCryptoState();
        Connection connection = this.bridge.mixAuth$connection();
        OnlineHandshakeValidationService.clear(connection);
        LoginContexts.clear(connection);
    }

    private boolean isConnectionClosed() {
        return this.disconnected || !this.bridge.mixAuth$connection().isConnected();
    }

    private void executeOnServer(String username, Runnable task) {
        try {
            this.bridge.mixAuth$server().execute(task);
        } catch (RejectedExecutionException rejectedExecutionException) {
            OnlineHandshakeValidationService.clear(this.bridge.mixAuth$connection());
            AUTH_LOGGER.debug("Server executor rejected async login callback for {} (server shutting down?)",
                    username);
        }
    }

    private void finishValidation(ValidationResult validationResult, HasJoinedResult result, Throwable throwable) {
        Connection connection = this.bridge.mixAuth$connection();
        OnlineHandshakeValidationService.clear(connection);

        if (isConnectionClosed()) {
            AUTH_LOGGER.debug("finishValidation skipped — client already disconnected");
            return;
        }

        if (throwable != null) {
            Throwable cause = unwrapCompletion(throwable);
            if (cause instanceof RejectedExecutionException) {
                AUTH_LOGGER.debug("Online validation rejected by saturated executor for {}",
                        validationResult.username());
            } else {
                AUTH_LOGGER.warn("Online validation request failed for {}: {}",
                        validationResult.username(), LogUtil.summarizeThrowable(cause));
                AUTH_LOGGER.debug("Online validation failure detail for {}", validationResult.username(), cause);
            }
            disconnectAfterOnlineValidationFailure(
                    validationResult.username(),
                    AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"),
                    true);
            return;
        }

        if (result == null) {
            disconnectAfterOnlineValidationFailure(
                    validationResult.username(),
                    AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"),
                    false);
            return;
        }

        if (result.success()) {
            GameProfile profile = result.profile();
            if (profile == null) {
                disconnectAfterOnlineValidationFailure(
                        result.username(),
                        AuthLocalizedText.of("auth.validation.reason.mojang_data_error"),
                        false);
                return;
            }

            AUTH_LOGGER.debug("Validation continuing online login for {}", ProfileCompat.name(profile));
            if (!completeLoginHandoff(
                    OnlineAuthService.LoginMode.ONLINE,
                    validationResult.profileId(),
                    profile)) {
                return;
            }
            this.bridge.mixAuth$finishOnlineLogin(profile, validationResult.encryptionPayload());
            return;
        }

        disconnectAfterOnlineValidationFailure(result.username(), result.failureReason(), true);
    }

    private void enterOfflineGate(LoginRequestIdentity identity) {
        if (isConnectionClosed()) {
            AUTH_LOGGER.debug("OfflineGate skipped — client already disconnected");
            return;
        }

        GameProfile canonicalOfflineProfile = identity.canonicalOfflineProfile();
        UUID canonicalOfflineUuid = identity.canonicalOfflineUuid();
        long remainingBlockedMillis = OfflineAuthService.getOfflineLoginBlockRemainingMillis(canonicalOfflineUuid);
        if (remainingBlockedMillis > 0L) {
            AUTH_LOGGER.debug("OfflineGate rejected temporarily blocked player {}", identity.username());
            this.bridge.mixAuth$disconnect(AuthTranslations.componentForConfiguredLanguage(
                    "auth.error.offline_temporarily_blocked",
                    OfflineAuthService.formatDuration(AuthServerConfig.defaultLanguage(), remainingBlockedMillis)));
            return;
        }

        AUTH_LOGGER.debug("OfflineGate accepted {}", identity.username());
        if (!completeLoginHandoff(
                OnlineAuthService.LoginMode.OFFLINE,
                identity.requestedProfileId(),
                canonicalOfflineProfile)) {
            return;
        }
        this.bridge.mixAuth$finishOfflineLogin(canonicalOfflineProfile);
    }

    private boolean completeLoginHandoff(
            OnlineAuthService.LoginMode mode,
            UUID requestedProfileId,
            GameProfile authenticatedProfile) {
        Connection connection = this.bridge.mixAuth$connection();
        try {
            boolean published = mode == OnlineAuthService.LoginMode.ONLINE
                    ? LoginHandoffService.completeOnlineLogin(
                            connection, requestedProfileId, authenticatedProfile)
                    : LoginHandoffService.completeOfflineLogin(
                            connection, requestedProfileId, authenticatedProfile);
            if (published) {
                return true;
            }
            AUTH_LOGGER.error(
                    "Refused duplicate login context for {} from {}",
                    ProfileCompat.name(authenticatedProfile),
                    connection.getRemoteAddress());
        } catch (RuntimeException runtimeException) {
            AUTH_LOGGER.error(
                    "Failed to complete login handoff for {} from {}",
                    ProfileCompat.name(authenticatedProfile),
                    connection.getRemoteAddress(),
                    runtimeException);
        }
        this.bridge.mixAuth$disconnect(AuthTranslations.componentForConfiguredLanguage(
                "auth.validation.reason.server_internal_error"));
        return false;
    }

    private void disconnectAfterOnlineValidationFailure(
            String username,
            AuthLocalizedText failureReason,
            boolean underlyingAlreadyLogged) {
        String suffix = failureText(failureReason);
        if (underlyingAlreadyLogged) {
            AUTH_LOGGER.debug(
                    "Validation failed after online handshake for {}; disconnecting without offline fallback: {}",
                    username, suffix);
        } else {
            AUTH_LOGGER.warn(
                    "Validation failed after online handshake for {}; disconnecting without offline fallback: {}",
                    username, suffix);
        }
        disconnectBeforeHandshake(suffix);
    }

    private static Throwable unwrapCompletion(Throwable throwable) {
        if (throwable instanceof CompletionException && throwable.getCause() != null) {
            return throwable.getCause();
        }
        return throwable;
    }

    private void beginOnlineHandshake(LoginRequestIdentity identity, ServerboundHelloPacket packet) {
        if (isConnectionClosed()) {
            return;
        }
        Connection connection = this.bridge.mixAuth$connection();
        try {
            Packet<?> handshakePacket = OnlineHandshakeValidationService.beginValidation(
                    this.bridge.mixAuth$server(),
                    connection,
                    packet,
                    this.bridge.mixAuth$handshakeServerId());
            if (isConnectionClosed()) {
                OnlineHandshakeValidationService.clear(connection);
                return;
            }
            connection.send(handshakePacket);
        } catch (RuntimeException runtimeException) {
            OnlineHandshakeValidationService.clear(connection);
            AUTH_LOGGER.error("Failed to start online authentication handshake for {}", identity.username(),
                    runtimeException);
            this.bridge.mixAuth$disconnect(AuthTranslations.componentForConfiguredLanguage(
                    "auth.validation.reason.server_internal_error"));
        }
    }

    private void disconnectBeforeHandshake(AuthLocalizedText failureReason) {
        disconnectBeforeHandshake(failureText(failureReason));
    }

    private void disconnectBeforeHandshake(String failureReason) {
        this.bridge.mixAuth$disconnect(
                AuthTranslations.componentForConfiguredLanguage("auth.validation.failed_with_reason", failureReason));
    }

    private static String failureText(AuthLocalizedText failureReason) {
        if (failureReason == null || failureReason.isMissing()) {
            return AuthTranslations.textForConfiguredLanguage("auth.validation.reason.server_internal_error");
        }

        return failureReason.textForConfiguredLanguage();
    }
}
