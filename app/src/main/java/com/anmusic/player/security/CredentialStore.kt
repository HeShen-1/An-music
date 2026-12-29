package com.anmusic.player.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun atomicWrite(file: File, data: ByteArray) {
    Files.createDirectories(file.parentFile!!.toPath())
    val temp = File.createTempFile(".pending-", ".tmp", file.parentFile)
    try {
        FileOutputStream(temp).use { it.write(data); it.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally { temp.delete() }
}

interface CredentialStore {
    fun get(ref: String): String?
    fun put(ref: String, password: String)
    fun delete(ref: String)
    fun prune(liveRefs: Set<String>) {}
}

class EncryptedCredentialStore(private val dir: File, private val key: () -> SecretKey = ::androidKey) : CredentialStore {
    private fun file(ref: String): File {
        require(ref.matches(Regex("[a-zA-Z0-9_-]{1,100}")))
        return File(dir, ref)
    }
    override fun get(ref: String): String? {
        val f = file(ref)
        if (!f.exists()) return null
        val bytes = f.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(ref.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
    }
    override fun put(ref: String, password: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(ref.toByteArray())
        require(cipher.iv.size == 12)
        atomicWrite(file(ref), cipher.iv + cipher.doFinal(password.toByteArray()))
    }
    override fun prune(liveRefs: Set<String>) {
        dir.listFiles()?.filter { it.isFile && it.name !in liveRefs && runCatching { java.util.UUID.fromString(it.name) }.isSuccess }
            ?.forEach { Files.deleteIfExists(it.toPath()) }
    }
    override fun delete(ref: String) { Files.deleteIfExists(file(ref).toPath()) }
}

private fun androidKey(): SecretKey {
    val alias = "AnMusic.WebDAV.v1"
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
    return generator.generateKey()
}
