package net.peaxy.gata.core.release;

import java.util.Base64;
import java.util.regex.Pattern;

/**
 * {@code manifest.sig}: a detached signature over the exact bytes of {@code manifest.json}. The
 * manifest lists every other entry's SHA-256, so the signature covers the whole package.
 *
 * @param algorithm {@code Ed25519} or {@code SHA256withECDSA}
 * @param keyId     first 16 hex characters of the SHA-256 of the public key's DER SubjectPublicKeyInfo
 * @param signature base64 of the signature bytes
 */
public record SignatureDocument(String algorithm, String keyId, String signature) {

    private static final Pattern KEY_ID = Pattern.compile("[0-9a-f]{16}");

    public SignatureDocument {
        SignatureAlgorithm.ofName(algorithm);
        if (keyId == null || !KEY_ID.matcher(keyId).matches()) {
            throw new IllegalArgumentException("keyId must be 16 lowercase hex characters: " + keyId);
        }
        Require.text(signature, "signature");
        bytesOf(signature);
    }

    public SignatureAlgorithm signatureAlgorithm() {
        return SignatureAlgorithm.ofName(algorithm);
    }

    public byte[] signatureBytes() {
        return bytesOf(signature);
    }

    private static byte[] bytesOf(String base64) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The signature is not base64", e);
        }
    }
}
