package com.radium.inkwell.core.webdav

/**
 * 备份传输的两件原语：[BackupSync] 只认这一对，不认具体通道。
 * WebDAV 走 [WebDavClient]，Google Drive 走 [DriveClient]，合并与重试语义共用一套。
 *
 * etag 是「和正文同一次读取拿到的版本标记」：[putConditional] 拿它做条件写，
 * 对面已抢先写入时抛 [WebDavClient.WebDavException]（412），由 BackupSync 重读再合并。
 * 拿不到可靠版本标记时 [getSnapshot] 给 etag = null —— BackupSync 据此只读不覆盖。
 */
interface BackupTransport {
    /** 取远端快照；文件不存在返回 null */
    suspend fun getSnapshot(path: String, limit: Int? = null): WebDavClient.Snapshot?

    /**
     * 条件写入：etag 非空 = 「远端仍是这一版才写」，etag 为 null = 「不存在才建」。
     * 条件不成立抛 412。返回写入后远端的新版本标记（通道给不出时为 null）。
     */
    suspend fun putConditional(path: String, bytes: ByteArray, etag: String?): String?
}
