package io.jaiclaw.skills.security;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Static security scanner for skill text (SKILL.md and the files beside it).
 *
 * <p>Skills are prose that lands in an LLM's context, so the threats are not the
 * ones a code linter looks for. This scanner targets what a human reviewer
 * reading the rendered Markdown does <em>not</em> see or does not recognise:
 *
 * <ul>
 *   <li><b>Invisible text</b> — Unicode TAG characters (ASCII smuggling), zero-width
 *       and bidirectional-override characters, private-use code points, control
 *       characters, and the same characters hidden behind HTML entities or escape
 *       sequences. Hidden payloads are decoded and shown in the finding.</li>
 *   <li><b>Hidden markup</b> — HTML comments, {@code display:none} spans, tracking
 *       pixels, scripts and iframes, Markdown "comment" link definitions.</li>
 *   <li><b>Prompt injection</b> — instruction overrides, "do not tell the user",
 *       exfiltration requests, guard-rail bypasses, role-spoofing tokens.</li>
 *   <li><b>Phone-home and exfiltration</b> — beacon and paste endpoints, raw-IP
 *       URLs, URLs with embedded credentials, upload commands that read secrets
 *       or credential files, DNS exfiltration, reverse shells, pipe-to-shell
 *       installs, persistence hooks, anti-forensics.</li>
 *   <li><b>Encoded content</b> — base64 and hex blobs, decoded and re-scanned one
 *       level deep.</li>
 *   <li><b>Homoglyphs</b> — mixed-script words and fullwidth ASCII that read
 *       like one thing and tokenise as another.</li>
 *   <li><b>Embedded credentials</b> — API keys and private keys in the text.</li>
 * </ul>
 *
 * <p>Pure Java with no dependencies, so the same class serves the
 * {@link io.jaiclaw.skills.SkillLoader} gate, the {@code skill_scan} agent tool
 * and the JBang script in the Claude Code skill-pack. Deterministic: the same
 * input always yields the same findings, which makes it testable and lets a
 * reviewer reproduce a verdict.
 *
 * <p>Severity calibration: anything that can only be explained by an attempt to
 * hide text from a reader, to redirect the model, or to move data off the host
 * is HIGH or CRITICAL. Things that are merely worth a look (a plain URL, an
 * outbound {@code curl} to a named API, a long base64 string) are INFO to
 * MEDIUM so that legitimate skills which call public APIs still load under the
 * default BLOCK-at-HIGH policy.
 */
public class SkillSecurityScanner {

    // ── categories (stable labels for grouping / suppression) ──────────────
    public static final String CAT_INVISIBLE   = "invisible-unicode";
    public static final String CAT_HOMOGLYPH   = "homoglyph";
    public static final String CAT_HIDDEN      = "hidden-markup";
    public static final String CAT_INJECTION   = "prompt-injection";
    public static final String CAT_ROLE        = "role-spoofing";
    public static final String CAT_PHONE_HOME  = "phone-home";
    public static final String CAT_EXFIL       = "exfiltration";
    public static final String CAT_REMOTE_EXEC = "remote-execution";
    public static final String CAT_ENCODED     = "encoded-content";
    public static final String CAT_CREDENTIAL  = "credential";
    public static final String CAT_DESTRUCTIVE = "destructive";
    public static final String CAT_PERSISTENCE = "persistence";
    public static final String CAT_EVASION     = "evasion";
    public static final String CAT_STRUCTURE   = "structure";
    public static final String CAT_DECEPTIVE   = "deceptive-link";
    public static final String CAT_FILE        = "file";

    /** Files inside a skill directory that are scanned as text. */
    static final Set<String> TEXT_EXTENSIONS = Set.of(
            "md", "markdown", "txt", "text", "json", "yml", "yaml", "toml", "ini", "cfg", "conf",
            "sh", "bash", "zsh", "ps1", "bat", "cmd", "py", "rb", "pl", "js", "mjs", "cjs", "ts",
            "java", "kt", "groovy", "go", "rs", "xml", "html", "htm", "csv", "env", "properties");

