package com.K1rAQu.Machlator

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * The symbolic links of a macOS bundle on storage that has none. A framework is laid out as Foo.framework/Versions/A/...
 * with Versions/Current -> A, Foo -> Versions/Current/Foo and Resources -> Versions/Current/Resources, and the loader
 * opens Foo.framework/Foo. So every link that points at something inside the bundle is replaced by a copy of what it
 * points at (a file, or a whole folder), made once the bundle's real files are in place. Links that cannot be followed
 * (absolute, leading out of the bundle, dangling, or pointing at a folder they lie in) are reported, by name.
 */
object BundleLinks {
    /** A file, folder or link of the list: [path] inside the download, a link's [linkTarget] as stored. */
    class Item(val path: String, val isDir: Boolean, val size: Long, val linkTarget: String? = null)

    /** [path] is to become a copy of [target]; both relative to the bundle, [target] a real file or folder. */
    class Link(val path: String, val target: String)

    class Result(
        val links: List<Link>,
        /** "path -> target (why)" of every link that is not followed. */
        val skipped: List<String>,
        /** Bytes the copies take. */
        val bytes: Long,
    )

    private fun dirOf(path: String): String = if ('/' in path) path.substringBeforeLast('/') else ""

    fun resolve(items: List<Item>): Result {
        val real = HashMap<String, Item>()
        val raw = HashMap<String, String>()
        for (it in items) {
            if (it.linkTarget != null) raw[it.path] = it.linkTarget else real[it.path] = it
        }

        /** [path] (bundle-relative; its components may be links, "." or "..") as a path of real folders and files. */
        fun follow(path: String, depth: Int): String? {
            if (depth > 16) return null
            var cur = ArrayList<String>()
            for (c in path.split('/')) {
                when (c) {
                    "", "." -> continue
                    ".." -> if (cur.isEmpty()) return null else cur.removeAt(cur.size - 1)
                    else -> cur.add(c)
                }
                val t = raw[cur.joinToString("/")] ?: continue
                if (t.isEmpty() || t.startsWith("/")) return null
                val r = follow((cur.dropLast(1) + t.split('/')).joinToString("/"), depth + 1) ?: return null
                cur = ArrayList(r.split('/').filter { it.isNotEmpty() })
            }
            return cur.joinToString("/")
        }

        val links = ArrayList<Link>()
        val skipped = ArrayList<String>()
        for ((p, t) in raw.entries.sortedBy { it.key }) {
            val why = when {
                t.isEmpty() -> "no target"
                t.startsWith("/") -> "absolute path"
                else -> {
                    val r = follow(listOf(dirOf(p), t).filter { it.isNotEmpty() }.joinToString("/"), 0)
                    when {
                        r == null -> "leads out of the bundle or loops"
                        r.isEmpty() || p == r || p.startsWith("$r/") -> "points at a folder it lies in"
                        real[r] == null -> "nothing there"
                        else -> {
                            links += Link(p, r)
                            null
                        }
                    }
                }
            }
            if (why != null) skipped += "$p -> $t ($why)"
        }

        /** Bytes a copy of the real path [r] takes: the file, or everything in the folder, copies of links in it included. */
        fun bytesOf(r: String, depth: Int): Long {
            val item = real[r] ?: return 0
            if (!item.isDir) return item.size
            if (depth > 16) return 0
            val prefix = "$r/"
            return real.values.filter { !it.isDir && it.path.startsWith(prefix) }.sumOf { it.size } +
                links.filter { it.path.startsWith(prefix) }.sumOf { bytesOf(it.target, depth + 1) }
        }
        return Result(links, skipped, links.sumOf { bytesOf(it.target, 0) })
    }

    private fun copyFile(from: File, to: File) {
        to.parentFile?.mkdirs()
        FileInputStream(from).use { input ->
            FileOutputStream(to).use { output ->
                val buf = ByteArray(4 * 1024 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
                output.fd.sync()
            }
        }
    }

    private fun copyTree(from: File, to: File, depth: Int) {
        if (depth > 128) throw IOException("folders nested too deep under ${from.path}")
        if (from.isDirectory) {
            to.mkdirs()
            for (child in from.listFiles().orEmpty()) copyTree(child, File(to, child.name), depth + 1)
        } else {
            copyFile(from, to)
        }
    }

    /**
     * Makes the copies under [dest] (the installed bundle). A link whose target folder still waits for a link of its
     * own inside it is made after that one, so the copy is complete. Running it again makes every copy anew (an
     * interrupted run leaves nothing half-made behind). Returns the paths that could not be made.
     */
    fun materialize(dest: File, links: List<Link>): List<String> {
        val pending = ArrayList(links)
        var progress = true
        while (pending.isNotEmpty() && progress) {
            progress = false
            for (l in pending.toList()) {
                val from = File(dest, l.target)
                if (!from.exists()) continue
                if (pending.any { it !== l && (it.path == l.target || it.path.startsWith(l.target + "/")) }) continue
                val to = File(dest, l.path)
                if (to.exists()) to.deleteRecursively()
                copyTree(from, to, 0)
                pending.remove(l)
                progress = true
            }
        }
        return pending.map { it.path }
    }
}
