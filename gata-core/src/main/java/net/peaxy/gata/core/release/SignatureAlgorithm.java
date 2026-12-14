package net.peaxy.gata.core.release;

import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.EdECPublicKey;

/**
 * The algorithms a manifest may be signed with, both in every JDK since 15, so neither side needs
 * a crypto library. Ed25519 is the default: small keys, deterministic signatures, no parameters to
 * get wrong. ECDSA P-256 is accepted for keys held in a KMS or HSM that offers only NIST curves.
 */
public enum SignatureAlgorithm {

    /** Ed25519 (RFC 8032) over the manifest's bytes. */
    ED25519("Ed25519"),
    /** ECDSA on P-256 with SHA-256; the signature is the DER sequence of r and s, as the JDK writes it. */
    ECDSA_P256("SHA256withECDSA");

    private final String jcaName;

    SignatureAlgorithm(String jcaName) {
        this.jcaName = jcaName;
    }

    /** The name in {@code manifest.sig} and for {@link java.security.Signature#getInstance}. */
    public String jcaName() {
        return jcaName;
    }

    public static SignatureAlgorithm ofName(String name) {
        for (SignatureAlgorithm a : values()) {
            if (a.jcaName.equals(name)) {
                return a;
            }
        }
        throw new IllegalArgumentException("Unknown signature algorithm: " + name);
    }

    /** The algorithm a key signs with; P-256 is the only curve accepted for ECDSA. */
    public static SignatureAlgorithm of(PublicKey key) {
        if (key instanceof EdECPublicKey ed && "Ed25519".equals(ed.getParams().getName())) {
            return ED25519;
        }
        if (key instanceof ECPublicKey ec && SigningKeys.isP256(ec.getParams())) {
            return ECDSA_P256;
        }
        throw new IllegalArgumentException("Only Ed25519 and ECDSA P-256 keys are accepted, not " + key.getAlgorithm()
                + (key instanceof ECPublicKey ? " on another curve" : ""));
    }
}
