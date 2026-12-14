package net.peaxy.gata.core.release;

import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SigningTest {

    /** RFC 8410, section 10.3: an Ed25519 private key, and section 10.1: its public key. */
    static final String RFC_PRIVATE = """
            -----BEGIN PRIVATE KEY-----
            MC4CAQAwBQYDK2VwBCIEINTuctv5E1hK1bbY8fdp+K06/nwoy/HU++CXqI9EdVhC
            -----END PRIVATE KEY-----
            """;
    static final String RFC_PUBLIC = """
            -----BEGIN PUBLIC KEY-----
            MCowBQYDK2VwAyEAGb9ECWmEzf6FQbrBZ9w7lshQhqowtrbLDFw4rXAxZuE=
            -----END PUBLIC KEY-----
            """;

    private static final byte[] MANIFEST = "{\"format\":\"gata-release\"}".getBytes(StandardCharsets.UTF_8);

    // ---------------------------------------------------------------- keys

    @Test
    void loadsAnOpensslKeyPairAndDerivesItsId() throws IOException {
        Path dir = Files.createTempDirectory("keys");
        // Windows line ends, as a key file edited or copied on Windows has them.
        Path priv = write(dir, "k.key", RFC_PRIVATE.replace("\n", "\r\n"));
        Path pub = write(dir, "k.pub", RFC_PUBLIC);
        SigningKeys.KeyPair keys = SigningKeys.loadKeyPair(priv, pub);
        assertEquals(SignatureAlgorithm.ED25519, keys.algorithm());
        String der = RFC_PUBLIC.lines().filter(l -> !l.startsWith("-----")).reduce("", String::concat);
        assertEquals(Hashes.sha256Hex(Base64.getDecoder().decode(der)).substring(0, 16), keys.keyId());
    }

    @Test
    void refusesHalvesOfTwoKeyPairs() throws Exception {
        Path dir = Files.createTempDirectory("keys");
        Path priv = write(dir, "k.key", RFC_PRIVATE);
        Path otherPub = write(dir, "o.pub", SigningKeys.toPem(ed25519().getPublic()));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SigningKeys.loadKeyPair(priv, otherPub));
        assertTrue(e.getMessage().contains("not one key pair"), e.getMessage());
    }

    @Test
    void refusesKeysItCannotUse() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> SigningKeys.privateKey("""
                -----BEGIN ENCRYPTED PRIVATE KEY-----
                AAAA
                -----END ENCRYPTED PRIVATE KEY-----
                """, "x.key"), "encrypted");
        assertThrows(IllegalArgumentException.class, () -> SigningKeys.publicKey(RFC_PRIVATE, "x.pub"), "wrong block");
        KeyPairGenerator p384 = KeyPairGenerator.getInstance("EC");
        p384.initialize(new ECGenParameterSpec("secp384r1"));
        java.security.PublicKey other = p384.generateKeyPair().getPublic();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> SignatureAlgorithm.of(other));
        assertTrue(e.getMessage().contains("another curve"), e.getMessage());
    }

    @Test
    void pemRoundTrips() throws Exception {
        for (java.security.KeyPair pair : List.of(ed25519(), p256())) {
            assertEquals(pair.getPublic(), SigningKeys.publicKey(SigningKeys.toPem(pair.getPublic()), "t"));
            assertEquals(pair.getPrivate(), SigningKeys.privateKey(SigningKeys.toPem(pair.getPrivate()), "t"));
        }
    }

    // ---------------------------------------------------------------- sign and verify

    @Test
    void bothAlgorithmsSignAndVerify() throws Exception {
        for (java.security.KeyPair pair : List.of(ed25519(), p256())) {
            ManifestSigner signer = signer(pair);
            ManifestVerifier verifier = trusting(pair, true);
            ManifestVerifier.Verification v = verifier.verify(MANIFEST, Optional.of(signer.signatureEntry(MANIFEST)));
            assertTrue(v.signed());
            assertEquals(signer.keyId(), v.keyId());
        }
    }

    @Test
    void aChangedManifestFails() throws Exception {
        java.security.KeyPair pair = ed25519();
        byte[] sig = signer(pair).signatureEntry(MANIFEST);
        byte[] changed = "{\"format\":\"gata-release\" }".getBytes(StandardCharsets.UTF_8);
        ReleaseException.SignatureInvalid e = assertThrows(ReleaseException.SignatureInvalid.class,
                () -> trusting(pair, true).verify(changed, Optional.of(sig)));
        assertTrue(e.getMessage().contains("changed after signing"), e.getMessage());
    }

    @Test
    void anUntrustedKeyFailsEvenWhenSignaturesAreOptional() throws Exception {
        byte[] sig = signer(ed25519()).signatureEntry(MANIFEST);
        ManifestVerifier verifier = trusting(ed25519(), false);
        ReleaseException.SignatureInvalid e = assertThrows(ReleaseException.SignatureInvalid.class,
                () -> verifier.verify(MANIFEST, Optional.of(sig)));
        assertTrue(e.getMessage().contains("does not trust"), e.getMessage());
    }

    @Test
    void theKeyDecidesTheAlgorithm() throws Exception {
        java.security.KeyPair pair = ed25519();
        SignatureDocument real = signer(pair).sign(MANIFEST);
        byte[] relabeled = ReleaseJson.writeBytes(new SignatureDocument("SHA256withECDSA", real.keyId(), real.signature()));
        assertThrows(ReleaseException.SignatureInvalid.class, () -> trusting(pair, true).verify(MANIFEST, Optional.of(relabeled)));
    }

    @Test
    void anUnreadableSignatureDocumentIsInvalidNotCorrupt() throws Exception {
        assertThrows(ReleaseException.SignatureInvalid.class, () -> trusting(ed25519(), false)
                .verify(MANIFEST, Optional.of("{\"algorithm\":\"RSA\"}".getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void aMalformedEcdsaSignatureIsInvalid() throws Exception {
        java.security.KeyPair pair = p256();
        String keyId = SigningKeys.keyId(pair.getPublic());
        byte[] garbage = ReleaseJson.writeBytes(new SignatureDocument("SHA256withECDSA", keyId,
                Base64.getEncoder().encodeToString(new byte[]{1, 2, 3})));
        assertThrows(ReleaseException.SignatureInvalid.class, () -> trusting(pair, true).verify(MANIFEST, Optional.of(garbage)));
    }

    @Test
    void unsignedIsAcceptedOnlyWhenSignaturesAreOptional() throws Exception {
        ManifestVerifier.Verification v = trusting(ed25519(), false).verify(MANIFEST, Optional.empty());
        assertFalse(v.signed());
        assertThrows(ReleaseException.Unsigned.class, () -> trusting(ed25519(), true).verify(MANIFEST, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new ManifestVerifier(Map.of(), true), "required, no keys");
    }

    @Test
    void trustedKeysAreListedByTheirOwnId() throws Exception {
        java.security.KeyPair pair = ed25519();
        assertThrows(IllegalArgumentException.class, () -> new ManifestVerifier(
                Map.of("0123456789abcdef", pair.getPublic()), true));
    }

    // ---------------------------------------------------------------- packages

    @Test
    void aSignedPackageVerifiesAndStillValidates() throws Exception {
        Path dir = Files.createTempDirectory("signed");
        java.security.KeyPair pair = ed25519();
        TestRelease r = new TestRelease();
        Path file = dir.resolve("signed.gata.zip");
        try (ReleaseWriter w = ReleaseWriter.create(file)) {
            w.writeJson(PackagePaths.PROJECT, r.project);
            w.writeNdjson(PackagePaths.DOCUMENTS, r.documents.stream());
            w.writeNdjson(PackagePaths.SECTIONS, r.sections.stream());
            w.writeNdjson(PackagePaths.CHUNKS, r.chunks.stream());
            w.writeNdjson(PackagePaths.QUESTIONS, r.questions.stream());
            w.writeNdjson(PackagePaths.IMAGES, r.images.stream());
            w.writeNdjson(PackagePaths.CHUNK_IMAGES, r.chunkImages.stream());
            w.writeNdjson(PackagePaths.EVALUATION, r.evaluation.stream());
            w.writeVectors(PackagePaths.CONTENT_VECTORS, 4, r.contentVectors.iterator());
            w.writeVectors(PackagePaths.QUESTION_VECTORS, 4, r.questionVectors.iterator());
            for (Map.Entry<String, byte[]> f : r.files.entrySet()) {
                w.writeFile(f.getKey(), TestRelease.stream(f.getValue()));
            }
            w.finish(r.manifest(w.entries()), signer(pair));
        }
        try (ReleasePackage pkg = ReleasePackage.open(file)) {
            assertTrue(trusting(pair, true).verify(pkg).signed());
            ReleaseValidator.validate(pkg, ReleaseValidator.Settings.acceptAll());
        }

        // A manifest edited after signing: the validator alone cannot tell, the verifier can.
        TestRelease.rewrite(file, Map.of(PackagePaths.MANIFEST, b -> new String(b, StandardCharsets.UTF_8)
                .replace("\"channel\":\"QA\"", "\"channel\":\"VALIDATION\"").getBytes(StandardCharsets.UTF_8)), Map.of(), Set.of());
        try (ReleasePackage pkg = ReleasePackage.open(file)) {
            ReleaseValidator.validate(pkg, ReleaseValidator.Settings.acceptAll());
            assertThrows(ReleaseException.SignatureInvalid.class, () -> trusting(pair, false).verify(pkg));
        }
    }

    @Test
    void aSignatureCannotPrecedeItsManifest() throws Exception {
        Path dir = Files.createTempDirectory("order");
        try (ReleaseWriter w = ReleaseWriter.create(dir.resolve("x.zip"))) {
            assertThrows(IllegalStateException.class, () -> w.writeSignature(new byte[]{1}));
        }
    }

    // ---------------------------------------------------------------- helpers

    static java.security.KeyPair ed25519() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    static java.security.KeyPair p256() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    static ManifestSigner signer(java.security.KeyPair pair) {
        return new ManifestSigner(new SigningKeys.KeyPair(pair.getPrivate(), pair.getPublic(),
                SigningKeys.keyId(pair.getPublic()), SignatureAlgorithm.of(pair.getPublic())));
    }

    static ManifestVerifier trusting(java.security.KeyPair pair, boolean required) {
        return new ManifestVerifier(Map.of(SigningKeys.keyId(pair.getPublic()), pair.getPublic()), required);
    }

    private static Path write(Path dir, String name, String text) throws IOException {
        return Files.writeString(dir.resolve(name), text, StandardCharsets.US_ASCII);
    }
}
