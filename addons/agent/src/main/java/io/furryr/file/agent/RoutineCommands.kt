package io.furryr.file.agent

/** A deliberately small subset of `sh -c`. Anything we can't classify goes to approval. */
internal object RoutineCommands {
    private val plain = setOf(
        "pwd", "whoami", "id", "uname", "echo", "ls", "cat", "head", "tail", "wc", "du", "df",
        "stat", "basename", "dirname", "readlink", "realpath", "diff", "cmp", "cut", "tr", "nl",
        "sha256sum", "sha1sum", "md5sum", "which", "true", "false",
    )
    private val gitCommands = setOf("status", "log", "show", "diff", "ls-files", "ls-tree", "rev-parse", "rev-list", "grep", "blame")
    private val gitFlag = Regex("-(?:[0-9]+|n[0-9]*|[psuUvzbwrMCAaGSI]+|U[0-9]+)|--(?:oneline|short|branch|porcelain|stat|numstat|shortstat|summary|cached|staged|name-only|name-status|no-color|color=never|no-patch|no-renames|no-ext-diff|no-textconv|check|graph|all|decorate|abbrev-ref|show-toplevel|is-inside-work-tree|tags|heads|remotes|reverse|first-parent|no-merges|others|exclude-standard|files-with-matches|line-number|ignore-case|fixed-strings|max-count=[0-9]+|unified=[0-9]+|(?:pretty|format)=[^/]+)")
    private val searchFlag = Regex("-[a-zA-Z0-9]+|--(?:files|hidden|no-ignore|no-heading|heading|line-number|files-with-matches|files-without-match|fixed-strings|ignore-case|smart-case|count|count-matches|word-regexp|only-matching|no-config|no-filename|with-filename|no-messages|multiline|json|stats|text|vimgrep|glob|type|type-add|type-not|context|after-context|before-context|max-count|max-depth|color|include|exclude|exclude-dir)(?:=.*)?")
    private val findFlag = Regex("-(?:i?name|i?path|type|mindepth|maxdepth|size|mtime|print0?|empty|prune|o|a|not|readable|executable|newer)")
    private val printLines = Regex("(?:[0-9]+|\\$)(?:,(?:[0-9]+|\\$))?p")
    private val protected = setOf(".ssh", ".aws", ".gnupg", ".netrc", ".npmrc", ".git-credentials", "id_rsa", "id_ed25519")

    fun allows(command: String, cwd: String): Boolean {
        if (command.isBlank() || command.length > 16_384 || !cwd.startsWith('/')) return false
        val words = ArrayList<String>()
        val word = StringBuilder()
        var quote: Char? = null
        var started = false
        fun finishWord() {
            if (started) words.add(word.toString())
            word.clear()
            started = false
        }
        var i = 0
        while (i < command.length) {
            val c = command[i++]
            when {
                c == '\n' || c == '\r' || c == '\u0000' -> return false
                quote == c -> quote = null
                quote == '\'' -> word.append(c)
                c == '$' || c == '`' || c == '\\' -> return false
                quote != null -> word.append(c)
                c == '\'' || c == '"' -> { quote = c; started = true }
                c == ' ' || c == '\t' -> finishWord()
                c == '|' || c == '&' || c == ';' -> {
                    finishWord()
                    if (!readOnly(words, cwd)) return false
                    words.clear()
                    if (c != ';' && command.getOrNull(i) == c) i++ else if (c == '&') return false
                }
                c in "<>(){}~#*?[]" -> return false
                else -> { word.append(c); started = true }
            }
        }
        finishWord()
        return quote == null && readOnly(words, cwd)
    }

    private fun readOnly(words: List<String>, cwd: String): Boolean {
        val command = words.firstOrNull() ?: return false
        val args = words.drop(1)
        val root = cwd.trimEnd('/')
        for (arg in args) {
            if (arg.contains("://") || arg.contains("=/") || arg.contains(":/")) return false
            if (arg.startsWith('/') && arg != root && !arg.startsWith("$root/")) return false
            if (arg.startsWith('-') && '/' in arg) return false
            if (arg.split('/').any { it == ".." || it in protected || it == ".env" || it.startsWith(".env.") || it.endsWith(".pem") || it.endsWith(".key") }) return false
        }
        fun flagsMatch(values: List<String>, pattern: Regex) = values.all {
            !it.startsWith('-') || it == "-" || it == "--" || pattern.matches(it)
        }
        return when (command) {
            "git" -> when (args.firstOrNull()) {
                "branch" -> args.drop(1).all { it in setOf("-a", "-r", "-v", "-vv", "--list", "--show-current") }
                "--version" -> args.size == 1
                in gitCommands -> flagsMatch(args.drop(1), gitFlag)
                else -> false
            }
            "rg", "grep", "egrep", "fgrep" -> flagsMatch(args, searchFlag)
            "find" -> flagsMatch(args, findFlag)
            "sed" -> args.size >= 2 && args[0] == "-n" && printLines.matches(args[1]) &&
                args.drop(2).none { it.startsWith('-') }
            "sort" -> flagsMatch(args, Regex("-[nruhVbf]+"))
            "uniq" -> args.dropWhile { Regex("-[cdui]+").matches(it) }.let {
                it.isEmpty() || (it.size == 1 && !it.single().startsWith('-'))
            }
            "cd" -> args.size == 1 && args[0].isNotBlank() && !args[0].startsWith('-')
            else -> command in plain
        }
    }
}
