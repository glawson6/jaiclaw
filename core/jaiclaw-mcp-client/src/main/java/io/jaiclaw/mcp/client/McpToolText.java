package io.jaiclaw.mcp.client;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Validation and sanitisation of text a remote MCP server chooses — tool names and
 * descriptions — before it reaches the model's context.
 *
 * <p>A tool description is model context: hidden characters in it are a
 * prompt-injection vector the operator never sees. {@link #sanitizeDescription}
 * removes what a human reader cannot see (Unicode format characters such as
 * zero-width and bidi controls, the TAG block U+E0000–U+E007F, control characters
 * other than {@code \n} and {@code \t}) and caps the length.
 */
public final class McpToolText {

    /** Tool names accepted from a remote server and as the final local (prefixed) name. */
    public static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    /** Maximum description length passed to the model, in code points (ellipsis included). */
    public static final int MAX_DESCRIPTION_LENGTH = 1024;

    private static final String ELLIPSIS = "…";
    private static final int TAG_BLOCK_START = 0xE0000;
    private static final int TAG_BLOCK_END = 0xE007F;

    private McpToolText() {}

    /** True when {@code name} matches {@link #TOOL_NAME}. */
    public static boolean isValidToolName(String name) {
        return name != null && TOOL_NAME.matcher(name).matches();
    }

    /**
     * Removes invisible and control characters and caps the result at
     * {@link #MAX_DESCRIPTION_LENGTH} code points (the last one being {@code …} when cut).
     *
     * @return the sanitised text; {@code ""} for null
     */
    public static String sanitizeDescription(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder out = new StringBuilder(Math.min(text.length(), MAX_DESCRIPTION_LENGTH * 2));
        int kept = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isStripped(cp)) continue;
            if (kept == MAX_DESCRIPTION_LENGTH) {
                // One more visible code point than fits: cut to MAX-1 and mark the cut.
                int cut = out.offsetByCodePoints(0, MAX_DESCRIPTION_LENGTH - 1);
                out.setLength(cut);
                out.append(ELLIPSIS);
                return out.toString();
            }
            out.appendCodePoint(cp);
            kept++;
        }
        return out.toString();
    }

    /**
     * SHA-256 over name, description and input schema (each NUL-separated), hex-encoded.
     * Used to notice a remote tool whose definition changed between connections.
     */
    public static String fingerprint(String name, String description, String inputSchema) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : new String[] {name, description, inputSchema}) {
                digest.update((part == null ? "" : part).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    static boolean isStripped(int cp) {
        if (cp == '\n' || cp == '\t') return false;
        if (cp >= TAG_BLOCK_START && cp <= TAG_BLOCK_END) return true;
        int type = Character.getType(cp);
        return type == Character.FORMAT || type == Character.CONTROL;
    }
}
