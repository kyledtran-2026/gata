package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Map;
import java.util.Optional;

/**
 * Decides whether a package's manifest may be trusted (format section 5): a signature that is
 * present must verify against a trusted key, whatever the settings; an unsigned package is
 * accepted only when signatures are not required. Run before {@link ReleaseValidator} (or a
 * feedback bundle's validation): the validator proves the package matches its manifest, and this
 * proves who wrote the manifest. Release and feedback manifests are signed the same way.
 */
public final class ManifestVerifier {

    /** What verification found. {@code keyId} is null for an accepted unsigned package. */
    public record Verification(boolean signed, @Nullable String keyId) {

        static final Verification UNSIGNED = new Verification(false, null);
    }

    private final Map<String, PublicKey> trusted;
    private final boolean requireSignature;

    /**
     * @param trusted          public keys by key id, as {@link SigningKeys#loadTrusted} returns them
     * @param requireSignature false only while a deployment runs without signing (prototype, development)
     */
    public ManifestVerifier(Map<String, PublicKey> trusted, boolean requireSignature) {
        this.trusted = Map.copyOf(trusted);
        this.requireSignature = requireSignature;
        if (requireSignature && trusted.isEmpty()) {
            throw new IllegalArgumentException("Signatures are required but no key is trusted");
        }
        this.trusted.forEach((id, key) -> {
            if (!id.equals(SigningKeys.keyId(key))) {
                throw new IllegalArgumentException("Trusted key listed as " + id + " has id " + SigningKeys.keyId(key));
            }
        });
    }

    public Verification verify(PackageReader pkg) {
        return verify(pkg.manifestBytes(), pkg.signature());
    }

    /**
     * @throws ReleaseException.Unsigned         no signature, and signatures are required
     * @throws ReleaseException.SignatureInvalid an unreadable signature document, an untrusted key, an
     *                                           algorithm that is not the key's, or a signature that does not verify
     */
    public Verification verify(byte[] manifestBytes, Optional<byte[]> signatureEntry) {
        if (signatureEntry.isEmpty()) {
            if (requireSignature) {
                throw new ReleaseException.Unsigned();
            }
            return Verification.UNSIGNED;
        }
        SignatureDocument doc;
        try {
            doc = ReleaseJson.read(PackagePaths.SIGNATURE, signatureEntry.get(), SignatureDocument.class);
        } catch (ReleaseException.Corrupt e) {
            throw new ReleaseException.SignatureInvalid("The signature document cannot be read: " + e.getMessage(), e);
        }
        PublicKey key = trusted.get(doc.keyId());
        if (key == null) {
            throw new ReleaseException.SignatureInvalid("Signed by key " + doc.keyId()
                    + ", which this install does not trust", null);
        }
        // The key decides the algorithm; a document may not choose a weaker or different one.
        SignatureAlgorithm algorithm = SignatureAlgorithm.of(key);
        if (doc.signatureAlgorithm() != algorithm) {
            throw new ReleaseException.SignatureInvalid("Key " + doc.keyId() + " signs with " + algorithm.jcaName()
                    + ", not " + doc.algorithm(), null);
        }
        boolean valid;
        try {
            Signature s = Signature.getInstance(algorithm.jcaName());
            s.initVerify(key);
            s.update(manifestBytes);
            valid = s.verify(doc.signatureBytes());
        } catch (GeneralSecurityException e) {
            // A malformed ECDSA signature (bad DER) surfaces as SignatureException.
            throw new ReleaseException.SignatureInvalid("The signature by key " + doc.keyId() + " cannot be checked: "
                    + e.getMessage(), e);
        }
        if (!valid) {
            throw new ReleaseException.SignatureInvalid("The manifest does not match its signature by key "
                    + doc.keyId() + "; it was changed after signing", null);
        }
        return new Verification(true, doc.keyId());
    }
}
