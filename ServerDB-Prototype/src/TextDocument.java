import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class TextDocument {
    static final int MAX_BYTES = 1024 * 1024;
    static final int MAX_ANALYSIS_CHARACTERS = 8000;
    static final int MAX_NAME_LENGTH = 255;
    static final int MAX_ENCODED_LENGTH = ((MAX_BYTES + 2) / 3) * 4;

    private TextDocument() {
    }

    static boolean isValidFileName(String name) {
        return name != null && name.length() <= MAX_NAME_LENGTH
            && name.toLowerCase(Locale.ROOT).endsWith(".txt")
            && name.indexOf('/') < 0 && name.indexOf('\\') < 0
            && name.chars().noneMatch(Character::isISOControl);
    }

    static String decodeUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
            .decode(ByteBuffer.wrap(bytes)).toString();
    }

    static String readBoundedLine(BufferedReader in, int maxLength) throws IOException {
        StringBuilder line = new StringBuilder();
        int character;
        while ((character = in.read()) != -1) {
            if (character == '\n') {
                int length = line.length();
                if (length > 0 && line.charAt(length - 1) == '\r') {
                    line.setLength(length - 1);
                }
                return line.toString();
            }
            // Allow one extra character for the CR in CRLF.
            if (line.length() >= maxLength
                    && (line.length() > maxLength || character != '\r')) {
                return null;
            }
            line.append((char) character);
        }
        return null;
    }
}
