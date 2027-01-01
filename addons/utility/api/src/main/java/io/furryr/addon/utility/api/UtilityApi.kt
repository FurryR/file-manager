package io.furryr.addon.utility.api

/**
 * The packaged shell utilities (`run0`, `here` and the Termux-style commands),
 * exported by the utility addon.
 *
 * The addon extracts its `assets/lib/<abi>/` payload once per version and
 * returns that directory; the daemon links the names into the directory every
 * shell gets on PATH.
 */
interface UtilityApi {
    /** Directory holding the extracted `run0`/`here`/Termux command files, or null. */
    fun binaryDir(): String?
}

