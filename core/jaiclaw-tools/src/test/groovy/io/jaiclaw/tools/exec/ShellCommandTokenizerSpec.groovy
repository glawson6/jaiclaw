package io.jaiclaw.tools.exec

import spock.lang.Specification
import spock.lang.Unroll

class ShellCommandTokenizerSpec extends Specification {

    private static List<String> argv(String command) {
        ShellCommandTokenizer.Result r = ShellCommandTokenizer.tokenize(command)
        assert r instanceof ShellCommandTokenizer.Tokens: "expected tokens for <$command>, got $r"
        return (r as ShellCommandTokenizer.Tokens).argv()
    }

    private static ShellCommandTokenizer.Rejected rejected(String command) {
        ShellCommandTokenizer.Result r = ShellCommandTokenizer.tokenize(command)
        assert r instanceof ShellCommandTokenizer.Rejected: "expected rejection for <$command>, got $r"
        return r as ShellCommandTokenizer.Rejected
    }

    @Unroll
    def "splits <#command> into #expected"() {
        expect:
        argv(command) == expected

        where:
        command                                  || expected
        "ls"                                     || ["ls"]
        "ls -la /tmp"                            || ["ls", "-la", "/tmp"]
        "  ls \t  -la   "                        || ["ls", "-la"]
        "echo 'hello world'"                     || ["echo", "hello world"]
        'echo "hello world"'                     || ["echo", "hello world"]
        "echo 'a|b;c&d>e<f\$(g)`h`*?[~#'"        || ["echo", 'a|b;c&d>e<f$(g)`h`*?[~#']
        'echo "a|b;c&d>e<f*?[~#"'                || ["echo", 'a|b;c&d>e<f*?[~#']
        "echo a'b c'\"d\""                       || ["echo", "ab cd"]
        "echo '' x"                              || ["echo", "", "x"]
        'echo ""'                                || ["echo", ""]
        'echo a\\ b'                             || ["echo", "a b"]
        'echo \\|\\;\\$\\*'                      || ["echo", '|;$*']
        'echo "a\\"b"'                           || ["echo", 'a"b']
        'echo "a\\$b"'                           || ["echo", 'a$b']
        'echo "a\\nb"'                           || ["echo", 'a\\nb']
        'echo "a\\\\b"'                          || ["echo", 'a\\b']
        "echo 'a\\b'"                            || ["echo", 'a\\b']
        "echo a\\\nb"                            || ["echo", "ab"]
        "echo 'line1\nline2'"                    || ["echo", "line1\nline2"]
        "git commit -m 'fix: x' --author=a@b.c"  || ["git", "commit", "-m", "fix: x", "--author=a@b.c"]
        "find . -name x -exec echo {} \\;"       || ["find", ".", "-name", "x", "-exec", "echo", "{}", ";"]
        "echo a~b a#b a=b"                       || ["echo", "a~b", "a#b", "a=b"]
        "echo '~' '#'"                           || ["echo", "~", "#"]
    }

    @Unroll
    def "refuses shell syntax: #description"() {
        when:
        ShellCommandTokenizer.Rejected r = rejected(command)

        then:
        r.shellSyntax()
        r.reason().startsWith("Command uses shell syntax")

        where:
        description            | command
        "pipe"                 | "cat x | wc"
        "or-list"              | "false || id"
        "and-list"             | "true && id"
        "background"           | "sleep 9 &"
        "separator"            | "ls; id"
        "redirect out"         | "echo x > out.txt"
        "redirect in"          | "cat < in.txt"
        "subshell"             | "(id)"
        "command subst"        | 'echo $(id)'
        "backticks"            | 'echo `id`'
        "variable"             | 'echo $HOME'
        "braced variable"      | 'echo ${HOME}'
        "dollar in dquotes"    | 'echo "$HOME"'
        "backtick in dquotes"  | 'echo "`id`"'
        "glob star"            | "ls *.txt"
        "glob question"        | "ls a?c"
        "glob bracket"         | "ls [ab]"
        "tilde"                | "cat ~/notes.txt"
        "comment"              | "ls # comment"
        "newline"              | "ls\nid"
        "carriage return"      | "ls\rid"
        "env assignment"       | "FOO=bar env"
    }

    @Unroll
    def "refuses malformed input: #description"() {
        when:
        ShellCommandTokenizer.Rejected r = rejected(command)

        then:
        !r.shellSyntax()

        where:
        description              | command
        "unbalanced single"      | "echo 'abc"
        "unbalanced double"      | 'echo "abc'
        "trailing backslash"     | 'echo abc\\'
        "blank"                  | "   "
        "null"                   | null
        "only continuation"      | "\\\n"
    }

    def "argv list is immutable"() {
        when:
        argv("ls -la").add("x")

        then:
        thrown(UnsupportedOperationException)
    }
}