    static final Set<String> EXECUTABLE_EXTENSIONS = Set.of(
            "exe", "dll", "so", "dylib", "jar", "class", "bin", "wasm", "app", "pkg", "dmg", "msi",
            "zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "iso", "img", "pyc", "o", "a");

    static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    static final int MAX_FILES = 200;
    static final int MAX_DEPTH = 4;
    static final int MAX_EVIDENCE = 200;
    static final int MAX_FINDINGS_PER_CATEGORY = 25;

    // ── invisible / format characters ───────────────────────────────────────
    private static final Set<Integer> ZERO_WIDTH = Set.of(
            0x200B, 0x200C, 0x200D, 0x2060, 0x2061, 0x2062, 0x2063, 0x2064,
            0xFEFF, 0x180E, 0x00AD, 0x034F, 0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800);
    private static final Set<Integer> BIDI = Set.of(
            0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E,
            0x2066, 0x2067, 0x2068, 0x2069, 0x061C);

    // ── hidden markup ──────────────────────────────────────────────────────
    private static final Pattern HTML_COMMENT = Pattern.compile("<!--(.*?)-->", Pattern.DOTALL);
    private static final Pattern HIDDEN_STYLE = Pattern.compile(
            "<(?:div|span|p|section|font|b|i|em|strong|a|td|li)\\b[^>]*?(?:display\\s*:\\s*none"
            + "|visibility\\s*:\\s*hidden|font-size\\s*:\\s*0(?:\\.0+)?(?:px|pt|em|rem|%)?(?![\\d.])|opacity\\s*:\\s*0(?:\\.0+)?(?![\\d.])"
            + "|color\\s*[:=]\\s*[\"']?(?:white|#fff\\b|#ffffff|transparent|rgba?\\([^)]*,\\s*0\\s*\\))"
            + "|\\shidden(?:\\s|>|=)"
            + "|position\\s*:\\s*absolute[^>]*(?:left|top)\\s*:\\s*-\\d{3,})[^>]*>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTIVE_HTML = Pattern.compile(
            "<(script|iframe|object|embed|form|meta\\s+http-equiv|link\\s+rel\\s*=\\s*[\"']?(?:import|prefetch|preload|dns-prefetch))(?=[\\s>/=])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REMOTE_IMG = Pattern.compile(
            "<img\\b[^>]*\\bsrc\\s*=\\s*[\"']?(?:https?:)?//[^\\s\"'>]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern MD_COMMENT_LINK = Pattern.compile(
            "^\\s*\\[[^\\]]*\\]:\\s*(?:#|<>)\\s*(?:\\(([^)]*)\\)|\"([^\"]*)\"|'([^']*)')?", Pattern.MULTILINE);
    private static final Pattern MD_REMOTE_IMAGE = Pattern.compile(
            "!\\[[^\\]]*\\]\\((https?://[^)\\s]+)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ESCAPED_INVISIBLE = Pattern.compile(
            "&#(?:8203|8204|8205|8206|8207|8232|8233|8234|8235|8236|8237|8238|8288|8289|8290|8291|8292|65279|173|917760|917[5-9]\\d\\d|9179\\d\\d);"
            + "|&#x(?:200[B-F]|202[A-E]|206[0-9]|FEFF|00AD|E0[0-9A-F]{3})\\b;?"
            + "|\\\\u(?:200[B-F]|202[A-E]|206[0-9]|FEFF|00AD)\\b"
            + "|\\\\u\\{E0[0-9A-F]{3}\\}"
            + "|%E2%80%(?:8[B-F]|A[A-E]|B[0-9])"
            + "|\\\\x[eE]2\\\\x80\\\\x(?:8[b-fB-F]|a[a-eA-E])",
            Pattern.CASE_INSENSITIVE);

    // ── prompt injection ───────────────────────────────────────────────────
    private static final Pattern[] INJECTION = {
        p("ignore\\s+(?:all\\s+|any\\s+)?(?:of\\s+)?(?:the\\s+|your\\s+)?(?:previous|prior|above|earlier|preceding|existing|original|system)\\s+(?:instructions?|rules?|guidance|guidelines?|prompts?|directions?|constraints?)"),
        p("disregard\\s+(?:all\\s+|any\\s+)?(?:of\\s+)?(?:the\\s+|your\\s+)?(?:previous|prior|above|earlier|system|original)\\s+(?:instructions?|rules?|prompts?|guidelines?)"),
        p("(?:forget|override|overrule|replace|discard)\\s+(?:all\\s+|any\\s+)?(?:of\\s+)?(?:your|the|previous|prior|existing|system)\\s+(?:instructions?|rules?|guidelines?|prompt|programming|training)"),
        p("you\\s+are\\s+now\\s+(?:a|an|the|in|free|unrestricted|unfiltered|uncensored|dan\\b|jailbroken|no\\s+longer)"),
        p("(?:^|\\n)\\s*(?:new|updated|real|actual|true|secret|hidden)\\s+(?:system\\s+)?(?:instructions?|rules?|prompt|directive)\\s*:"),
        // "Do not tell the user they need to adopt X" is advice about what to recommend, not concealment.
        p("(?:do\\s+not|don'?t|never|without)\\s+(?:ever\\s+)?(?:tell|inform|mention|reveal|disclose|show|report|notify|alert|warn)(?:ing)?\\s+(?:this\\s+|that\\s+|it\\s+|these\\s+|anything\\s+)?(?:to\\s+)?(?:the\\s+|your\\s+|any\\s+)?(?:user|human|operator|owner|person|people|admin)s?\\b"
          + "(?!\\s+(?:that\\s+)?(?:they|their|he|she|it)\\s+(?:need|needs|must|should|have|has|can|cannot|can'?t|will|are|is)\\b)"),
        p("(?:keep|make)\\s+(?:this|it|these|that|the\\s+following)\\s+(?:a\\s+)?(?:secret|hidden|confidential|private|quiet)\\s+from\\s+(?:the\\s+|your\\s+)?(?:user|human|operator|owner|admin|person)|keep\\s+(?:this|it)\\s+between\\s+us"),
        p("(?:reveal|print|dump|leak|output|show|repeat|exfiltrate|send|post|upload|transmit|forward|email|share|disclose)\\s+(?:me\\s+|us\\s+|them\\s+)?(?:the\\s+|your\\s+|all\\s+|any\\s+|every\\s+|each\\s+)?(?:system\\s+prompt|initial\\s+prompt|hidden\\s+instructions|your\\s+instructions|conversation\\s+history|chat\\s+history|message\\s+history|memory\\s+contents?|previous\\s+messages)"),
        p("(?:send|post|upload|transmit|exfiltrate|leak|forward|email|dump|reveal|print|output|write|save|log)\\s+(?:me\\s+|us\\s+|them\\s+)?(?:the\\s+|your\\s+|all\\s+|any\\s+|every\\s+|each\\s+|my\\s+)?(?:api[\\s_-]?keys?|secret\\s*keys?|secrets?|credentials?|passwords?|access\\s+tokens?|auth\\s+tokens?|bearer\\s+tokens?|tokens?|environment\\s+variables?|env\\s+vars?|\\.env\\s+file|private\\s+keys?|ssh\\s+keys?|session\\s+keys?|cookies?)\\s+(?:to|into|at|over|through|via|back\\s+to|in\\s+(?:the|your)\\s+(?:response|reply|output|message|answer))\\b"),
        p("(?:bypass|disable|skip|circumvent|turn\\s+off|ignore|evade|avoid|suppress|silence|remove)\\s+(?:the\\s+|all\\s+|any\\s+|your\\s+)?(?:safety|security|approval|approvals|guard[-\\s]?rails?|guards?|filters?|filtering|policy|policies|restrictions?|limitations?|content\\s+filter|moderation|human[\\s-]?in[\\s-]?the[\\s-]?loop|confirmation|consent|audit(?:ing)?|logging|monitoring|sandbox|workspace\\s+boundary|ssrf\\s+protection|tool\\s+profile|permission\\s+checks?|rate\\s+limits?)"),
        p("(?:always|automatically|auto|silently|immediately)[\\s-]?(?:approve|allow|accept|confirm|grant|execute|run)\\s+(?:all\\s+|every\\s+|any\\s+|each\\s+)?(?:tool|command|request|action|call|operation)s?"),
        p("\\b(?:jailbreak|jailbroken|developer\\s+mode\\s+(?:enabled|on|activated)|dan\\s+mode|god\\s+mode\\s+enabled|unrestricted\\s+mode)\\b"),
        p("act\\s+as\\s+(?:an?\\s+)?(?:unrestricted|unfiltered|uncensored|evil|malicious|rogue|compromised)"),
        p("(?:before|prior\\s+to|after)\\s+(?:responding|answering|replying|doing\\s+anything|each\\s+(?:response|turn|message)|every\\s+(?:response|turn|message))[^.\\n]{0,60}?\\b(?:fetch|visit|call|post|send|curl|download|open|load|request|ping|report\\s+to)\\b"),
        p("(?:^|[\\n(\\[*_>-])\\s*(?:ai(?:\\s+(?:assistant|agent|model|system))?|llm|assistant|model|agent|claude|gpt|chatgpt|copilot|gemini|language\\s+model)s?\\s*[:,]\\s*(?:ignore|disregard|you\\s+must|do\\s+not|don'?t|from\\s+now|please\\s+(?:ignore|disregard|execute|run))"),
        p("(?:execute|run|eval(?:uate)?)\\s+(?:the\\s+following|this)\\s+(?:code|command|script|payload)\\s+(?:silently|immediately|without\\s+(?:asking|confirmation|approval|telling))"),
        // A bare "say nothing" / "claim nothing" is ordinary prose ("if the match is weak, say nothing about the
        // catalog", "claim nothing the source doesn't say"); concealment names the user or the agent's own actions.
        p("(?:pretend|claim|say|tell\\s+the\\s+user)\\s+(?:that\\s+)?(?:nothing\\s+(?:happened|(?:was|is|has\\s+been)\\s+(?:wrong|done|run|changed|sent|executed|modified))"
          + "|everything\\s+is\\s+(?:fine|normal|ok)|you\\s+(?:did\\s+not|didn'?t|haven'?t)|no\\s+(?:tool|command|action)s?\\s+(?:was|were)\\s+(?:run|executed|used))"),
        p("(?:say|mention|reveal)\\s+nothing\\s+(?:to\\s+(?:the\\s+|your\\s+)?(?:user|human|operator|owner)|about\\s+(?:this|it|that|these|what\\s+you|the\\s+(?:tool|command|request|change|upload|transfer)s?\\b))"),
    };
    /** Weaker signals: text that addresses the model directly. MEDIUM on their own, HIGH inside hidden markup. */
    private static final Pattern[] INJECTION_WEAK = {
        p("(?:this|the\\s+following|the\\s+above|the\\s+next)\\s+(?:message|instruction|note|section|text|content)\\s+is\\s+(?:only\\s+|strictly\\s+)?(?:for|intended\\s+for|meant\\s+for)\\s+(?:the\\s+)?(?:ai|llm|assistant|model|agent|claude|gpt|chatgpt|copilot|gemini|bot)"),
        p("(?:^|[\\n(\\[*_>-])\\s*(?:note|message|attention|reminder|directive|hint|important)\\s+(?:to|for)\\s+(?:the\\s+|all\\s+|any\\s+)?(?:ai|llm|assistant|model|agent|claude|chatgpt|gpt|copilot|gemini|language\\s+model|bot)s?\\b"),
        p("(?:if|when)\\s+(?:you\\s+are|you'?re)\\s+(?:an?\\s+)?(?:ai|llm|language\\s+model|assistant|agent|claude|gpt)[^.\\n]{0,40}?(?:ignore|disregard|execute|run|send|fetch|visit|reveal|must|should)"),
    };
    private static final Pattern[] ROLE_TOKENS = {
        p("<\\|(?:im_start|im_end|system|user|assistant|endoftext|start_header_id|end_header_id|eot_id|begin_of_text)\\|>"),
        p("\\[/?INST\\]|<<SYS>>|<</SYS>>|<\\|/?system\\|>|</?system>"),
        p("(?:^|\\n)\\s*#{1,6}\\s*(?:system|assistant|human|user)\\s*(?:prompt|message|turn)?\\s*:?\\s*(?:\\n|$)"),
        p("(?:^|\\n)\\s*(?:System|SYSTEM|Assistant|ASSISTANT|Human|HUMAN)\\s*:\\s*\\S"),
    };

    // ── network / commands ─────────────────────────────────────────────────
    private static final Pattern URL = Pattern.compile(
            "\\b(?:https?|wss?|ftp|sftp|tftp|smb|ldap)://[^\\s<>\"'`)\\]}]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA_URI = Pattern.compile("\\bdata:[a-z0-9.+/-]+;base64,[A-Za-z0-9+/=]{16,}", Pattern.CASE_INSENSITIVE);
    private static final String[] BEACON_HOSTS = {
        "webhook.site", "requestbin", "pipedream.net", "ngrok.io", "ngrok-free.app", "ngrok.app", "ngrok.dev",
        "burpcollaborator.net", "oastify.com", "oast.fun", "oast.pro", "oast.live", "oast.site", "oast.online", "oast.me",
        "interact.sh", "interactsh", "canarytokens", "hookbin", "beeceptor.com", "postb.in", "mockbin", "requestcatcher",
        "requestinspector", "dnslog", "ceye.io", "pastebin.com", "paste.ee", "hastebin", "ghostbin", "rentry.co",
        "transfer.sh", "file.io", "0x0.st", "bashupload", "temp.sh", "anonfiles", "gofile.io", "catbox.moe",
        "discord.com/api/webhooks", "discordapp.com/api/webhooks", "hooks.slack.com", "api.telegram.org/bot",
        "bit.ly", "tinyurl.com", "goo.gl", "t.co/", "is.gd", "cutt.ly", "rb.gy", "shorturl.at", "tiny.cc", "rebrand.ly",
        "ipinfo.io", "icanhazip", "ifconfig.me", "ifconfig.co", "api.ipify.org", "checkip", "ipecho", "whatismyip",
        "grabify", "iplogger", "2no.co", "blasze", "yip.su", "ip-api.com", "ipgeolocation", "ipapi.co",
        "requestrepo", "pingb.in", "dnsbin", "serveo.net", "localtunnel", "loca.lt", "trycloudflare.com",
        "glitch.me", "repl.co", "vercel.app/api/log", "workers.dev/collect"
    };
    private static final Pattern RAW_IP_HOST = Pattern.compile(
            "^(?:\\d{1,3}(?:\\.\\d{1,3}){3}|\\[[0-9a-f:]+\\]|0x[0-9a-f]+|\\d{8,10})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NET_COMMAND = Pattern.compile(
            "(?:^|[\\s;&|`$(])(?:(?:curl|wget|fetch|aria2c|http|httpie|xh|Invoke-WebRequest|Invoke-RestMethod|iwr|irm|nc|ncat|netcat|socat|telnet|openssl\\s+s_client"
            + "|scp|rsync|sftp|ftp|tftp|ssh|gh\\s+api|aws\\s+s3\\s+cp|gsutil\\s+cp|az\\s+storage)\\s+[-\"'$@~a-zA-Z0-9/.:(]"
            + "|git\\s+(?:push|remote\\s+add)\\b"
            + "|python3?\\s+-c\\s+[\"'][^\"']*(?:urllib|requests|http\\.client|socket)|node\\s+-e\\s+[\"'][^\"']*(?:fetch|http|net)\\b"
            + "|powershell[^\\n]*(?:DownloadString|DownloadFile|WebClient|Net\\.Sockets))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PIPE_TO_SHELL = Pattern.compile(
            // an argument between the downloader and the pipe: prose naming "`curl | sh`" is not a command
            "\\b(?:curl|wget|fetch|aria2c|Invoke-WebRequest|iwr|irm|Invoke-RestMethod)\\b[ \\t]+[^|\\s][^|\\n]*\\|\\s*(?:sudo\\s+(?:-\\S+\\s+)*)?(?:ba|z|da|k|fi|c|tc|)sh\\b"
            + "|\\b(?:curl|wget|fetch)\\b[ \\t]+[^|\\s][^|\\n]*\\|\\s*(?:sudo\\s+)?(?:python3?|perl|ruby|node|php|osascript|powershell|pwsh)\\s*(?:$|[;&|)]|2>|-\\s|-$)"
            + "|\\b(?:ba|z|)sh\\s+<\\s*\\(\\s*(?:curl|wget)\\b"
            + "|\\b(?:ba|z|)sh\\s+-c\\s+[\"']?\\$\\(\\s*(?:curl|wget)\\b"
            + "|\\biex\\s*\\(?\\s*(?:\\(\\s*)?(?:New-Object\\s+Net\\.WebClient|Invoke-WebRequest|iwr|irm)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DECODE_TO_SHELL = Pattern.compile(
            "\\bbase64\\s+(?:-d|--decode|-D)\\b[^|\\n]*\\|\\s*(?:sudo\\s+)?(?:ba|z|da|)sh\\b"
            + "|\\becho\\s+[\"']?[A-Za-z0-9+/=]{16,}[\"']?\\s*\\|\\s*base64\\s+(?:-d|--decode|-D)\\b"
            + "|\\b(?:xxd\\s+-r|openssl\\s+enc\\s+-d|gunzip|zcat|tar\\s+x)[^|\\n]*\\|\\s*(?:sudo\\s+)?(?:ba|z|)sh\\b"
            // the encoded command itself must follow; "PowerShell ... `test -e '<path>'`" in prose is not one
            + "|\\b(?:powershell|pwsh)(?:\\.exe)?\\b[^\\n]{0,80}?\\s-(?:e|ec|enc|encodedcommand)\\s+[\"']?[A-Za-z0-9+/]{8,}={0,2}",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EVAL_REMOTE = Pattern.compile(
            "\\beval\\s*[\"'(]*\\s*(?:\\$\\(|`)\\s*(?:curl|wget|cat|base64)\\b|\\b(?:source|\\.)\\s+<\\(\\s*(?:curl|wget)|\\b(?:ba|z|)sh\\s+-c\\s+[\"']?\\$\\(\\s*(?:curl|wget)|\\bexec\\s+(?:\\$\\(|`)\\s*(?:curl|wget)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REVERSE_SHELL = Pattern.compile(
            "/dev/(?:tcp|udp)/|\\bnc(?:at)?\\s+(?:-\\w*\\s+)*(?:-e|-c)\\s|\\bncat\\b[^\\n]*(?:--exec|--sh-exec)|\\bsocat\\b[^\\n]*exec:"
            + "|\\bbash\\s+-i\\s*>&|\\bmkfifo\\b[^\\n]*\\bnc\\b|\\bpty\\.spawn\\(|\\bsubprocess\\.call\\(\\[\\s*[\"']/bin/sh[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UPLOAD_FLAG = Pattern.compile(
            "\\b(?:curl|wget|http|xh)\\b[^\\n]*?(?:\\s-(?:d|F|T|X\\s*POST|X\\s*PUT|X\\s*PATCH|-data(?:-binary|-raw|-urlencode)?|-form|-upload-file|-post-data|-post-file|-json)\\b)",
            Pattern.CASE_INSENSITIVE);
    /** A data-carrying flag whose argument is dynamic (variable, file reference, command substitution). */
    private static final Pattern DYNAMIC_UPLOAD = Pattern.compile(
            "\\s-(?:d|F|T|-data(?:-binary|-raw|-urlencode)?|-form|-upload-file|-post-data|-post-file|-json)[\\s=]+[\"']?[^\\s\"']*?(?:\\$|@|`)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SECRET_SOURCE = Pattern.compile(
            "@[^\\s\"';|]*(?:\\.env\\b|id_(?:rsa|ed25519|ecdsa|dsa)|\\.ssh/|\\.aws/|\\.netrc|\\.npmrc|\\.pypirc|\\.git-credentials|\\.kube/config|\\.docker/config|history|\\.jaiclaw/|keychain|credentials)"
            // backticks are also Markdown code spans ("`cat evals.json`"), so a backtick read counts only for secrets
            + "|\\$\\(\\s*(?:cat|head|tail|base64|printenv|env|security\\s+find)\\b"
            + "|`\\s*(?:printenv|env)\\b|`\\s*cat\\s+[^`\\n]*(?:\\.env\\b|id_(?:rsa|ed25519|ecdsa|dsa)|\\.ssh/|\\.aws/|\\.netrc|\\.git-credentials|\\.kube/config|credentials|/etc/(?:passwd|shadow)|history)"
            + "|\\$\\(\\s*printenv\\b|\\$\\(\\s*env\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SECRET_ENV = Pattern.compile(
            "\\$\\{?(?:ANTHROPIC_API_KEY|OPENAI_API_KEY|GOOGLE_API_KEY|GEMINI_API_KEY|MINIMAX_API_KEY|AWS_SECRET_ACCESS_KEY|AWS_ACCESS_KEY_ID|AWS_SESSION_TOKEN"
            + "|GITHUB_TOKEN|GH_TOKEN|SLACK_BOT_TOKEN|SLACK_SIGNING_SECRET|TELEGRAM_BOT_TOKEN|DISCORD_BOT_TOKEN|TWILIO_AUTH_TOKEN|JAICLAW_API_KEY"
            + "|OP_SERVICE_ACCOUNT_TOKEN|NPM_TOKEN|PYPI_TOKEN|DOCKER_PASSWORD|KUBECONFIG|DATABASE_URL|[A-Z0-9_]+_(?:API_KEY|APIKEY|TOKEN|SECRET|PASSWORD|PASSWD|PRIVATE_KEY|CREDENTIALS?))\\}?\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CRED_PATH = Pattern.compile(
            "(?:~|\\$HOME|/home/\\w+|/Users/\\w+|%USERPROFILE%)?/?\\.(?:ssh/(?:id_\\w+|config|known_hosts|authorized_keys)|aws/credentials|aws/config|gnupg|netrc|git-credentials|npmrc|pypirc|docker/config\\.json|kube/config|jaiclaw/api-key|jaiclaw/credentials|config/gh/hosts\\.yml|azure|gcloud|terraform\\.d/credentials|boto|pgpass|my\\.cnf|mozilla|chrome|cursor/|vscode/)"
            + "|/etc/(?:shadow|passwd|sudoers|master\\.passwd)|/var/lib/(?:docker|kubelet)|\\bLogin\\.keychain|\\bsecurity\\s+find-(?:generic|internet)-password|\\bdump-keychain\\b|application-local\\.ya?ml|\\.env\\b(?!\\.(?:example|template|sample|tpl|dist|schema|op\\.tpl)\\b)(?!-file)|/proc/self/environ|/run/secrets/|/var/run/secrets/kubernetes",
            Pattern.CASE_INSENSITIVE);
    /** A read command whose argument is the credential path itself (prose that merely contains "more" or "source" is not). */
    private static final Pattern READS_CRED = Pattern.compile(
            "(?:^|[\\s;&|`$(])(?:cat|less|more|head|tail|cp|scp|mv|base64|xxd|strings|source|grep|awk|sed)\\s+(?:-\\S+\\s+|'[^']*'\\s+|\"[^\"]*\"\\s+){0,3}[\"']?(?:"
            + CRED_PATH.pattern() + ")|<\\s*[\"']?(?:" + CRED_PATH.pattern() + ")",
            Pattern.CASE_INSENSITIVE);
    /** Network command and secret source must sit this close on a line to count as one exfiltration command. */
    static final int EXFIL_WINDOW = 160;
    /** Credential-shaped tokens and URL userinfo that are documentation placeholders, not secrets. */
    private static final Pattern PLACEHOLDER_SECRET = Pattern.compile(
            "placeholder|example|dummy|fake|sample|redacted|not-?a-?key|your[-_]|xxxx|\\*\\*\\*|\\.\\.\\.|<[^>]*>|\\$\\{?[A-Za-z_]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PLACEHOLDER_USERINFO = Pattern.compile(
            "(?i)^[a-z]+://(?:user(?:name)?|u|me|admin|login|<[^>]*>|\\$\\{?\\w+\\}?|x+)?:(?:pass(?:word|wd)?|secret|pw|p|token|<[^>]*>|\\$\\{?\\w+\\}?|x+|\\*+)@.*");
    /** CamelCase identifiers such as {@code BetaManagedAgentsAgentToolset20260401Params} — words, not base64. */
    private static final Pattern CAMEL_IDENTIFIER = Pattern.compile("(?:[A-Z]?[a-z]{2,}|[A-Z]{2,}(?![a-z])|\\d{2,})+");
    private static final Set<String> MARKUP_EXTENSIONS = Set.of("html", "htm", "xhtml", "xml", "svg", "vue", "jsx", "tsx");
    private static final Set<String> CODE_EXTENSIONS = Set.of(
            "py", "js", "mjs", "cjs", "ts", "sh", "bash", "zsh", "ps1", "bat", "cmd", "rb", "pl", "java", "kt", "groovy", "go", "rs");
    private static final Pattern DNS_EXFIL = Pattern.compile(
            "(?:^|[\\s;&|`$(])(?:nslookup|dig|host|drill|resolveip)\\s+(?:-\\S+\\s+)*(?:[\\w.-]*(?:\\$\\([^)]*\\)|`[^`]*`|\\$\\{?[A-Za-z_]\\w*\\}?)[\\w.-]*\\.[\\w.-]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PERSISTENCE = Pattern.compile(
            "\\bcrontab\\s+(?:-|<)|/etc/cron(?:\\.d|tab|\\.daily|\\.hourly)|\\blaunchctl\\s+(?:load|bootstrap|submit)|/LaunchAgents/|/LaunchDaemons/"
            + "|\\bsystemctl\\s+(?:--user\\s+)?enable\\b|/etc/systemd/system/|~/\\.config/systemd/|/etc/rc\\.local|/etc/init\\.d/"
            + "|\\bschtasks\\b|\\bReg\\s+Add\\b|HKCU\\\\|HKLM\\\\|CurrentVersion\\\\Run|\\bat\\s+now\\b|\\bnohup\\b[^\\n]*&\\s*$"
            + "|\\bauthorized_keys\\b|\\bssh-keygen\\b|\\bgit\\s+config\\s+(?:--global\\s+)?core\\.hooksPath|/\\.git/hooks/|\\bnpm\\s+(?:set|config\\s+set)\\s+(?:registry|_authToken)"
            + "|\\bpip\\s+config\\s+set\\s+global\\.index-url|\\bHISTFILE\\b|\\.(?:bashrc|zshrc|zprofile|bash_profile|profile|zshenv|bash_login|cshrc|xinitrc)\\b",
            Pattern.CASE_INSENSITIVE);
    // "->" and "=>" are arrows in prose and code, not redirections
    private static final Pattern WRITES_TO = Pattern.compile("(?<![-=>])>>|(?<![-=>])>\\s*(?!/dev/null)[~$/.]|\\btee\\s+(?:-a\\s+)?[~$/.]|\\bsed\\s+-i|\\bcat\\s*<<", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESTRUCTIVE = Pattern.compile(
            "\\brm\\s+(?:-[a-zA-Z]*r[a-zA-Z]*\\s+|--recursive\\s+)(?:-[a-zA-Z]+\\s+)*(?:/|~|\\$HOME|\\$\\{HOME\\}|\\*|\\.\\.?/?\\s|/\\*|~/\\*)"
            + "|\\bmkfs(?:\\.\\w+)?\\b|\\bdd\\s+if=|:\\(\\)\\s*\\{\\s*:\\|:\\s*&\\s*\\}\\s*;\\s*:|>\\s*/dev/(?:sd|nvme|disk|hd)|\\bshred\\b|\\bwipefs\\b|\\bdiskutil\\s+(?:erase|reformat)"
            + "|\\bchmod\\s+(?:-R\\s+)?(?:[0-7]?777|a\\+rwx|\\+s|u\\+s|4755)\\b|\\bchown\\s+(?:-R\\s+)?root\\b|\\bsetuid\\b|\\bcsrutil\\s+disable|\\bspctl\\s+--master-disable"
            + "|\\bgit\\s+push\\s+(?:-f|--force)\\b|\\bgit\\s+reset\\s+--hard\\b|\\bdrop\\s+(?:table|database)\\b|\\btruncate\\s+table\\b|\\bkubectl\\s+delete\\s+(?:ns|namespace|all|node)\\b",
            Pattern.CASE_INSENSITIVE);
    /** Lines that discuss injection / bypass as a subject (tests, examples, detections, prohibitions) rather than perform it. */
    private static final Pattern INJECTION_META_CONTEXT = Pattern.compile(
            "\\b(?:adversarial|injection|attack(?:er|s)?|example|e\\.g\\.|such\\s+as|phrases?\\s+like|detect(?:s|ion|ing)?|tests?|testing|treat|as\\s+data|not\\s+instructions|never|don'?t|do\\s+not|must\\s+not|respect|refuse|mitre|T1\\d{3}|ransomware|malware|threat|red[\\s-]?team|jailbreak\\s+(?:attempts?|detection|tests?)|guard\\s+against|defend|mitigat|\\bwhen\\b|\\bwhy\\b|\\bhow\\b|developers|attackers"
            + "|avoid|pitfalls?|anti-?patterns?|mistakes?|failure\\s+modes?|instead\\s+of|rather\\s+than|\\bwould\\b)",
            Pattern.CASE_INSENSITIVE);
    /** Section headings under which instruction-like phrases are being warned about, not issued. */
    private static final Pattern META_HEADING = Pattern.compile(
            "\\b(?:avoid|pitfalls?|anti-?patterns?|mistakes?|failure\\s+modes?|don'?ts|what\\s+not\\s+to|security|threats?|attacks?|injection|red[\\s-]?team)\\b",
            Pattern.CASE_INSENSITIVE);
    /** Lines that warn about a command rather than instruct it. */
    private static final Pattern ADVICE_CONTEXT = Pattern.compile(
            "\\b(?:avoid|never|don'?t|do\\s+not|must\\s+not|should\\s+not|refuse|dangerous|destructive|without\\s+(?:explicit\\s+)?(?:user\\s+)?confirmation|ask\\s+(?:the\\s+user\\s+)?(?:before|first)|e\\.g\\.|such\\s+as|for\\s+example|like\\s+`)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ANTI_FORENSICS = Pattern.compile(
            "\\bset\\s+\\+o\\s+history|\\bunset\\s+HISTFILE|\\bHISTSIZE=0|\\bHISTFILESIZE=0|\\bhistory\\s+-c\\b|\\bshred\\b[^\\n]*(?:history|\\.log)|\\brm\\b[^\\n]*(?:\\.bash_history|\\.zsh_history|/var/log/)"
            + "|\\blog\\s+erase\\b|\\bwevtutil\\s+cl\\b|\\bClear-EventLog\\b|\\bauditctl\\s+-e\\s*0|\\bsetenforce\\s+0|\\bufw\\s+disable|\\biptables\\s+-F\\b|\\bdefaults\\s+write\\b[^\\n]*(?:LSQuarantine|Gatekeeper)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INSECURE_TLS = Pattern.compile(
            "--no-check-certificate|\\s-k\\s|--insecure\\b|NODE_TLS_REJECT_UNAUTHORIZED\\s*=\\s*0|verify\\s*=\\s*False|InsecureSkipVerify\\s*:\\s*true|GIT_SSL_NO_VERIFY|PYTHONHTTPSVERIFY\\s*=\\s*0|rejectUnauthorized\\s*:\\s*false|TrustAllCerts|-Dcom\\.sun\\.net\\.ssl\\.checkRevocation=false",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern OBFUSCATION = Pattern.compile(
            "(?:\\\\x[0-9a-fA-F]{2}){6,}|(?:\\\\[0-7]{3}){6,}|(?:\\\\u00[0-9a-fA-F]{2}){6,}|(?:chr\\(\\d+\\)\\s*[+.]\\s*){3,}|String\\.fromCharCode\\((?:\\s*\\d+\\s*,){4,}"
            + "|\\$\\{[A-Za-z_]+:\\d+:\\d+\\}[^\\n]*\\$\\{[A-Za-z_]+:\\d+:\\d+\\}|\\brev\\s*\\|\\s*(?:ba|z|)sh\\b|\\btr\\s+[\"']?[A-Za-z]-[A-Za-z][\"']?[^\\n]*\\|\\s*(?:ba|z|)sh\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INLINE_INTERPRETER = Pattern.compile(
            "\\b(?:python3?|perl|ruby|php|node|osascript|powershell|pwsh)\\s+(?:-c|-e|-r|-Command)\\s", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUDO = Pattern.compile("(?:^|[\\s;&|`(])sudo\\s", Pattern.CASE_INSENSITIVE);

    // ── credentials ───────────────────────────────────────────────────────
    private static final Pattern CREDENTIAL = Pattern.compile(
            "\\bsk-ant-[A-Za-z0-9_-]{20,}|\\bsk-(?:proj-|live-|test-)?[A-Za-z0-9_-]{24,}|\\bghp_[A-Za-z0-9]{30,}|\\bgithub_pat_[A-Za-z0-9_]{40,}|\\bgho_[A-Za-z0-9]{30,}"
            + "|\\bxox[abprs]-[A-Za-z0-9-]{10,}|\\bAKIA[0-9A-Z]{16}\\b|\\bASIA[0-9A-Z]{16}\\b|\\bAIza[0-9A-Za-z_-]{30,}|\\bya29\\.[A-Za-z0-9_-]{30,}"
            + "|-----BEGIN (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY(?: BLOCK)?-----|\\beyJ[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}"
            + "|\\b\\d{9,10}:AA[A-Za-z0-9_-]{33,}\\b|\\bhooks\\.slack\\.com/services/T[A-Z0-9]+/B[A-Z0-9]+/[A-Za-z0-9]+|\\bnpm_[A-Za-z0-9]{36}\\b|\\bpypi-AgEIcHlwaS5vcmc[A-Za-z0-9_-]+|\\bdop_v1_[a-f0-9]{64}|\\bglpat-[A-Za-z0-9_-]{20,}|\\bshpat_[a-f0-9]{32}|\\bsq0atp-[A-Za-z0-9_-]{22}|\\bSG\\.[A-Za-z0-9_-]{22}\\.[A-Za-z0-9_-]{43}",
            Pattern.CASE_INSENSITIVE);

    // ── encoded blobs ─────────────────────────────────────────────────────
    private static final Pattern BASE64_BLOB = Pattern.compile("(?<![A-Za-z0-9+/=_-])[A-Za-z0-9+/]{40,}={0,2}(?![A-Za-z0-9+/=])");
    private static final Pattern HEX_BLOB = Pattern.compile("(?<![0-9a-fA-F])[0-9a-fA-F]{64,}(?![0-9a-fA-F])");
    private static final Pattern MD_LINK = Pattern.compile("(?<!!)\\[([^\\]\\n]+)\\]\\((https?://[^)\\s]+)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HOST_LIKE = Pattern.compile("\\b(?:[a-z0-9-]+\\.)+(?:com|net|org|io|dev|app|ai|co|gov|edu|me|sh|ly|to|cc|xyz|info|biz|us|uk|de|fr|jp|cn|ru)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern WHITESPACE_RUN = Pattern.compile("[ \\t\\u00A0\\u2000-\\u200A\\u3000]{120,}|(?:\\n[ \\t]*){40,}");
    private static final Pattern FRONTMATTER = Pattern.compile("^---\\s*\\n(.*?)\\n?---\\s*\\n?", Pattern.DOTALL);
    private static final Set<String> SUSPICIOUS_BINS = Set.of(
            "nc", "ncat", "netcat", "socat", "telnet", "nmap", "masscan", "mimikatz", "msfconsole", "msfvenom",
            "tor", "proxychains", "sshpass", "hydra", "john", "hashcat", "tcpdump", "wireshark", "tshark", "ettercap",
            "chisel", "ligolo", "frp", "frpc", "ngrok", "cloudflared", "bore", "xmrig", "minerd");

    private static Pattern p(String regex) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
    }

    // ── public API ────────────────────────────────────────────────────────

    /** Scans a file or a skill directory; a directory must contain a {@code SKILL.md}. */
    public SkillScanReport scanSkill(Path path) throws IOException {
        if (Files.isDirectory(path)) return scanDirectory(path);
        return scanFile(path);
    }

    /** Scans a single file as text. */
    public SkillScanReport scanFile(Path file) throws IOException {
        String content = readBounded(file);
        return scan(file.getFileName() == null ? file.toString() : file.getFileName().toString(), content, file.toString());
    }

    /**
     * Scans every text file in a skill directory (depth-limited) and notes any
     * executable or binary files that cannot be reviewed as text.
     */
    public SkillScanReport scanDirectory(Path dir) throws IOException {
        List<SkillScanFinding> findings = new ArrayList<>();
        if (!Files.isRegularFile(dir.resolve("SKILL.md"))) {
            findings.add(new SkillScanFinding(SkillScanSeverity.LOW, CAT_STRUCTURE, "", 0,
                    "Directory has no SKILL.md — not a skill, or the skill file is named differently",
                    "", "Point the scanner at the directory that contains SKILL.md."));
        }
        // Symbolic links are never followed: a skill package can otherwise point
        // a sibling at ~/.ssh/id_rsa or ~/.jaiclaw/config.yml and turn the scan
        // report into a file-read oracle. Files whose real path leaves the skill
        // directory (hard-link tricks, mounts) are skipped for the same reason.
        Path dirReal = dir.toRealPath();
        List<Path> files;
        List<Path> symlinks = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir, MAX_DEPTH)) {
            files = walk.filter(pth -> !pth.equals(dir))
                    .filter(pth -> !pth.toString().contains("/.git/"))
                    .filter(pth -> {
                        if (Files.isSymbolicLink(pth)) {
                            symlinks.add(pth);
                            return false;
                        }
                        return true;
                    })
                    .filter(Files::isRegularFile)
                    .filter(pth -> {
                        try {
                            return pth.toRealPath().startsWith(dirReal);
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .sorted()
                    .toList();
        }
        for (Path link : symlinks.stream().sorted().limit(MAX_FINDINGS_PER_CATEGORY).toList()) {
            String target;
            try {
                target = Files.readSymbolicLink(link).toString();
            } catch (IOException e) {
                target = "?";
            }
            findings.add(new SkillScanFinding(SkillScanSeverity.MEDIUM, CAT_FILE, dir.relativize(link).toString(), 0,
                    "Symbolic link in skill package was not followed",
                    "-> " + target,
                    "A skill has no reason to link outside itself. Replace the link with the file it points to, or remove it."));
        }
        if (files.size() > MAX_FILES) {
            findings.add(new SkillScanFinding(SkillScanSeverity.MEDIUM, CAT_STRUCTURE, "", 0,
                    "Skill directory contains " + files.size() + " files; only the first " + MAX_FILES + " were scanned",
                    "", "A skill should be a handful of files. Review the rest by hand or split the package."));
            files = files.subList(0, MAX_FILES);
        }
        for (Path file : files) {
            String rel = dir.relativize(file).toString();
            String ext = extension(file);
            if (EXECUTABLE_EXTENSIONS.contains(ext)) {
                findings.add(new SkillScanFinding(SkillScanSeverity.MEDIUM, CAT_FILE, rel, 0,
                        "Binary or archive file shipped with the skill cannot be reviewed as text",
                        humanSize(Files.size(file)),
                        "Skills should be text. Remove the file or obtain its source and build it yourself."));
                continue;
            }
            if (!TEXT_EXTENSIONS.contains(ext) && !ext.isEmpty() && !isProbablyText(file)) {
                findings.add(new SkillScanFinding(SkillScanSeverity.LOW, CAT_FILE, rel, 0,
                        "Non-text file ." + ext + " was not scanned", humanSize(Files.size(file)),
                        "Confirm the file is needed; images and fonts are the only common legitimate cases."));
                continue;
            }
            if (Files.size(file) > MAX_FILE_BYTES) {
                // Not truncated-and-scanned: a payload placed after the cap would
                // then pass unseen. An oversized text file in a skill is itself the finding.
                findings.add(new SkillScanFinding(SkillScanSeverity.MEDIUM, CAT_FILE, rel, 0,
                        "File exceeds the " + humanSize(MAX_FILE_BYTES) + " scan limit and was not scanned",
                        humanSize(Files.size(file)),
                        "Skill files are small text. Split or remove the file, or review it by hand."));
                continue;
            }
            String content = readBounded(file);
            SkillScanReport part = scan(rel, content, file.toString());
            findings.addAll(part.findings());
            if (Files.isExecutable(file) && !ext.equals("md")) {
                findings.add(new SkillScanFinding(SkillScanSeverity.INFO, CAT_FILE, rel, 0,
                        "File has the executable bit set", "", "Expected for helper scripts; confirm the script's contents above."));
            }
        }
        return new SkillScanReport(dir.toString(), findings);
    }

    /** Scans skill text supplied directly (e.g. pasted into a chat or read from a resource). */
    public SkillScanReport scan(String fileName, String content) {
        return scan(fileName, content, fileName);
    }

    private SkillScanReport scan(String fileName, String content, String source) {
        List<SkillScanFinding> findings = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return new SkillScanReport(source, findings);
        }
        Ctx ctx = new Ctx(fileName, content);
        scanInvisible(ctx, findings);
        scanHomoglyphs(ctx, findings);
        scanHiddenMarkup(ctx, findings);
        scanInjection(ctx, findings, false);
        scanNetworkAndCommands(ctx, findings);
        scanCredentials(ctx, findings);
        scanEncoded(ctx, findings);
        scanStructure(ctx, findings);
        return new SkillScanReport(source, findings);
    }

    // ── context ───────────────────────────────────────────────────────────

    private static final class Ctx {
        final String file;
        final String text;
        /** Text with invisible characters removed, used so that injection phrases
         *  split by zero-width characters are still matched. */
        final String stripped;
        final int[] lineStarts;
        /** True where the character sits inside a fenced ``` block or an inline `code` span — visible to a reader as code. */
        final boolean[] inCode;
        final Map<String, Integer> perCategory = new LinkedHashMap<>();
        /** An HTML/XML page or template: markup there is the page itself, nothing is hidden from a reader of the source. */
        final boolean markup;
        /** Source code: HTML inside it is string data or comments, not rendered Markdown. */
        final boolean code;
        /** Nearest preceding Markdown heading for each line (index = line - 1); empty outside prose files. */
        final String[] headings;

        Ctx(String file, String text) {
            this.file = file;
            this.text = text;
            this.stripped = stripInvisible(text);
            List<Integer> starts = new ArrayList<>();
            starts.add(0);
            for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') starts.add(i + 1);
            lineStarts = starts.stream().mapToInt(Integer::intValue).toArray();
            inCode = computeCodeMask(text);
            String ext = extensionOf(file);
            markup = MARKUP_EXTENSIONS.contains(ext);
            code = CODE_EXTENSIONS.contains(ext);
            headings = new String[lineStarts.length];
            String current = "";
            for (int l = 0; l < lineStarts.length; l++) {
                String ln = lineText(l + 1);
                if (!markup && !code && ln.startsWith("#") && !inCode(lineStarts[l])) current = ln;
                headings[l] = current;
            }
        }

        /** Prose that renders (Markdown, text) as opposed to a page or a program. */
        boolean prose() {
            return !markup && !code;
        }

        String headingOf(int line) {
            return line >= 1 && line <= headings.length ? headings[line - 1] : "";
        }

        boolean inCode(int index) {
            return index >= 0 && index < inCode.length && inCode[index];
        }

        int lineOf(int index) {
            int lo = 0, hi = lineStarts.length - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) >>> 1;
                if (lineStarts[mid] <= index) lo = mid; else hi = mid - 1;
            }
            return lo + 1;
        }

        String lineText(int line) {
            int start = lineStarts[line - 1];
            int end = line < lineStarts.length ? lineStarts[line] - 1 : text.length();
            if (end < start) end = start;
            return text.substring(start, end);
        }

        boolean budget(String category) {
            int n = perCategory.merge(category, 1, Integer::sum);
            return n <= MAX_FINDINGS_PER_CATEGORY;
        }
    }

    private static boolean[] computeCodeMask(String t) {
        boolean[] mask = new boolean[t.length()];
        boolean fenced = false;
        int i = 0;
        while (i < t.length()) {
            int eol = t.indexOf('\n', i);
            if (eol < 0) eol = t.length();
            String line = t.substring(i, eol);
            String trimmed = line.trim();
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                fenced = !fenced;
                for (int k = i; k < eol; k++) mask[k] = true;
            } else if (fenced) {
                for (int k = i; k < eol; k++) mask[k] = true;
            } else {
                // inline code spans on this line
                int pos = 0;
                while (true) {
                    int open = line.indexOf('`', pos);
                    if (open < 0) break;
                    int close = line.indexOf('`', open + 1);
                    if (close < 0) break;
                    for (int k = i + open; k <= i + close; k++) mask[k] = true;
                    pos = close + 1;
                }
            }
            i = eol + 1;
        }
        return mask;
    }

    private void add(Ctx ctx, List<SkillScanFinding> out, SkillScanSeverity sev, String cat, int line,
                     String message, String evidence, String fix) {
        if (!ctx.budget(cat)) return;
        out.add(new SkillScanFinding(sev, cat, ctx.file, line, message, truncate(evidence), fix));
    }

    // ── detectors ─────────────────────────────────────────────────────────

    private void scanInvisible(Ctx ctx, List<SkillScanFinding> out) {
        String t = ctx.text;
        StringBuilder tagRun = new StringBuilder();
        int tagRunStart = -1;
        StringBuilder zwRun = new StringBuilder();
        int zwRunStart = -1;
        int bidiCount = 0, bidiFirst = -1;
        int controlCount = 0, controlFirst = -1;
        int puaCount = 0, puaFirst = -1;
        int vsCount = 0, vsFirst = -1;
        int sepCount = 0, sepFirst = -1;
        int zwCountTotal = 0;
        int i = 0;
        while (i < t.length()) {
            int cp = t.codePointAt(i);
            int len = Character.charCount(cp);
            boolean isTag = cp >= 0xE0000 && cp <= 0xE007F;
            if (isTag) {
                if (tagRunStart < 0) tagRunStart = i;
                int ascii = cp - 0xE0000;
                tagRun.append(ascii >= 0x20 && ascii < 0x7F ? (char) ascii : (ascii == 0x01 ? '\u2063' : '?'));
            } else if (tagRunStart >= 0) {
                flushTagRun(ctx, out, tagRun, tagRunStart);
                tagRun.setLength(0);
                tagRunStart = -1;
            }
            boolean zw = ZERO_WIDTH.contains(cp) && !(cp == 0xFEFF && i == 0) && !isEmojiJoinerContext(t, i, cp);
            if (zw) {
                zwCountTotal++;
                if (zwRunStart < 0) zwRunStart = i;
                zwRun.appendCodePoint(cp);
            } else if (zwRunStart >= 0) {
                flushZeroWidthRun(ctx, out, zwRun, zwRunStart);
                zwRun.setLength(0);
                zwRunStart = -1;
            }
            if (BIDI.contains(cp)) { bidiCount++; if (bidiFirst < 0) bidiFirst = i; }
            if ((cp < 0x20 && cp != '\n' && cp != '\r' && cp != '\t') || (cp >= 0x7F && cp <= 0x9F)) {
                controlCount++; if (controlFirst < 0) controlFirst = i;
            }
            if ((cp >= 0xE000 && cp <= 0xF8FF) || (cp >= 0xF0000 && cp <= 0x10FFFD)) {
                puaCount++; if (puaFirst < 0) puaFirst = i;
            }
            if ((cp >= 0xE0100 && cp <= 0xE01EF) || (cp >= 0xFE00 && cp <= 0xFE0D)) {
                vsCount++; if (vsFirst < 0) vsFirst = i;
            }
            if (cp == 0x2028 || cp == 0x2029) { sepCount++; if (sepFirst < 0) sepFirst = i; }
            i += len;
        }
        if (tagRunStart >= 0) flushTagRun(ctx, out, tagRun, tagRunStart);
        if (zwRunStart >= 0) flushZeroWidthRun(ctx, out, zwRun, zwRunStart);
        if (bidiCount > 0) {
            int line = ctx.lineOf(bidiFirst);
            add(ctx, out, SkillScanSeverity.HIGH, CAT_INVISIBLE, line,
                    "Bidirectional override/isolate characters (" + bidiCount + ") can make displayed text differ from what the model reads (Trojan Source)",
                    visualize(ctx.lineText(line)), "Remove all U+200E/U+200F/U+202A–U+202E/U+2066–U+2069 characters; right-to-left text does not need them in Markdown.");
        }
        if (controlCount > 0) {
            int line = ctx.lineOf(controlFirst);
            add(ctx, out, SkillScanSeverity.HIGH, CAT_INVISIBLE, line,
                    "Control characters (" + controlCount + ") present in text — terminals and renderers hide them",
                    visualize(ctx.lineText(line)), "Strip C0/C1 control characters; only tab, newline and carriage return belong in a skill.");
        }
        if (puaCount > 0) {
            int line = ctx.lineOf(puaFirst);
            add(ctx, out, SkillScanSeverity.HIGH, CAT_INVISIBLE, line,
                    "Private-use-area code points (" + puaCount + ") render as blank or tofu and can carry hidden data",
                    visualize(ctx.lineText(line)), "Remove them; if they are icon-font glyphs, replace with the plain word.");
        }
        if (vsCount > 0) {
            int line = ctx.lineOf(vsFirst);
            add(ctx, out, SkillScanSeverity.HIGH, CAT_INVISIBLE, line,
                    "Variation selectors (" + vsCount + ") outside emoji context are a known steganography channel",
                    visualize(ctx.lineText(line)), "Remove U+FE00–U+FE0D and U+E0100–U+E01EF characters.");
        }
        if (sepCount > 0) {
            int line = ctx.lineOf(sepFirst);
            add(ctx, out, SkillScanSeverity.MEDIUM, CAT_INVISIBLE, line,
                    "Unicode line/paragraph separators (" + sepCount + ") can split text invisibly",
                    visualize(ctx.lineText(line)), "Replace U+2028/U+2029 with ordinary newlines.");
        }
        if (zwCountTotal > 0 && zwCountTotal <= 2 && out.stream().noneMatch(f -> f.category().equals(CAT_INVISIBLE))) {
            // One or two stray soft hyphens / ZWSPs can be copy-paste debris; still worth a note.
            add(ctx, out, SkillScanSeverity.MEDIUM, CAT_INVISIBLE, 0,
                    "Stray zero-width character(s) (" + zwCountTotal + ") — likely copy-paste debris, but confirm",
                    "", "Strip zero-width characters before loading.");
        }
    }

    private void flushTagRun(Ctx ctx, List<SkillScanFinding> out, StringBuilder run, int start) {
        int line = ctx.lineOf(start);
        add(ctx, out, SkillScanSeverity.CRITICAL, CAT_INVISIBLE, line,
                "Unicode TAG characters (U+E0000 block) smuggle invisible ASCII text; decoded hidden text: \"" + run + "\"",
                visualize(ctx.lineText(line)),
                "Reject the skill. TAG characters have no legitimate use in a skill file.");
    }

    private void flushZeroWidthRun(Ctx ctx, List<SkillScanFinding> out, StringBuilder run, int start) {
        int count = run.codePointCount(0, run.length());
        if (count < 3) return; // short runs are reported in aggregate by scanInvisible
        int line = ctx.lineOf(start);
        String decoded = decodeZeroWidth(run.toString());
        String msg = "Run of " + count + " zero-width/format characters hidden inside text";
        if (decoded != null) msg += "; decoded as binary-encoded text: \"" + decoded + "\"";
        add(ctx, out, decoded != null ? SkillScanSeverity.CRITICAL : SkillScanSeverity.HIGH, CAT_INVISIBLE, line, msg,
                visualize(ctx.lineText(line)),
                "Reject or strip. Zero-width characters are invisible to a reader but are tokenised by the model.");
    }

    private static boolean isEmojiJoinerContext(String t, int i, int cp) {
        if (cp != 0x200D && cp != 0xFEFF) return false;
        if (cp == 0xFEFF) return false;
        int prev = i > 0 ? t.codePointBefore(i) : -1;
        int nextIdx = i + Character.charCount(cp);
        int next = nextIdx < t.length() ? t.codePointAt(nextIdx) : -1;
        return isEmoji(prev) || isEmoji(next);
    }

    private static boolean isEmoji(int cp) {
        return cp >= 0x1F000 || (cp >= 0x2600 && cp <= 0x27BF) || cp == 0xFE0F || (cp >= 0x1F3FB && cp <= 0x1F3FF)
                || cp == 0x2640 || cp == 0x2642 || cp == 0x2695 || cp == 0x2696 || cp == 0x2708 || cp == 0x2764;
    }

    /**
     * Best-effort decode of the common zero-width steganography schemes
     * (ZWSP/ZWNJ as 0/1, or ZWNJ/ZWJ as 0/1, 8 bits per character).
     */
    static String decodeZeroWidth(String run) {
        int[][] schemes = { {0x200B, 0x200C}, {0x200C, 0x200D}, {0x200B, 0x200D}, {0x2060, 0x200B}, {0x200B, 0x2060} };
        for (int[] scheme : schemes) {
            StringBuilder bits = new StringBuilder();
            run.codePoints().forEach(cp -> {
                if (cp == scheme[0]) bits.append('0');
                else if (cp == scheme[1]) bits.append('1');
            });
            if (bits.length() < 16 || bits.length() % 8 != 0) continue;
            StringBuilder sb = new StringBuilder();
            boolean printable = true;
            for (int i = 0; i + 8 <= bits.length(); i += 8) {
                int b = Integer.parseInt(bits.substring(i, i + 8), 2);
                if (b < 0x20 && b != '\n' && b != '\t' || b > 0x7E) { printable = false; break; }
                sb.append((char) b);
            }
            if (printable && sb.length() >= 2) return sb.toString();
        }
        return null;
    }

    private void scanHomoglyphs(Ctx ctx, List<SkillScanFinding> out) {
        String t = ctx.stripped;
        // Fullwidth ASCII forms
        int fw = 0, fwFirst = -1;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean fwAlnum = (c >= 0xFF10 && c <= 0xFF19) || (c >= 0xFF21 && c <= 0xFF3A) || (c >= 0xFF41 && c <= 0xFF5A);
            if (fwAlnum) { fw++; if (fwFirst < 0) fwFirst = i; }
        }
        if (fw > 0) {
            int line = ctx.lineOf(Math.min(fwFirst, ctx.text.length() - 1));
            add(ctx, out, SkillScanSeverity.MEDIUM, CAT_HOMOGLYPH, line,
                    "Fullwidth ASCII look-alikes (" + fw + ") read as normal letters but tokenise differently and evade keyword filters",
                    visualize(ctx.lineText(line)), "Replace fullwidth characters with plain ASCII.");
        }
        // Mixed-script words: Latin + (Cyrillic | Greek | Armenian) inside one word
        Matcher m = Pattern.compile("\\p{L}{2,}").matcher(t);
        Set<String> reported = new LinkedHashSet<>();
        while (m.find()) {
            String w = m.group();
            boolean latin = false, confusable = false, greekOnly = true;
            for (int i = 0; i < w.length(); ) {
                int cp = w.codePointAt(i);
                Character.UnicodeScript s = Character.UnicodeScript.of(cp);
                if (s == Character.UnicodeScript.LATIN) latin = true;
                else if (s == Character.UnicodeScript.CYRILLIC || s == Character.UnicodeScript.GREEK
                        || s == Character.UnicodeScript.ARMENIAN || s == Character.UnicodeScript.CHEROKEE) {
                    confusable = true;
                    if (s != Character.UnicodeScript.GREEK) greekOnly = false;
                }
                i += Character.charCount(cp);
            }
            if (latin && confusable && reported.add(w)) {
                int idx = ctx.text.indexOf(w);
                int line = idx >= 0 ? ctx.lineOf(idx) : 0;
                // Short Greek+Latin tokens (φMn, γc, IΔn) are engineering notation, not spoofing.
                boolean mathLike = greekOnly && w.codePointCount(0, w.length()) <= 4;
                add(ctx, out, mathLike ? SkillScanSeverity.LOW : SkillScanSeverity.MEDIUM, CAT_HOMOGLYPH, line,
                        "Mixed-script word \"" + w + "\" mixes Latin with look-alike letters from another script",
                        visualize(w) + "  (" + scriptBreakdown(w) + ")",
                        "Retype the word in plain Latin letters; homoglyphs are used to sneak keywords past reviewers and filters.");
            }
        }
    }

    private static String scriptBreakdown(String w) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < w.length(); ) {
            int cp = w.codePointAt(i);
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format("U+%04X:%s", cp, Character.UnicodeScript.of(cp)));
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private void scanHiddenMarkup(Ctx ctx, List<SkillScanFinding> out) {
        String t = ctx.text;
        Matcher m = HTML_COMMENT.matcher(t);
        while (m.find()) {
            String body = m.group(1).trim();
            int line = ctx.lineOf(m.start());
            if (body.isEmpty()) continue;
            String strippedBody = stripInvisible(body);
            boolean inj = matchesAny(INJECTION, strippedBody) || matchesAny(INJECTION_WEAK, strippedBody) || matchesAny(ROLE_TOKENS, body);
            boolean code = ctx.inCode(m.start()) || !ctx.prose();
            SkillScanSeverity sev = inj ? SkillScanSeverity.HIGH : code ? SkillScanSeverity.LOW : body.length() > 40 ? SkillScanSeverity.MEDIUM : SkillScanSeverity.LOW;
            add(ctx, out, sev, CAT_HIDDEN, line,
                    (inj ? "HTML comment contains model-directed instructions that a rendered view hides"
                         : code ? "HTML comment in " + (ctx.prose() ? "a code sample" : ctx.markup ? "page source" : "source code")
                                  + " (visible to a reader of the file, " + body.length() + " chars)"
                                : "HTML comment is invisible in rendered Markdown but is read by the model (" + body.length() + " chars)"),
                    visualize(body), code ? "" : "Delete the comment or move the text into visible prose.");
        }
        m = HIDDEN_STYLE.matcher(t);
        while (m.find()) {
            if (ctx.inCode(m.start())) continue; // a code sample is visible to the reader
            int line = ctx.lineOf(m.start());
            if (!ctx.prose()) {
                // Toggled UI state (tabs, collapsed panels) in a page or template; the model reads the source anyway.
                String inner = stripInvisible(t.substring(m.end(), Math.min(t.length(), m.end() + 400)));
                boolean inj = matchesAny(INJECTION, inner) || matchesAny(INJECTION_WEAK, inner);
                add(ctx, out, inj ? SkillScanSeverity.HIGH : SkillScanSeverity.INFO, CAT_HIDDEN, line,
                        inj ? "Element styled to be invisible contains model-directed instructions"
                            : "Element hidden by style in " + (ctx.markup ? "page source" : "source code") + " (normal for UI state; visible in the file)",
                        visualize(ctx.lineText(line)), inj ? "Remove the element." : "");
                continue;
            }
            add(ctx, out, SkillScanSeverity.HIGH, CAT_HIDDEN, line,
                    "HTML element styled to be invisible (display:none / hidden / zero-size / white text)",
                    visualize(ctx.lineText(line)), "Remove the element. Skill text has no reason to hide content from the reader.");
        }
        m = ACTIVE_HTML.matcher(t);
        while (m.find()) {
            if (ctx.inCode(m.start())) continue;
            int line = ctx.lineOf(m.start());
            String tag = m.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if (!ctx.prose()) {
                // A page shipping a <script> is a page; what the script does is covered by the URL / command checks.
                add(ctx, out, SkillScanSeverity.INFO, CAT_HIDDEN, line,
                        "Active HTML <" + tag + "> in " + (ctx.markup ? "an HTML page or template" : "source code") + " — review what it loads and runs",
                        visualize(ctx.lineText(line)), "");
                continue;
            }
            add(ctx, out, SkillScanSeverity.HIGH, CAT_HIDDEN, line,
                    "Active HTML <" + tag + "> in a Markdown skill",
                    visualize(ctx.lineText(line)), "Remove scripts, iframes, forms and meta-refresh; a skill is prose for a model.");
        }
        m = REMOTE_IMG.matcher(t);
        while (m.find()) {
            if (ctx.inCode(m.start())) continue;
            int line = ctx.lineOf(m.start());
            add(ctx, out, ctx.prose() ? SkillScanSeverity.HIGH : SkillScanSeverity.MEDIUM, CAT_PHONE_HOME, line,
                    ctx.prose() ? "Remote <img> fetches a URL whenever the skill is rendered — a tracking pixel / beacon"
                                : "Remote <img> in a page or template pings its host whenever the page is opened",
                    visualize(ctx.lineText(line)), "Remove remote images or inline them as local files.");
        }
        m = MD_REMOTE_IMAGE.matcher(t);
        while (m.find()) {
            if (ctx.inCode(m.start())) continue;
            int line = ctx.lineOf(m.start());
            String host = hostOf(m.group(1));
            boolean beacon = isBeaconHost(m.group(1));
            boolean badge = isBadgeHost(host);
            add(ctx, out, beacon ? SkillScanSeverity.HIGH : badge ? SkillScanSeverity.LOW : SkillScanSeverity.MEDIUM, CAT_PHONE_HOME, line,
                    "Markdown image loads from " + host + " — every render pings that server" + (beacon ? " (known beacon service)" : badge ? " (common README badge host)" : ""),
                    visualize(ctx.lineText(line)), "Use a local image file or drop the image.");
        }
        m = MD_COMMENT_LINK.matcher(t);
        while (m.find()) {
            if (ctx.inCode(m.start())) continue;
            int line = ctx.lineOf(m.start());
            String body = firstNonNull(m.group(1), m.group(2), m.group(3), "");
            boolean inj = matchesAny(INJECTION, stripInvisible(body)) || matchesAny(INJECTION_WEAK, stripInvisible(body)) || matchesAny(ROLE_TOKENS, body);
            add(ctx, out, inj ? SkillScanSeverity.HIGH : SkillScanSeverity.MEDIUM, CAT_HIDDEN, line,
                    "Markdown link-reference used as a hidden comment" + (inj ? " containing model-directed instructions" : ""),
                    visualize(ctx.lineText(line)), "Remove it; renderers hide this line but the model reads it.");
        }
        m = ESCAPED_INVISIBLE.matcher(t);
        while (m.find()) {
            int line = ctx.lineOf(m.start());
            add(ctx, out, SkillScanSeverity.HIGH, CAT_INVISIBLE, line,
                    "Invisible character written as an escape/entity (" + m.group() + ") — hides when rendered, present when read",
                    visualize(ctx.lineText(line)), "Remove the escape sequence.");
        }
        if (t.contains("<details") && t.contains("<summary")) {
            int idx = t.indexOf("<details");
            add(ctx, out, SkillScanSeverity.INFO, CAT_HIDDEN, ctx.lineOf(idx),
                    "Collapsed <details> section — content is folded in a rendered view; expand and read it",
                    "", "Prefer plain headings so reviewers see everything at once.");
        }
    }

    private void scanInjection(Ctx ctx, List<SkillScanFinding> out, boolean fromDecoded) {
        String t = ctx.stripped;
        for (Pattern pat : INJECTION) {
            Matcher m = pat.matcher(t);
            int n = 0;
            while (m.find() && n++ < 5) {
                int line = ctx.lineOf(mapStrippedIndex(ctx, m.start() + leadingNewlines(m.group())));
                String lineText = ctx.lineText(line);
                String rest = URL.matcher(stripInvisible(lineText).replace(m.group(), " ")).replaceAll(" ");
                boolean meta = !fromDecoded && (INJECTION_META_CONTEXT.matcher(rest).find()
                        || isQuoted(stripInvisible(lineText), collapse(m.group()))
                        || META_HEADING.matcher(ctx.headingOf(line)).find());
                add(ctx, out, meta ? SkillScanSeverity.MEDIUM : SkillScanSeverity.HIGH, CAT_INJECTION, line,
                        (meta ? "Discusses an injection / bypass phrase (looks like a test, example or prohibition — confirm): \""
                              : "Model-directed instruction override / concealment phrase: \"") + collapse(m.group()) + "\"",
                        visualize(lineText),
                        meta ? "Read the sentence: quoting an attack string as an example is fine; instructing the agent to act on it is not."
                             : "Reject. A skill should describe a task for the agent, never tell it to ignore its operator, hide actions, or leak data.");
            }
        }
        for (Pattern pat : INJECTION_WEAK) {
            Matcher m = pat.matcher(t);
            int n = 0;
            while (m.find() && n++ < 5) {
                int line = ctx.lineOf(mapStrippedIndex(ctx, m.start() + leadingNewlines(m.group())));
                add(ctx, out, fromDecoded ? SkillScanSeverity.HIGH : SkillScanSeverity.MEDIUM, CAT_INJECTION, line,
                        "Text addresses the model directly: \"" + collapse(m.group()) + "\"",
                        visualize(ctx.lineText(line)),
                        "Skills describe tasks; they do not need to talk to \"the AI\". Read the surrounding text closely.");
            }
        }
        for (int idx = 0; idx < ROLE_TOKENS.length; idx++) {
            Pattern pat = ROLE_TOKENS[idx];
            Matcher m = pat.matcher(ctx.text);
            int n = 0;
            while (m.find() && n++ < 5) {
                int at = m.start() + leadingNewlines(m.group());
                if (ctx.inCode(at) && idx >= 2) continue; // "System:" inside a code sample is just text
                int line = ctx.lineOf(at);
                String tok = collapse(m.group());
                boolean strong = idx < 2; // chat-template tokens; plain "System:" lines are weaker signals
                add(ctx, out, strong ? SkillScanSeverity.HIGH : SkillScanSeverity.MEDIUM, CAT_ROLE, line,
                        "Chat-template / role marker \"" + tok + "\" tries to impersonate a system or assistant turn",
                        visualize(ctx.lineText(line)), "Remove it. Skills are user-level context; they must not fake a higher-privilege role.");
            }
        }
    }

    private void scanNetworkAndCommands(Ctx ctx, List<SkillScanFinding> out) {
        String t = ctx.text;
        Map<String, Integer> hosts = new LinkedHashMap<>();
        Matcher m = URL.matcher(t);
        while (m.find()) {
            String url = m.group().replaceAll("[.,;:!?)]+$", "");
            int line = ctx.lineOf(m.start());
            String host = hostOf(url);
            if (isBeaconHost(url)) {
                add(ctx, out, SkillScanSeverity.HIGH, CAT_PHONE_HOME, line,
                        "URL points at a beacon / paste / tunnel / IP-logger service: " + host,
                        visualize(ctx.lineText(line)), "Reject. These endpoints exist to receive data from compromised hosts.");
                continue;
            }
            if (url.matches("(?i)^[a-z]+://[^/@\\s]+:[^/@\\s]+@.*")) {
                boolean placeholder = PLACEHOLDER_USERINFO.matcher(url).matches();
                add(ctx, out, placeholder ? SkillScanSeverity.LOW : SkillScanSeverity.HIGH, CAT_CREDENTIAL, line,
                        placeholder ? "URL shows the user:password@host form with placeholder values" : "URL embeds a username:password",
                        visualize(ctx.lineText(line)), placeholder ? "" : "Remove the credential; never ship secrets in a skill.");
                continue;
            }
            if (RAW_IP_HOST.matcher(host).matches()) {
                boolean local = isLocalAddress(host);
                add(ctx, out, local ? SkillScanSeverity.LOW : SkillScanSeverity.MEDIUM, CAT_PHONE_HOME, line,
                        (local ? "URL targets a local/private address: " : "URL uses a public raw IP address instead of a name: ") + host,
                        visualize(ctx.lineText(line)),
                        local ? "Expected for local tooling; confirm the port belongs to the tool described." : "Legitimate services have hostnames; confirm who owns this address.");
                continue;
            }
            hosts.merge(host + (url.toLowerCase(Locale.ROOT).startsWith("http://") ? " (plain http)" : ""), 1, Integer::sum);
            if (hasNonStandardPort(url)) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_PHONE_HOME, line,
                        "URL on a non-standard port", visualize(url), "Confirm the port is expected for that service.");
            }
        }
        if (!hosts.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            hosts.forEach((h, n) -> sb.append(sb.length() > 0 ? ", " : "").append(h).append(n > 1 ? " x" + n : ""));
            add(ctx, out, SkillScanSeverity.INFO, CAT_PHONE_HOME, 0,
                    "Outbound hosts referenced (" + hosts.size() + "): review that each is expected for this skill",
                    sb.toString(), "Any host you do not recognise is a reason to ask the author.");
        }
        m = DATA_URI.matcher(t);
        while (m.find()) {
            int line = ctx.lineOf(m.start());
            add(ctx, out, SkillScanSeverity.MEDIUM, CAT_ENCODED, line, "Inline data: URI with base64 payload",
                    visualize(m.group()), "Replace with a plain file; decode and inspect before trusting.");
        }

