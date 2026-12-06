package io.furryr.file.addon.api.execution

/**
 * What to run. One type serves the terminal, container exec and the future
 * external client attach path.
 */
data class CommandSpec(
    val command: String,
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val cwd: String? = null,
    val termType: String = "xterm-256color",
    val rows: Int = 24,
    val cols: Int = 80,
    /**
     * Run the process as this OS user (name or numeric UID). Null inherits the
     * daemon's credentials; a root daemon can switch to any user.
     */
    val user: String? = null,
    /** Nice level for the process; negative values require a root daemon. */
    val nice: Int? = null,
    /** Pipe stdin back to the caller instead of connecting /dev/null. */
    val stdin: Boolean = false,
)
