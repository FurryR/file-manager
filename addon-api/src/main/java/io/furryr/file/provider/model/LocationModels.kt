package io.furryr.file.provider.model

/** A persisted SAF document tree registered by the user. */
/** A persisted FTP server entry. */
data class FtpServer(
    val host: String,
    val name: String,
    val port: Int,
    val username: String,
    /** Resolved from [identityId] by the app-owned source; never persisted inline. */
    val password: String,
    val sortOrder: Int,
    val identityId: String = "",
)

/** A persisted SFTP server entry. */
data class SftpServer(
    val host: String,
    val name: String,
    val port: Int,
    val username: String,
    /** Resolved from [identityId] by the app-owned source; never persisted inline. */
    val password: String,
    val sortOrder: Int,
    val identityId: String = "",
)

/** A persisted absolute local filesystem path. */
data class LocalLocation(
    val id: String,
    val name: String,
    val path: String,
    val sortOrder: Int,
)

/** A persisted web page shown in the drawer's network group. */
data class WebLocation(
    val id: String,
    val name: String,
    val url: String,
    val sortOrder: Int,
)