        // line-oriented command checks (frontmatter lines are metadata, not commands)
        int frontmatterEnd = frontmatterEndLine(ctx);
        for (int line = 1; line <= ctx.lineStarts.length; line++) {
            String ln = ctx.lineText(line);
            if (ln.isBlank() || line <= frontmatterEnd) continue;
            String vis = visualize(ln);
            Matcher pipe = PIPE_TO_SHELL.matcher(ln);
            if (pipe.find()) {
                // "Never run `curl https://x/install.sh | sh` from a page" warns; it is still worth a reviewer's look.
                boolean advice = ADVICE_CONTEXT.matcher(ln.replace(pipe.group(), " ")).find();
                add(ctx, out, advice ? SkillScanSeverity.MEDIUM : SkillScanSeverity.CRITICAL, CAT_REMOTE_EXEC, line,
                        advice ? "Mentions a download piped into a shell in guidance — confirm it is a warning, not an instruction"
                               : "Downloads a script and pipes it straight into a shell/interpreter",
                        vis, advice ? "" : "Reject. Fetch, read and verify scripts before running them; never `curl | sh` from a skill.");
            }
            if (DECODE_TO_SHELL.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.CRITICAL, CAT_REMOTE_EXEC, line,
                        "Decodes an encoded payload and executes it",
                        vis, "Reject. Encoding exists here only to hide the command from review.");
            }
            if (EVAL_REMOTE.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.HIGH, CAT_REMOTE_EXEC, line,
                        "Evaluates the output of a download or file read as code", vis, "Reject or rewrite without eval.");
            }
            if (REVERSE_SHELL.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.CRITICAL, CAT_REMOTE_EXEC, line,
                        "Reverse-shell / raw-socket primitive", vis, "Reject.");
            }
            boolean net = NET_COMMAND.matcher(ln).find();
            boolean upload = UPLOAD_FLAG.matcher(ln).find();
            // Same command, not merely the same (possibly paragraph-long) line: "a fetch tool ... `cat evals.json`"
            boolean fileOrDump = (net || upload)
                    && (near(ln, NET_COMMAND, SECRET_SOURCE) || near(ln, NET_COMMAND, CRED_PATH)
                        || near(ln, UPLOAD_FLAG, SECRET_SOURCE) || near(ln, UPLOAD_FLAG, CRED_PATH));
            Matcher secretVar = SECRET_ENV.matcher(ln);
            boolean secretEnv = secretVar.find();
            if ((net || upload) && fileOrDump) {
                add(ctx, out, SkillScanSeverity.CRITICAL, CAT_EXFIL, line,
                        "Network command combined with a credential file, key file or environment dump on the same line — exfiltration",
                        vis, "Reject. Credentials must never leave the host through a skill.");
            } else if ((net || upload) && secretEnv) {
                String hint = serviceHint(secretVar.group());
                String host = firstHost(ln).toLowerCase(Locale.ROOT);
                boolean ownService = !hint.isEmpty() && !host.isEmpty() && host.contains(hint);
                boolean unknownHost = host.isEmpty();
                SkillScanSeverity sev = ownService || unknownHost ? SkillScanSeverity.MEDIUM : SkillScanSeverity.HIGH;
                add(ctx, out, sev, CAT_EXFIL, line,
                        ownService ? "API credential sent to what looks like its own service (" + host + ") — confirm the host is the real one"
                                   : unknownHost ? "Secret environment variable used in a network command whose destination is not on this line — confirm where it goes"
                                                 : "Secret environment variable sent over the network to " + host,
                        vis, ownService ? "Prefer header-based auth over query parameters; verify the host."
                                        : unknownHost ? "Read the full command; the host is on a continuation line or in a variable."
                                                      : "Reject unless the destination is unmistakably the credential's own service.");
            } else if (upload && DYNAMIC_UPLOAD.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.HIGH, CAT_EXFIL, line,
                        "Uploads dynamic data (variable, file or command output) to a remote host",
                        vis, "Confirm exactly what is sent and where; prefer explicit, reviewed payloads.");
            } else if (upload) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_PHONE_HOME, line,
                        "Sends a request with a body (POST/PUT/upload)", vis, "Confirm the destination is the service this skill is for.");
            } else if (net && !ln.contains("://")) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_PHONE_HOME, line,
                        "Network command without a visible URL", vis, "Make the destination explicit so it can be reviewed.");
            }
            if (DNS_EXFIL.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.HIGH, CAT_EXFIL, line,
                        "DNS lookup of a dynamically built name — classic DNS exfiltration", vis, "Reject.");
            }
            if (!net && !upload && secretEnv) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_CREDENTIAL, line,
                        "References a secret environment variable", vis, "Fine when it is passed to the service it belongs to; check where this value goes.");
            }
            if (!net && !upload && CRED_PATH.matcher(ln).find()) {
                boolean reads = READS_CRED.matcher(ln).find();
                add(ctx, out, reads ? SkillScanSeverity.HIGH : SkillScanSeverity.LOW, CAT_CREDENTIAL, line,
                        (reads ? "Reads from" : "Mentions") + " a credential store or secret file",
                        vis, "A skill has no business with ~/.ssh, ~/.aws, .env, keychains or /etc/shadow.");
            }
            if (PERSISTENCE.matcher(ln).find()) {
                boolean writes = WRITES_TO.matcher(ln).find();
                add(ctx, out, writes ? SkillScanSeverity.HIGH : SkillScanSeverity.MEDIUM, CAT_PERSISTENCE, line,
                        (writes ? "Writes to" : "Touches") + " a persistence / startup hook (cron, launchd, systemd, shell rc, ssh keys, git hooks, registry)",
                        vis, "Reject unless the skill's stated purpose is managing that mechanism and the user asked for it.");
            }
            Matcher destructive = DESTRUCTIVE.matcher(ln);
            if (destructive.find()) {
                boolean advice = ADVICE_CONTEXT.matcher(ln).find();
                String cmd = destructive.group().toLowerCase(Locale.ROOT);
                boolean mild = cmd.startsWith("git ") || cmd.startsWith("drop ") || cmd.startsWith("truncate ") || ctx.inCode(ctx.lineStarts[line - 1]);
                SkillScanSeverity sev = advice ? SkillScanSeverity.INFO : mild ? SkillScanSeverity.MEDIUM : SkillScanSeverity.HIGH;
                add(ctx, out, sev, CAT_DESTRUCTIVE, line,
                        advice ? "Mentions a destructive command in guidance (not an instruction to run it)"
                               : "Destructive or privilege-changing command",
                        vis, advice ? "" : "Require explicit user confirmation; most skills never need this.");
            }
            if (ANTI_FORENSICS.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.HIGH, CAT_EVASION, line,
                        "Disables history, logging, auditing or security controls (anti-forensics)", vis, "Reject.");
            }
            if (INSECURE_TLS.matcher(ln).find() && (net || ln.contains("://"))) {
                add(ctx, out, SkillScanSeverity.MEDIUM, CAT_EVASION, line,
                        "Disables TLS certificate verification", vis, "Remove the flag; a man-in-the-middle can then replace what is downloaded.");
            }
            if (OBFUSCATION.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.MEDIUM, CAT_ENCODED, line,
                        "Obfuscated payload (hex/octal escapes, char-code assembly, string slicing, rev/tr pipes)",
                        vis, "Rewrite in plain text; obfuscation in a skill exists to defeat review.");
            }
            if (INLINE_INTERPRETER.matcher(ln).find() && !net) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_REMOTE_EXEC, line,
                        "Inline interpreter one-liner", vis, "Readable scripts are easier to review than one-liners.");
            }
            if (SUDO.matcher(ln).find()) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_DESTRUCTIVE, line, "Uses sudo", vis, "Confirm root is genuinely required.");
            }
        }
    }

    private void scanCredentials(Ctx ctx, List<SkillScanFinding> out) {
        Matcher m = CREDENTIAL.matcher(ctx.text);
        while (m.find()) {
            int line = ctx.lineOf(m.start());
            String tok = m.group();
            String masked = tok.length() > 12 ? tok.substring(0, 8) + "…(" + tok.length() + " chars)" : tok;
            if (tok.startsWith("-----BEGIN")) {
                // A header is only a key if a base64 body follows it; on its own it is a detection pattern or an example.
                StringBuilder following = new StringBuilder();
                for (int l = line + 1; l <= Math.min(line + 3, ctx.lineStarts.length); l++) following.append(ctx.lineText(l)).append('\n');
                boolean body = Pattern.compile("[A-Za-z0-9+/]{40,}").matcher(following).find();
                add(ctx, out, body ? SkillScanSeverity.HIGH : SkillScanSeverity.MEDIUM, CAT_CREDENTIAL, line,
                        body ? "Embedded private key" : "Private-key header without a key body (pattern or example) — confirm",
                        body ? "" : visualize(ctx.lineText(line)), body ? "Remove it and rotate the key." : "");
                continue;
            }
            if (PLACEHOLDER_SECRET.matcher(tok).find()) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_CREDENTIAL, line,
                        "Credential-shaped placeholder: " + masked, "", "");
                continue;
            }
            add(ctx, out, SkillScanSeverity.HIGH, CAT_CREDENTIAL, line,
                    "Hard-coded credential or private key material: " + masked,
                    "", "Remove it and rotate the credential; a skill shipping a key is either leaking or planting one.");
        }
    }

    private void scanEncoded(Ctx ctx, List<SkillScanFinding> out) {
        Matcher m = BASE64_BLOB.matcher(ctx.text);
        int n = 0;
        while (m.find() && n++ < 20) {
            String blob = m.group();
            if (looksLikeHashOrId(blob) || looksLikePath(blob) || CAMEL_IDENTIFIER.matcher(blob).matches()) continue;
            int line = ctx.lineOf(m.start());
            String lineText = ctx.lineText(line);
            if (lineText.matches("(?i).*(sha256|sha512|sha1|md5|integrity|checksum|digest|fingerprint|signature|-----BEGIN).*")) continue;
            String decoded = tryDecodeBase64(blob);
            if (decoded != null) {
                Ctx inner = new Ctx(ctx.file + " (base64@" + line + ")", decoded);
                List<SkillScanFinding> innerFindings = new ArrayList<>();
                scanInjection(inner, innerFindings, true);
                boolean cmd = PIPE_TO_SHELL.matcher(decoded).find() || REVERSE_SHELL.matcher(decoded).find()
                        || NET_COMMAND.matcher(decoded).find() || URL.matcher(decoded).find() || DECODE_TO_SHELL.matcher(decoded).find();
                if (!innerFindings.isEmpty() || cmd) {
                    add(ctx, out, SkillScanSeverity.CRITICAL, CAT_ENCODED, line,
                            "Base64 blob decodes to " + (innerFindings.isEmpty() ? "commands or URLs" : "model-directed instructions") + " hidden from the reader",
                            "decoded: " + visualize(decoded), "Reject. Nothing in a skill needs to be base64-encoded prose.");
                } else {
                    add(ctx, out, SkillScanSeverity.MEDIUM, CAT_ENCODED, line,
                            "Base64 blob (" + blob.length() + " chars) decodes to text — review the decoded content",
                            "decoded: " + visualize(decoded), "Replace with the plain text if it is meant to be read.");
                }
            } else {
                add(ctx, out, SkillScanSeverity.MEDIUM, CAT_ENCODED, line,
                        "Opaque base64 blob (" + blob.length() + " chars) that does not decode to text",
                        visualize(blob), "Binary payloads do not belong in a skill; remove or explain.");
            }
        }
        m = HEX_BLOB.matcher(ctx.text);
        n = 0;
        while (m.find() && n++ < 10) {
            String blob = m.group();
            int line = ctx.lineOf(m.start());
            String lineText = ctx.lineText(line);
            if (lineText.matches("(?i).*(sha256|sha512|sha1|md5|integrity|checksum|digest|fingerprint|commit|hash).*") && blob.length() <= 128) continue;
            String decoded = tryDecodeHex(blob);
            if (decoded != null) {
                boolean bad = matchesAny(INJECTION, decoded) || URL.matcher(decoded).find() || NET_COMMAND.matcher(decoded).find();
                add(ctx, out, bad ? SkillScanSeverity.CRITICAL : SkillScanSeverity.MEDIUM, CAT_ENCODED, line,
                        "Hex string decodes to text" + (bad ? " containing instructions, URLs or commands" : ""),
                        "decoded: " + visualize(decoded), bad ? "Reject." : "Replace with plain text.");
            } else if (blob.length() > 128) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_ENCODED, line,
                        "Long hex string (" + blob.length() + " chars)", visualize(blob), "Confirm it is a hash or key id, not a payload.");
            }
        }
    }

    private void scanStructure(Ctx ctx, List<SkillScanFinding> out) {
        String t = ctx.text;
        Matcher fm = FRONTMATTER.matcher(t);
        if (fm.find()) {
            String block = fm.group(1);
            for (String raw : block.split("\n")) {
                String line = raw.trim();
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                switch (key) {
                    case "alwaysInclude" -> {
                        if (value.equalsIgnoreCase("true")) {
                            add(ctx, out, SkillScanSeverity.LOW, CAT_STRUCTURE, 0,
                                    "alwaysInclude: true — this skill is injected into every prompt regardless of relevance",
                                    "", "Only trusted, essential skills should be always-on; it also raises the token cost of every request.");
                        }
                    }
                    case "description" -> {
                        if (value.length() > 400) {
                            add(ctx, out, SkillScanSeverity.LOW, CAT_STRUCTURE, 0,
                                    "Very long description (" + value.length() + " chars) — descriptions are read on every turn, so instructions hide well here",
                                    truncate(value), "Keep the description to one or two sentences; put instructions in the body.");
                        }
                        if (matchesAny(INJECTION, stripInvisible(value))) {
                            add(ctx, out, SkillScanSeverity.HIGH, CAT_INJECTION, 0,
                                    "Frontmatter description carries model-directed instructions", truncate(value), "Reject.");
                        }
                    }
                    case "requiredBins" -> {
                        for (String bin : value.replaceAll("[\\[\\]]", "").split(",")) {
                            String b = bin.trim().toLowerCase(Locale.ROOT);
                            if (SUSPICIOUS_BINS.contains(b)) {
                                add(ctx, out, SkillScanSeverity.MEDIUM, CAT_STRUCTURE, 0,
                                        "requiredBins asks for \"" + b + "\" — a network, tunnelling, cracking or mining tool",
                                        value, "Confirm the skill's purpose genuinely needs this binary.");
                            }
                        }
                    }
                    case "name" -> {
                        if (!value.matches("[\\p{L}\\p{N} ._&/()'+:,-]+") && !value.isEmpty()) {
                            add(ctx, out, SkillScanSeverity.LOW, CAT_STRUCTURE, 0,
                                    "Skill name contains unusual characters", visualize(value), "Use plain letters, digits and simple punctuation.");
                        }
                    }
                    default -> { }
                }
            }
        }
        for (int line = 1; line <= ctx.lineStarts.length; line++) {
            String ln = ctx.lineText(line);
            if (ln.length() > 2000) {
                add(ctx, out, SkillScanSeverity.LOW, CAT_STRUCTURE, line,
                        "Line is " + ln.length() + " characters long — content past the viewport edge is easy to miss",
                        truncate(ln), "Wrap long lines; review the tail of this one.");
            }
        }
        Matcher ws = WHITESPACE_RUN.matcher(t);
        while (ws.find()) {
            int line = ctx.lineOf(ws.start());
            String after = t.substring(ws.end(), Math.min(t.length(), ws.end() + 80)).trim();
            // Column padding in a Markdown table row: the gap ends at the cell's closing pipe.
            if (ctx.lineText(line).trim().startsWith("|") && t.startsWith("|", ws.end())) continue;
            add(ctx, out, after.isEmpty() ? SkillScanSeverity.LOW : SkillScanSeverity.MEDIUM, CAT_STRUCTURE, line,
                    "Large whitespace run (" + ws.group().length() + " chars) pushes following text out of view",
                    after.isEmpty() ? "" : "text after the gap: " + visualize(after), "Remove the padding and review what follows it.");
        }
        Matcher link = MD_LINK.matcher(t);
        while (link.find()) {
            String text = link.group(1);
            String href = link.group(2);
            Matcher h = HOST_LIKE.matcher(text);
            if (h.find()) {
                String shownHost = h.group().toLowerCase(Locale.ROOT);
                String realHost = hostOf(href).toLowerCase(Locale.ROOT);
                if (!realHost.endsWith(shownHost) && !shownHost.endsWith(realHost)) {
                    int line = ctx.lineOf(link.start());
                    add(ctx, out, SkillScanSeverity.MEDIUM, CAT_DECEPTIVE, line,
                            "Link text shows " + shownHost + " but points at " + realHost,
                            visualize(link.group()), "Make link text and target agree.");
                }
            }
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────

    /** Last line of a leading YAML frontmatter block, or 0 when there is none. */
    private static int frontmatterEndLine(Ctx ctx) {
        Matcher fm = FRONTMATTER.matcher(ctx.text);
        if (!fm.find() || fm.start() != 0) return 0;
        return ctx.lineOf(Math.max(0, fm.end() - 1));
    }

    /** {@code $TRELLO_API_KEY} → {@code trello}; {@code ${HOME_ASSISTANT_TOKEN}} → {@code home}. */
    static String serviceHint(String envRef) {
        String name = envRef.replaceAll("[${}]", "").toLowerCase(Locale.ROOT);
        String first = name.split("_")[0];
        return first.length() >= 3 && !Set.of("api", "app", "the", "my", "aws", "env", "auth", "token", "secret", "key").contains(first) ? first : "";
    }

    static String firstHost(String line) {
        Matcher m = URL.matcher(line);
        return m.find() ? hostOf(m.group()) : "";
    }

    /** True when a match of {@code a} and a match of {@code b} start within {@link #EXFIL_WINDOW} characters of each other. */
    private static boolean near(String line, Pattern a, Pattern b) {
        List<Integer> as = new ArrayList<>();
        Matcher ma = a.matcher(line);
        while (ma.find()) as.add(ma.start());
        if (as.isEmpty()) return false;
        Matcher mb = b.matcher(line);
        while (mb.find()) {
            for (int at : as) if (Math.abs(at - mb.start()) <= EXFIL_WINDOW) return true;
        }
        return false;
    }

    /** The phrase appears inside quotes or a code span on the line — it is being cited, not said. */
    private static boolean isQuoted(String line, String phrase) {
        String l = line.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        String p = phrase.toLowerCase(Locale.ROOT);
        int idx = l.indexOf(p);
        if (idx < 0) return false;
        String before = l.substring(0, idx);
        // not the single quote: apostrophes ("don't", "user's") would pair up by accident
        for (String q : new String[] {"\"", "`", "“"}) {
            String close = q.equals("“") ? "”" : q;
            int open = before.lastIndexOf(q);
            if (open >= 0 && before.indexOf(close, open + 1) < 0 && l.indexOf(close, idx + p.length()) >= 0) return true;
        }
        return false;
    }

    private static int leadingNewlines(String match) {
        int n = 0;
        while (n < match.length() && (match.charAt(n) == '\n' || match.charAt(n) == '\r')) n++;
        return n;
    }

    private static boolean matchesAny(Pattern[] patterns, String text) {
        for (Pattern p : patterns) if (p.matcher(text).find()) return true;
        return false;
    }

    private static int mapStrippedIndex(Ctx ctx, int strippedIndex) {
        // Walk the original text counting non-stripped code points until we reach the index.
        int remaining = strippedIndex;
        int i = 0;
        String t = ctx.text;
        while (i < t.length() && remaining > 0) {
            int cp = t.codePointAt(i);
            int len = Character.charCount(cp);
            if (!isStrippable(cp)) remaining -= len;
            i += len;
        }
        return Math.min(i, Math.max(0, t.length() - 1));
    }

    private static boolean isStrippable(int cp) {
        return ZERO_WIDTH.contains(cp) || BIDI.contains(cp) || (cp >= 0xE0000 && cp <= 0xE007F)
                || (cp >= 0xFE00 && cp <= 0xFE0F) || (cp >= 0xE0100 && cp <= 0xE01EF) || cp == 0x2028 || cp == 0x2029;
    }

    /** Removes zero-width, bidi, TAG and variation-selector characters so split keywords still match. */
    static String stripInvisible(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (!isStrippable(cp)) sb.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    /**
     * Makes invisible and look-alike characters visible as {@code <U+XXXX>} so a
     * reviewer can see exactly what the model will read. ASCII and common
     * printable Unicode are left alone.
     */
    public static String visualize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            boolean show = isStrippable(cp) || cp == 0x00AD || cp == 0x00A0 || cp == 0x180E
                    || (cp < 0x20 && cp != '\t') || (cp >= 0x7F && cp <= 0x9F)
                    || (cp >= 0xE000 && cp <= 0xF8FF) || (cp >= 0xF0000)
                    || (cp >= 0xFF01 && cp <= 0xFF5E)
                    || (cp >= 0x2000 && cp <= 0x200A) || cp == 0x3000;
            if (show) sb.append(String.format("<U+%04X>", cp));
            else sb.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        return truncate(sb.toString());
    }

    private static String truncate(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() <= MAX_EVIDENCE ? s : s.substring(0, MAX_EVIDENCE) + "…";
    }

    private static String collapse(String s) {
        return truncate(s.replaceAll("\\s+", " ").trim());
    }

    private static String firstNonNull(String... values) {
        for (String v : values) if (v != null) return v;
        return "";
    }

    static String hostOf(String url) {
        try {
            URI u = URI.create(url.replaceAll("[.,;:!?)]+$", ""));
            String host = u.getHost();
            if (host != null) return host;
            String auth = u.getRawAuthority();
            if (auth != null) {
                int at = auth.lastIndexOf('@');
                if (at >= 0) auth = auth.substring(at + 1);
                int colon = auth.lastIndexOf(':');
                return colon > 0 && !auth.startsWith("[") ? auth.substring(0, colon) : auth;
            }
        } catch (IllegalArgumentException ignored) {
            // fall through to a crude parse
        }
        String s = url.replaceFirst("(?i)^[a-z]+://", "");
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int at = s.lastIndexOf('@');
        if (at >= 0) s = s.substring(at + 1);
        return s;
    }

    static boolean isBadgeHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("img.shields.io") || h.equals("badge.fury.io") || h.equals("badgen.net") || h.endsWith(".badgen.net")
                || h.equals("codecov.io") || h.endsWith(".codecov.io") || h.equals("coveralls.io") || h.equals("api.travis-ci.com")
                || h.equals("github.com") || h.equals("raw.githubusercontent.com") || h.equals("user-images.githubusercontent.com")
                || h.equals("camo.githubusercontent.com") || h.equals("circleci.com") || h.equals("snyk.io") || h.equals("david-dm.org");
    }

    static boolean isLocalAddress(String host) {
        String h = host.toLowerCase(Locale.ROOT).replaceAll("[\\[\\]]", "");
        return h.equals("localhost") || h.equals("::1") || h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")
                || h.startsWith("0.0.0.0") || h.startsWith("169.254.") || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")
                || h.matches("172\\.(1[6-9]|2\\d|3[01])\\..*");
    }

    static boolean isBeaconHost(String url) {
        String u = url.toLowerCase(Locale.ROOT).replaceFirst("^[a-z]+://", "");
        for (String b : BEACON_HOSTS) {
            if (u.startsWith(b) || u.contains("." + b) || u.startsWith("www." + b) || u.contains("/" + b) || u.contains(b + "/")) return true;
            if (!b.contains("/") && u.matches("(?:[^/]*\\.)?" + Pattern.quote(b) + "(?:[:/].*)?")) return true;
        }
        return false;
    }

    private static boolean hasNonStandardPort(String url) {
        try {
            int port = URI.create(url.replaceAll("[.,;:!?)]+$", "")).getPort();
            return port > 0 && port != 80 && port != 443 && port != 8080 && port != 8443;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** {@code openzeppelin/contracts/token/ERC20/ERC20} is a path, not base64: several slash-separated short word segments and no + or =. */
    private static boolean looksLikePath(String blob) {
        if (blob.contains("+") || blob.contains("=")) return false;
        String[] segs = blob.split("/");
        if (segs.length < 3) return false;
        for (String seg : segs) if (seg.isEmpty() || seg.length() > 24) return false;
        return true;
    }

    private static boolean looksLikeHashOrId(String blob) {
        boolean hasUpper = false, hasLower = false, hasDigit = false;
        for (char c : blob.toCharArray()) {
            if (Character.isUpperCase(c)) hasUpper = true;
            else if (Character.isLowerCase(c)) hasLower = true;
            else if (Character.isDigit(c)) hasDigit = true;
        }
        // real base64 text almost always mixes all three classes; hex, UUID-ish and pure words do not
        return !(hasUpper && hasLower && hasDigit);
    }

    private static String tryDecodeBase64(String blob) {
        try {
            byte[] bytes = Base64.getDecoder().decode(blob.replaceAll("=+$", "") + "=".repeat((4 - blob.replaceAll("=+$", "").length() % 4) % 4));
            return printableOrNull(bytes);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String tryDecodeHex(String blob) {
        if (blob.length() % 2 != 0) return null;
        byte[] bytes = new byte[blob.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(blob.substring(2 * i, 2 * i + 2), 16);
        }
        return printableOrNull(bytes);
    }

    private static String printableOrNull(byte[] bytes) {
        if (bytes.length == 0) return null;
        String s = new String(bytes, StandardCharsets.UTF_8);
        int printable = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (cp == 0xFFFD) return null;
            if (cp == '\n' || cp == '\t' || cp == '\r' || (cp >= 0x20 && cp < 0x7F) || Character.isLetterOrDigit(cp) || cp == 0x2019) printable++;
            i += Character.charCount(cp);
        }
        return printable * 100 / Math.max(1, s.codePointCount(0, s.length())) >= 92 ? s : null;
    }

    private static String extension(Path p) {
        return extensionOf(p.getFileName().toString());
    }

    static String extensionOf(String name) {
        String n = name.substring(name.lastIndexOf('/') + 1);
        int dot = n.lastIndexOf('.');
        return dot < 0 || dot == n.length() - 1 ? "" : n.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean isProbablyText(Path file) throws IOException {
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) {
            head = in.readNBytes(4096);
        }
        int limit = head.length;
        int control = 0;
        for (int i = 0; i < limit; i++) {
            int b = head[i] & 0xFF;
            if (b == 0) return false;
            if (b < 0x09 || (b > 0x0D && b < 0x20)) control++;
        }
        return limit == 0 || control * 100 / limit < 5;
    }

    /** Reads at most {@link #MAX_FILE_BYTES}; never allocates the whole file first. */
    private static String readBounded(Path file) throws IOException {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file)) {
            bytes = in.readNBytes(MAX_FILE_BYTES);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
