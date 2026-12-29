package io.jaiclaw.tools.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Splits a command line into an argument vector the way a POSIX shell would for a
 * <em>simple</em> command, without running a shell — and refuses anything a shell
 * would have interpreted beyond quoting.
 *
 * <p>Supported, with {@code sh} semantics:
 * <ul>
 *   <li>whitespace (space, tab) separates arguments;</li>
 *   <li>{@code '...'} — everything literal up to the next single quote;</li>
 *   <li>{@code "..."} — literal, except that a backslash escapes {@code $ ` " \}
 *       and a newline (line continuation); any other backslash is kept;</li>
 *   <li>an unquoted backslash makes the next character literal; backslash-newline
 *       is a line continuation;</li>
 *   <li>adjacent quoted and unquoted parts join into one argument
 *       ({@code a'b c'"d"} is the single argument {@code ab cd}); {@code ''} is an
 *       empty argument.</li>
 * </ul>
 *
 * <p>Refused as shell syntax (unless quoted or escaped): {@code | & ; < > ( )}, backticks,
 * {@code $} (parameter expansion and command substitution — also inside double quotes),
 * glob characters {@code * ? [}, a leading {@code ~} (tilde expansion) or {@code #}
 * (comment), an unquoted newline (command separator), and a leading
 * {@code NAME=value} assignment. Unbalanced quotes and a trailing backslash are
 * refused as malformed.
 *
 * <p>Pure Java, no Spring dependency.
 */
public final class ShellCommandTokenizer {

    private ShellCommandTokenizer() {}

    private static final String OPERATOR_CHARS = "|&;<>()`";
    private static final String GLOB_CHARS = "*?[";
    /** Characters a backslash escapes inside double quotes (POSIX). */
    private static final String DQUOTE_ESCAPABLE = "$`\"\\\n";
    private static final Pattern ENV_ASSIGNMENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*=.*", Pattern.DOTALL);

    /** Outcome of {@link #tokenize(String)}. */
    public sealed interface Result permits Tokens, Rejected {}

    /** The command split into an argument vector; {@code argv.get(0)} is the program. */
    public record Tokens(List<String> argv) implements Result {
        public Tokens {
            argv = List.copyOf(argv);
        }
    }

    /**
     * The command could not be split.
     *
     * @param reason      human-readable explanation
     * @param shellSyntax {@code true} when the command is well-formed but uses shell
     *                    syntax that direct execution cannot honour; {@code false} when
     *                    it is malformed (unbalanced quotes, trailing backslash, empty)
     */
    public record Rejected(String reason, boolean shellSyntax) implements Result {}

    public static Result tokenize(String command) {
        if (command == null || command.isBlank()) {
            return new Rejected("Command must not be empty", false);
        }
        List<String> argv = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inToken = false;
        int length = command.length();
        int i = 0;

        while (i < length) {
            char c = command.charAt(i);

            if (c == ' ' || c == '\t') {
                if (inToken) {
                    argv.add(current.toString());
                    current.setLength(0);
                    inToken = false;
                }
                i++;
                continue;
            }
            if (c == '\n' || c == '\r') {
                return syntax("an unquoted newline (command separator)");
            }
            if (c == '\\') {
                if (i + 1 >= length) {
                    return new Rejected("Command ends with an unescaped backslash", false);
                }
                char next = command.charAt(i + 1);
                if (next != '\n') {          // backslash-newline is a line continuation
                    current.append(next);
                    inToken = true;
                }
                i += 2;
                continue;
            }
            if (c == '\'') {
                int close = command.indexOf('\'', i + 1);
                if (close < 0) {
                    return new Rejected("Unbalanced single quote in command", false);
                }
                current.append(command, i + 1, close);
                inToken = true;
                i = close + 1;
                continue;
            }
            if (c == '"') {
                int j = i + 1;
                boolean closed = false;
                while (j < length) {
                    char d = command.charAt(j);
                    if (d == '"') {
                        closed = true;
                        break;
                    }
                    if (d == '\\' && j + 1 < length && DQUOTE_ESCAPABLE.indexOf(command.charAt(j + 1)) >= 0) {
                        char escaped = command.charAt(j + 1);
                        if (escaped != '\n') {
                            current.append(escaped);
                        }
                        j += 2;
                        continue;
                    }
                    if (d == '$') {
                        return syntax("'$' expansion inside double quotes (use single quotes for a literal '$')");
                    }
                    if (d == '`') {
                        return syntax("backtick command substitution inside double quotes");
                    }
                    current.append(d);
                    j++;
                }
                if (!closed) {
                    return new Rejected("Unbalanced double quote in command", false);
                }
                inToken = true;
                i = j + 1;
                continue;
            }
            if (OPERATOR_CHARS.indexOf(c) >= 0) {
                return syntax(describeOperator(command, i));
            }
            if (c == '$') {
                return syntax("'$' expansion or command substitution");
            }
            if (GLOB_CHARS.indexOf(c) >= 0) {
                return syntax("glob character '" + c + "'");
            }
            if (!inToken && c == '~') {
                return syntax("'~' home-directory expansion");
            }
            if (!inToken && c == '#') {
                return syntax("'#' comment");
            }
            current.append(c);
            inToken = true;
            i++;
        }
        if (inToken) {
            argv.add(current.toString());
        }
        if (argv.isEmpty()) {
            return new Rejected("Command must not be empty", false);
        }
        if (ENV_ASSIGNMENT.matcher(argv.get(0)).matches()) {
            return syntax("a leading variable assignment ('" + argv.get(0) + "')");
        }
        return new Tokens(argv);
    }

    private static Rejected syntax(String what) {
        return new Rejected("Command uses shell syntax: " + what, true);
    }

    private static String describeOperator(String command, int index) {
        char c = command.charAt(index);
        char next = index + 1 < command.length() ? command.charAt(index + 1) : 0;
        return switch (c) {
            case '|' -> next == '|' ? "'||' (or-list)" : "'|' (pipe)";
            case '&' -> next == '&' ? "'&&' (and-list)" : "'&' (background / redirection)";
            case ';' -> "';' (command separator)";
            case '<', '>' -> "'" + c + "' (redirection)";
            case '(', ')' -> "'" + c + "' (subshell / grouping)";
            case '`' -> "backtick command substitution";
            default -> "'" + c + "'";
        };
    }
}
