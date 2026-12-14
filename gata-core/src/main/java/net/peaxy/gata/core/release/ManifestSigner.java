package net.peaxy.gata.core.release;

import java.security.GeneralSecurityException;
import java.security.Signature;
import java.util.Base64;

/**
 * Signs manifests with one key pair. Holds the private key; the application creates one from its
 * configured key files and never logs it.
 */
public final class ManifestSigner {

    private final SigningKeys.KeyPair keys;

    public ManifestSigner(SigningKeys.KeyPair keys) {
        this.keys = Require.nonNull(keys, "keys");
    }

    public String keyId() {
        return keys.keyId();
    }

    public SignatureAlgorithm algorithm() {
        return keys.algorithm();
    }

    /** The signature document over exactly these manifest bytes. */
    public SignatureDocument sign(byte[] manifestBytes) {
        try {
            Signature s = Signature.getInstance(keys.algorithm().jcaName());
            s.initSign(keys.privateKey());
            s.update(manifestBytes);
            return new SignatureDocument(keys.algorithm().jcaName(), keys.keyId(),
                    Base64.getEncoder().encodeToString(s.sign()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Signing with key " + keys.keyId() + " failed", e);
        }
    }

    /** {@code manifest.sig} as written to the package. */
    public byte[] signatureEntry(byte[] manifestBytes) {
        return ReleaseJson.writeBytes(sign(manifestBytes));
    }

    @Override
    public String toString() {
        return "ManifestSigner[keyId=" + keys.keyId() + ", algorithm=" + keys.algorithm() + "]";
    }
}
