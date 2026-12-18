package com.vixion.recorder

import java.io.File

/**
 * The single clips folder plus its two manifests. `manifest.csv` feeds the metrics; `sanity_manifest.csv` never does.
 * All file naming, manifest appending and deletion lives here so it is testable without Android.
 */
class ClipStore(val directory: File) {

    private val manifest = File(directory, MANIFEST)
    private val sanityManifest = File(directory, SANITY_MANIFEST)

    init {
        directory.mkdirs()
    }

    /** Next free id such as real_01 or sanity_rotation_03, derived from existing files so deletions never reuse a name. */
    fun nextId(request: ClipRequest): String {
        val prefix = prefix(request)
        val used = (directory.list() ?: emptyArray())
            .mapNotNull { Regex("^${Regex.escape(prefix)}_(\\d+)\\.(mp4|csv)$").find(it)?.groupValues?.get(1)?.toInt() }
        return "%s_%02d".format(prefix, (used.maxOrNull() ?: 0) + 1)
    }

    fun videoFile(clipId: String) = File(directory, "$clipId.mp4")
    fun gyroFile(clipId: String) = File(directory, "$clipId.csv")

    /** Appends the clip's manifest row, creating the file with its header on first use. */
    fun append(clipId: String, request: ClipRequest, hasGyro: Boolean) {
        val video = "$clipId.mp4"
        val gyro = if (hasGyro) "$clipId.csv" else ""
        when (request) {
            is ClipRequest.Dataset -> appendRow(
                manifest, MANIFEST_HEADER,
                listOf(clipId, video, gyro, request.label.wire, clean(request.device), clean(request.scene), request.split.wire),
            )
            is ClipRequest.Sanity -> appendRow(
                sanityManifest, SANITY_HEADER,
                listOf(clipId, video, gyro, request.kind.wire, clean(request.device)),
            )
        }
    }

    fun list(): List<ClipRecord> = read(manifest, sanity = false) + read(sanityManifest, sanity = true)

    /** Removes the clip's files and its manifest row. */
    fun delete(clipId: String) {
        videoFile(clipId).delete()
        gyroFile(clipId).delete()
        for (file in listOf(manifest, sanityManifest)) {
            if (!file.exists()) continue
            val lines = file.readLines()
            file.writeText(lines.filterIndexed { i, line -> i == 0 || line.substringBefore(',') != clipId }.joinToString("\n", postfix = "\n"))
        }
    }

    private fun appendRow(file: File, header: String, cells: List<String>) {
        if (!file.exists() || file.length() == 0L) file.writeText(header + "\n")
        file.appendText(cells.joinToString(",") + "\n")
    }

    private fun read(file: File, sanity: Boolean): List<ClipRecord> {
        if (!file.exists()) return emptyList()
        return file.readLines().drop(1).filter { it.isNotBlank() }.map { line ->
            val cells = line.split(',')
            ClipRecord(cells[0], cells[1], cells[2], sanity, cells.drop(3).joinToString(" / "))
        }
    }

    companion object {
        const val MANIFEST = "manifest.csv"
        const val SANITY_MANIFEST = "sanity_manifest.csv"
        const val MANIFEST_HEADER = "clip_id,video,gyro,label,device,scene,split"
        const val SANITY_HEADER = "clip_id,video,gyro,kind,device"

        private fun prefix(request: ClipRequest) = when (request) {
            is ClipRequest.Dataset -> request.label.wire
            is ClipRequest.Sanity -> "sanity_${request.kind.wire}"
        }

        /** Keeps a free-text field safe for an unquoted CSV cell. */
        fun clean(value: String): String = value.trim().replace(Regex("[,\"\\r\\n]+"), "_")
    }
}
