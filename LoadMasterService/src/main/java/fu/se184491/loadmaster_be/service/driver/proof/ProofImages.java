package fu.se184491.loadmaster_be.service.driver.proof;

import java.util.Arrays;

/** Loại ảnh đọc từ mấy byte đầu của file: không tin tên file hay Content-Type người gửi đưa. */
final class ProofImages {

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private ProofImages() {
    }

    /** {@code null} khi không phải JPEG hay PNG. */
    static String contentTypeOf(byte[] content) {
        if (startsWith(content, JPEG)) {
            return "image/jpeg";
        }
        return startsWith(content, PNG) ? "image/png" : null;
    }

    private static boolean startsWith(byte[] content, byte[] magic) {
        return content.length >= magic.length && Arrays.equals(content, 0, magic.length, magic, 0, magic.length);
    }
}
