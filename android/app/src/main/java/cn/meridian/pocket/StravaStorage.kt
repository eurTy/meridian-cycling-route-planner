package cn.meridian.pocket

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.google.gson.Gson
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun AtomicFile.replace(bytes: ByteArray) {
    val output = startWrite()
    try {
        output.write(bytes)
        finishWrite(output)
    } catch (e: Exception) {
        failWrite(output)
        throw e
    }
}

internal class LocalStravaVault(context: Context) : StravaVault {
    private val file = AtomicFile(File(context.noBackupFilesDir, "strava.bin"))
    private val alias = "Meridian.Strava.v1"
    private val gson = Gson()
    private fun key(create: Boolean): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }
    @Synchronized override fun read(): StravaAccount? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        try {
            val bytes = file.readFully()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
            val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
            return gson.fromJson(String(plain, Charsets.UTF_8), StravaAccount::class.java)
        } catch (_: Exception) { throw StravaProblem("无法读取本机授权，请检查系统安全存储") }
    }
    @Synchronized override fun write(account: StravaAccount?) {
        if (account == null) return file.delete()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(true))
            check(cipher.iv.size == 12)
            file.replace(cipher.iv + cipher.doFinal(gson.toJson(account).toByteArray()))
        } catch (_: Exception) { throw StravaProblem("系统安全存储不可用，无法保存授权") }
    }
}
