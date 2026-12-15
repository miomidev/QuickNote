import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;

/**
 * Local utility to initialize ECDSA P-256 activation keys (stored in gitignored keys/)
 * and mint signed offline activation tokens for QuickNote team members.
 *
 * Usage:
 *   java tool/generate_token.java init
 *   java tool/generate_token.java mint "TIM-RBS"
 *   java tool/generate_token.java mint "Budi" 30
 */
public class generate_token {
    private static final Path KEY_DIR = Paths.get("keys");
    private static final Path PRIV_PATH = KEY_DIR.resolve("activation_private.key");
    private static final Path PUB_PATH = KEY_DIR.resolve("activation_public.txt");

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            printUsage();
            return;
        }
        switch (args[0].toLowerCase()) {
            case "init" -> initKeys();
            case "mint" -> {
                String subject = args.length >= 2 ? args[1].trim() : "TIM-RBS";
                long days = args.length >= 3 ? Long.parseLong(args[2].trim()) : 0L;
                mintToken(subject, days);
            }
            default -> printUsage();
        }
    }

    private static void printUsage() {
        System.out.println("Usage:");
        System.out.println("  java tool/generate_token.java init");
        System.out.println("  java tool/generate_token.java mint \"<Nama/Tim>\" [hari_berlaku]");
    }

    private static void initKeys() throws Exception {
        Files.createDirectories(KEY_DIR);
        if (Files.exists(PRIV_PATH) && Files.exists(PUB_PATH)) {
            System.out.println("Keys already exist at " + PRIV_PATH.toAbsolutePath());
            System.out.println("Public Key Base64: " + Files.readString(PUB_PATH, StandardCharsets.UTF_8).trim());
            return;
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();

        String privB64 = Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded());
        String pubB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());
        Files.writeString(PRIV_PATH, privB64, StandardCharsets.UTF_8);
        Files.writeString(PUB_PATH, pubB64, StandardCharsets.UTF_8);

        System.out.println("ECDSA P-256 keypair generated.");
        System.out.println("Public Key Base64 (embed in ActivationVerifier.kt):");
        System.out.println(pubB64);
    }

    private static void mintToken(String subject, long validDays) throws Exception {
        if (!Files.exists(PRIV_PATH)) {
            throw new IllegalStateException("Private key missing at " + PRIV_PATH + ". Run 'init' first.");
        }
        String sanitizedSub = subject.replace("\"", "").replace("\\", "").trim();
        if (sanitizedSub.isEmpty()) sanitizedSub = "TIM-RBS";

        byte[] privBytes = Base64.getDecoder().decode(Files.readString(PRIV_PATH, StandardCharsets.UTF_8).trim());
        PrivateKey privateKey = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(privBytes));

        long now = Instant.now().getEpochSecond();
        long exp = validDays > 0 ? now + (validDays * 86400L) : 0L;
        String payloadJson = "{\"sub\":\"" + sanitizedSub + "\",\"iat\":" + now + ",\"exp\":" + exp + "}";
        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));

        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(privateKey);
        signer.update(payloadB64.getBytes(StandardCharsets.US_ASCII));
        byte[] sigBytes = signer.sign();
        String sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes);

        System.out.println("QN1." + payloadB64 + "." + sigB64);
    }
}
