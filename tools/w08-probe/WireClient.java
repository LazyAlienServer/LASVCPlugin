// THROWAWAY W08 wire driver. Synthetic protocol packets, NOT an official game client.
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

public final class WireClient {
    static void varint(OutputStream out, int value) throws IOException {
        do {
            int next = value & 127;
            value >>>= 7;
            out.write(value == 0 ? next : next | 128);
        } while (value != 0);
    }
    static int varint(InputStream in) throws IOException {
        int result = 0;
        for (int i = 0; i < 5; i++) {
            int next = in.read();
            if (next < 0) throw new EOFException();
            result |= (next & 127) << (7 * i);
            if ((next & 128) == 0) return result;
        }
        throw new IOException("Oversized varint");
    }
    static void bytes(OutputStream out, byte[] bytes) throws IOException {
        varint(out, bytes.length);
        out.write(bytes);
    }
    static byte[] bytes(InputStream in) throws IOException {
        int length = varint(in);
        if (length < 0 || length > 65536) throw new IOException("Oversized field");
        byte[] result = in.readNBytes(length);
        if (result.length != length) throw new EOFException();
        return result;
    }
    static void text(OutputStream out, String text) throws IOException {
        bytes(out, text.getBytes(StandardCharsets.UTF_8));
    }
    static void packet(OutputStream out, byte[] body) throws IOException {
        bytes(out, body);
        out.flush();
    }
    static ByteArrayInputStream packet(InputStream in) throws IOException {
        int length = varint(in);
        if (length < 0 || length > 2_097_152) throw new IOException("Oversized packet");
        byte[] body = in.readNBytes(length);
        if (body.length != length) throw new EOFException();
        return new ByteArrayInputStream(body);
    }
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        int protocol = Integer.parseInt(args[1]);
        String name = args[2];
        String uuidArgument = args[3]; // absent, malformed, or UUID
        String action = args[4]; // offline, abort, reset, hold, online
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            var handshake = new ByteArrayOutputStream();
            varint(handshake, 0);
            varint(handshake, protocol);
            text(handshake, "localhost");
            new DataOutputStream(handshake).writeShort(port);
            varint(handshake, 2);
            packet(out, handshake.toByteArray());
            var login = new ByteArrayOutputStream();
            varint(login, 0);
            text(login, name);
            if (protocol == 760) {
                boolean secureFixture = action.equals("secure-expired") || action.equals("secure-badsig");
                login.write(secureFixture ? 1 : 0);
                if (secureFixture) {
                    var generator = KeyPairGenerator.getInstance("RSA");
                    generator.initialize(2048);
                    byte[] key = generator.generateKeyPair().getPublic().getEncoded();
                    new DataOutputStream(login).writeLong(System.currentTimeMillis()
                            + (action.equals("secure-expired") ? -60000 : 3600000));
                    bytes(login, key);
                    bytes(login, new byte[512]); // Synthetic invalid official signature; never dump key/signature.
                }
            }
            if (protocol >= 760 && protocol < 764) login.write(uuidArgument.equals("absent") ? 0 : 1);
            if (!uuidArgument.equals("absent") && !uuidArgument.equals("malformed")) {
                UUID uuid = UUID.fromString(uuidArgument);
                var data = new DataOutputStream(login);
                data.writeLong(uuid.getMostSignificantBits());
                data.writeLong(uuid.getLeastSignificantBits());
            } else if (uuidArgument.equals("malformed")) {
                new DataOutputStream(login).writeLong(8L); // Truncated required UUID, not an omitted field.
            }
            packet(out, login.toByteArray());
            ByteArrayInputStream first;
            try { first = packet(in); }
            catch (EOFException closed) {
                System.out.println("CLOSED_BEFORE_RESPONSE");
                return;
            }
            int id = varint(first);
            if (id == 2 && action.equals("offline")) {
                // LimboAPI sends login success before the later public LoginEvent denial.
                System.out.println("LIMBO_LOGIN_SUCCESS_SENT_THEN_CLIENT_CLOSE");
                return;
            }
            if (id == 2 && action.equals("paper")) {
                System.out.println("PAPER_LOGIN_SUCCESS protocol=" + protocol);
                return;
            }
            if (id == 2 && (action.equals("limbo") || action.equals("limbo-close") || action.equals("limbo-delay") || action.equals("denial") || action.equals("guard"))) {
                boolean released = false;
                for (int i = 0; i < 128; i++) {
                    var play = packet(in);
                    int playId = varint(play);
                    if (playId == 0x21) {
                        var keepalive = new ByteArrayOutputStream();
                        varint(keepalive, 0x0f);
                        keepalive.write(play.readAllBytes());
                        packet(out, keepalive.toByteArray());
                        continue;
                    }
                    String body = new String(play.readAllBytes(), StandardCharsets.UTF_8);
                    if (action.equals("guard") && playId == 0x1a) {
                        System.out.println("GUARD_PLAY_CLOSED " + body);
                        return;
                    }
                    if (body.contains("W08 synthetic waiting") && !released) {
                        if (action.equals("limbo-close")) {
                            socket.shutdownOutput();
                            in.transferTo(OutputStream.nullOutputStream());
                            System.out.println("LIMBO_MESSAGE_THEN_CLIENT_CLOSE");
                            return;
                        }
                        var chat = new ByteArrayOutputStream();
                        varint(chat, 3); // 1.18.2 serverbound chat
                        text(chat, "w08-release");
                        packet(out, chat.toByteArray());
                        released = true;
                    }
                    if (body.contains("W08 observation complete")) {
                        if (!released && !action.equals("denial")) throw new IOException("Login denied before Limbo presentation");
                        System.out.println("LIMBO_MESSAGE_RELEASE_THEN_DENIED packet=" + playId);
                        return;
                    }
                }
                throw new IOException("Limbo release did not reach final denial");
            }
            if (id == 0) {
                System.out.println("LOGIN_DENIED " + new String(bytes(first), StandardCharsets.UTF_8));
                return;
            }
            if (id != 1) throw new IOException("Expected encryption request, got " + id);
            bytes(first); // server ID (never log authentication material)
            byte[] publicKey = bytes(first);
            byte[] verify = bytes(first);
            if (action.equals("abort")) { System.out.println("CLIENT_ABORT"); return; }
            if (action.equals("reset")) {
                socket.setSoLinger(true, 0);
                System.out.println("CLIENT_RESET");
                return;
            }
            if (action.equals("hold")) { Thread.sleep(3600); System.out.println("CLIENT_HELD_ACTIVE"); return; }
            if (action.equals("read-timeout")) {
                if (in.read() != -1) throw new IOException("Unexpected response before idle timeout closure");
                System.out.println("SERVER_READ_TIMEOUT_CLOSED");
                return;
            }
            if (!Set.of("online", "online-abort", "bad-verify", "bad-secret", "bad-rsa").contains(action)) {
                throw new IOException("Unexpected encryption request");
            }
            byte[] secret = new byte[16];
            new SecureRandom().nextBytes(secret);
            Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            rsa.init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(publicKey)));
            var response = new ByteArrayOutputStream();
            varint(response, 1);
            bytes(response, action.equals("bad-secret") ? new byte[1] : action.equals("bad-rsa") ? new byte[128] : rsa.doFinal(secret));
            if (protocol == 760) response.write(1); // verify token, not signature
            if (action.equals("bad-verify")) verify[0] ^= 1;
            bytes(response, rsa.doFinal(verify));
            packet(out, response.toByteArray());
            if (action.equals("bad-verify") || action.equals("bad-secret") || action.equals("bad-rsa")) {
                // These branches close before encryption is enabled; do not parse ciphertext as plaintext.
                if (in.read() != -1) throw new IOException("Invalid crypto unexpectedly received a response");
                System.out.println("INVALID_CRYPTO_CLOSED");
                return;
            }
            if (action.equals("online-abort")) {
                System.out.println("ENCRYPTION_RESPONSE_SENT");
                System.out.flush();
                if (!"close".equals(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine())) {
                    throw new IOException("Expected runner-controlled close");
                }
                socket.shutdownOutput();
                in.transferTo(OutputStream.nullOutputStream());
                System.out.println("CLIENT_ABORT_DURING_SESSION_REQUEST");
                return;
            }
            Cipher decrypt = Cipher.getInstance("AES/CFB8/NoPadding");
            decrypt.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secret, "AES"), new IvParameterSpec(secret));
            in = new CipherInputStream(in, decrypt);
            var result = packet(in);
            int resultId = varint(result);
            if (resultId != 0) throw new IOException("Expected final synthetic denial, got " + resultId);
            System.out.println("ENCRYPTED_LOGIN_DENIED " + new String(bytes(result), StandardCharsets.UTF_8));
        }
    }

}
