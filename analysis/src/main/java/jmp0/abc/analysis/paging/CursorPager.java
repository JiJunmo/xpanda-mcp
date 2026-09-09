package jmp0.abc.analysis.paging;
import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Authenticated stateless cursors, scoped to one loaded project and exact query ordering. */
public final class CursorPager {
    private final byte[] secret = new byte[32];
    public CursorPager() { new SecureRandom().nextBytes(secret); }
    public <T> Page<T> page(String projectId, List<String> query, List<T> items, PageRequest request) {
        byte[] scope = scope(projectId, query);
        int offset = 0;
        if (request.cursor() != null) {
            try {
                byte[] token = Base64.getUrlDecoder().decode(request.cursor());
                if (token.length != 68) throw new IllegalArgumentException();
                byte[] body = Arrays.copyOf(token, 36);
                if (!MessageDigest.isEqual(mac(body), Arrays.copyOfRange(token, 36, 68))
                        || !MessageDigest.isEqual(scope, Arrays.copyOf(body, 32))) throw new IllegalArgumentException();
                offset = ByteBuffer.wrap(body, 32, 4).getInt();
                if (offset < 0 || offset > items.size()) throw new IllegalArgumentException();
            } catch (Exception e) { throw new AnalysisException("INVALID_CURSOR", "Cursor does not belong to this project and query."); }
        }
        int end = (int) Math.min((long) items.size(), (long) offset + request.limit());
        String next = null;
        if (end < items.size()) {
            byte[] body = ByteBuffer.allocate(36).put(scope).putInt(end).array();
            next = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(68).put(body).put(mac(body)).array());
        }
        return new Page<>(items.subList(offset, end), end - offset, items.size(), next);
    }
    private byte[] scope(String project, List<String> query) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            List<String> fields = new ArrayList<>();
            fields.add(project);
            fields.addAll(query);
            for (String field : fields) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return digest.digest();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private byte[] mac(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
