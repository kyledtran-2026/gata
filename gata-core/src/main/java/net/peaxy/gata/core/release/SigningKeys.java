package net.peaxy.gata.core.release;

import net.peaxy.gata.core.util.Hashes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads signing keys from PEM files, the form {@code openssl genpkey} and {@code openssl pkey
 * -pubout} write: an unencrypted PKCS#8 private key and an X.509 SubjectPublicKeyInfo public key.
 * A key's id is derived from its public key, so it never has to be configured and cannot disagree
 * with the key.
 *
 * <p>Problems here are configuration errors, reported as {@link IllegalArgumentException} with the
 * file and the reason, not package errors.
 */
public final class SigningKeys {

    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN ([A-Z ]+)-----\\s*([A-Za-z0-9+/=\\s]+?)\\s*-----END \\1-----");
    private static final List<String> KEY_ALGORITHMS = List.of("Ed25519", "EC");
    private static final ECParameterSpec P256 = p256();

    private SigningKeys() {
    }

    /** A private key with the public key it belongs to, and the id of that public key. */
    public record KeyPair(PrivateKey privateKey, PublicKey publicKey, String keyId, SignatureAlgorithm algorithm) {
    }

    /**
     * Loads a signing key pair and proves the two halves belong together by signing and verifying
     * a test message. The public key is needed beside the private one because the JDK cannot
     * derive an Ed25519 public key from its private key, and the signature names the public key.
     */
    public static KeyPair loadKeyPair(Path privatePem, Path publicPem) throws IOException {
        PrivateKey privateKey = privateKey(read(privatePem), privatePem.toString());
        PublicKey publicKey = publicKey(read(publicPem), publicPem.toString());
        SignatureAlgorithm algorithm = SignatureAlgorithm.of(publicKey);
        byte[] probe = "gata-release key pair check".getBytes(StandardCharsets.UTF_8);
        try {
            java.security.Signature s = java.security.Signature.getInstance(algorithm.jcaName());
            s.initSign(privateKey);
            s.update(probe);
            byte[] signature = s.sign();
            s.initVerify(publicKey);
            s.update(probe);
            if (!s.verify(signature)) {
                throw new IllegalArgumentException(privatePem + " and " + publicPem + " are not one key pair");
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException(privatePem + " and " + publicPem + " are not one key pair: "
                    + e.getMessage(), e);
        }
        return new KeyPair(privateKey, publicKey, keyId(publicKey), algorithm);
    }

    /** Public keys an install trusts, by key id. A key listed twice is kept once. */
    public static Map<String, PublicKey> loadTrusted(Collection<Path> publicPems) throws IOException {
        Map<String, PublicKey> trusted = new LinkedHashMap<>();
        for (Path p : publicPems) {
            PublicKey key = publicKey(read(p), p.toString());
            SignatureAlgorithm.of(key);
            trusted.put(keyId(key), key);
        }
        return trusted;
    }

    /** First 16 hex characters of the SHA-256 of the key's DER SubjectPublicKeyInfo. */
    public static String keyId(PublicKey key) {
        return Hashes.sha256Hex(key.getEncoded()).substring(0, 16);
    }

    public static PublicKey publicKey(String pem, String source) {
        byte[] der = der(pem, "PUBLIC KEY", source);
        for (String algorithm : KEY_ALGORITHMS) {
            try {
                return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(der));
            } catch (InvalidKeySpecException e) {
                // Not this algorithm; try the next.
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalArgumentException(source + " holds no Ed25519 or EC public key");
    }

    public static PrivateKey privateKey(String pem, String source) {
        if (pem.contains("ENCRYPTED PRIVATE KEY")) {
            throw new IllegalArgumentException(source + " is encrypted; GATA reads an unencrypted PKCS#8 key and "
                    + "relies on file permissions or a secret store to protect it");
        }
        byte[] der = der(pem, "PRIVATE KEY", source);
        for (String algorithm : KEY_ALGORITHMS) {
            try {
                return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(der));
            } catch (InvalidKeySpecException e) {
                // Not this algorithm; try the next.
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalArgumentException(source + " holds no Ed25519 or EC private key in PKCS#8 form");
    }

    /** PEM text of a public key, as {@code openssl pkey -pubout} writes it. */
    public static String toPem(PublicKey key) {
        return pem("PUBLIC KEY", key.getEncoded());
    }

    /** PEM text of a private key in PKCS#8, as {@code openssl genpkey} writes it. */
    public static String toPem(PrivateKey key) {
        return pem("PRIVATE KEY", key.getEncoded());
    }

    static boolean isP256(ECParameterSpec params) {
        return params.getCurve().equals(P256.getCurve()) && params.getOrder().equals(P256.getOrder())
                && params.getGenerator().equals(P256.getGenerator()) && params.getCofactor() == P256.getCofactor();
    }

    private static byte[] der(String pem, String type, String source) {
        Matcher m = PEM.matcher(pem);
        while (m.find()) {
            if (m.group(1).equals(type)) {
                try {
                    return Base64.getMimeDecoder().decode(m.group(2));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(source + ": the " + type + " block is not base64", e);
                }
            }
        }
        throw new IllegalArgumentException(source + " has no -----BEGIN " + type + "----- block");
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.US_ASCII);
    }

    private static ECParameterSpec p256() {
        try {
            AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
            p.init(new ECGenParameterSpec("secp256r1"));
            return p.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("P-256 is required of every Java runtime", e);
        }
    }
}
