package cn.meridian.pocket

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.io.FileOutputStream
import java.io.InputStream

object OfflineAssets {
    fun root(context: Context) = File(requireNotNull(context.getExternalFilesDir(null)) {
        "未找到可用的应用存储"
    }, "brouter")

    private fun sha(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer,0,size)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Synchronized fun prepare(context: Context) {
        val root = root(context)
        context.assets.open("engine.txt").bufferedReader().useLines { lines ->
            lines.filter(String::isNotBlank).forEach { line ->
                val (hash,length,name) = line.split(' ')
                val target = File(root,name)
                if (name.endsWith(".rd5")) {
                    if (target.exists() || context.assets.list("segments4")?.contains(target.name) != true) return@forEach
                }
                if (!target.isFile || target.length()!=length.toLong() || sha(target)!=hash) {
                    copyVerified(target,context.assets.open(name),hash,length.toLong())
                }
            }
        }
    }

    private fun copyVerified(file: File,input: InputStream,hash: String, length: Long) {
        input.use { data ->
            file.parentFile!!.mkdirs()
            val tmp = File.createTempFile("meridian-", ".tmp",file.parentFile)
            try {
                FileOutputStream(tmp).use { out ->
                    val buffer=ByteArray(65536)
                    var size=0L
                    while(true) {
                        val n=data.read(buffer)
                        if (n < 0) break
                        size += n
                        require(size<=length) { "随包资源长度异常" }
                        out.write(buffer,0,n)
                    }
                    out.fd.sync()
                }
                require(tmp.length()==length && sha(tmp)==hash) { "文件校验不匹配，原有路网已保留" }
                check(tmp.renameTo(file)) { "无法安装本地路网" }
            } finally { tmp.delete() }
        }
    }
}
