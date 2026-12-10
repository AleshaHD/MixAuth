package io.github.truscdo.mixauth.validation;

import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.ClientboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Crypt;
import net.minecraft.util.CryptException;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.util.Objects;

/**
 * 版本无关的正版握手密码学适配器（主目录基础版，覆盖 &lt; 26.4：RSA-1024 + AES/CFB8）。
 */
public final class HandshakeCryptoCompat {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private HandshakeCryptoCompat() {
    }

    static OnlineHandshakeValidationService.BeginHandshake beginHandshake(
            MinecraftServer server,
            Connection connection,
            String serverId) {
        KeyPair keyPair = Objects.requireNonNull(server.getKeyPair(), "server keyPair");
        byte[] challenge = new byte[4];
        SECURE_RANDOM.nextBytes(challenge);
        ClientboundHelloPacket packet = new ClientboundHelloPacket(
                serverId, keyPair.getPublic().getEncoded(), challenge, true);
        return new OnlineHandshakeValidationService.BeginHandshake(
                packet, new RsaHandshakeState(keyPair, challenge, serverId));
    }

    static OnlineHandshakeValidationService.VerifiedKey verifyAndComputeServerHash(
            Connection connection,
            String username,
            Object cryptoState,
            ServerboundKeyPacket packet) throws OnlineHandshakeValidationService.HandshakeCryptoException {
        RsaHandshakeState state = (RsaHandshakeState) cryptoState;
        try {
            SecretKey secretKey = packet.getSecretKey(state.keyPair().getPrivate());
            boolean challengeValid = packet.isChallengeValid(
                    state.challenge(),
                    state.keyPair().getPrivate());
            if (!challengeValid) {
                return OnlineHandshakeValidationService.VerifiedKey.invalid();
            }

            Cipher decryptCipher = Crypt.getCipher(Cipher.DECRYPT_MODE, secretKey);
            Cipher encryptCipher = Crypt.getCipher(Cipher.ENCRYPT_MODE, secretKey);
            connection.setEncryptionKey(decryptCipher, encryptCipher);

            String serverHash = new BigInteger(
                    Crypt.digestData(
                            state.serverId(),
                            state.keyPair().getPublic(),
                            secretKey))
                    .toString(16);
            return OnlineHandshakeValidationService.VerifiedKey.valid(serverHash, null);
        } catch (CryptException cryptException) {
            throw new OnlineHandshakeValidationService.HandshakeCryptoException(cryptException);
        }
    }

    private record RsaHandshakeState(KeyPair keyPair, byte[] challenge, String serverId) {
    }
}
