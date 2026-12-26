package com.seanti.gphotosfreer

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the sign-ins encrypted with a key that never leaves the phone's keystore. */
class SavedAccounts(private val context: Context) : AccountStore {
    private val prefs = context.getSharedPreferences("sign-in", Context.MODE_PRIVATE)

    init { // the first test version kept a single sign-in
        prefs.getString("account", null)?.let { old ->
            decrypt(old)?.let { text -> save(savedEmail(text), text) }
            prefs.edit().remove("account").apply()
        }
    }

    override fun emails() = prefs.all.keys.filter { it.startsWith(PREFIX) }.map { it.removePrefix(PREFIX) }.sorted()
    override fun load(email: String) = prefs.getString(PREFIX + email, null)?.let(::decrypt)
    override fun save(email: String, signIn: String) = prefs.edit().putString(PREFIX + email, encrypt(signIn)).apply()
    override fun remove(email: String) {
        prefs.edit().remove(PREFIX + email).remove("storage:$email").apply()
        pictureFile(email).delete()
        copiesFile(email).delete()
    }
    override fun storage(email: String): Storage? = prefs.getString("storage:$email", null)?.split(",")?.map { it.toLong() }
        ?.let { (used, total, drive, gmail, photos) -> Storage(used, total, drive, gmail, photos) }
    override fun saveStorage(email: String, storage: Storage) =
        prefs.edit().putString("storage:$email", storage.run { listOf(used, total, drive, gmail, photos) }.joinToString(",")).apply()
    override fun picture(email: String) = BitmapFactory.decodeFile(pictureFile(email).path)?.asImageBitmap()
    override fun savePicture(email: String, image: ByteArray) = pictureFile(email).writeBytes(image)
    private fun pictureFile(email: String) = File(context.filesDir, "picture-" + Uri.encode(email))
    override fun copies(email: String) = copiesFile(email).takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { line ->
        line.split(" ").takeIf { it.size == 3 }?.let { (old, new, shared) -> Copied(old, new, shared == "true") }
    }
    override fun addCopy(email: String, copy: Copied) = copiesFile(email).appendText(line(copy))
    override fun saveCopies(email: String, copies: List<Copied>) = copiesFile(email).writeText(copies.joinToString("", transform = ::line))
    private fun line(copy: Copied) = "${copy.oldKey} ${copy.newKey} ${copy.shared}\n"
    private fun copiesFile(email: String) = File(context.filesDir, "copies-" + Uri.encode(email))
    override var options: Options
        get() = Options.read(prefs.getString("options", null))
        set(value) = prefs.edit().putString("options", value.save()).apply()
    override var last: String?
        get() = prefs.getString("last", null)
        set(value) = prefs.edit().putString("last", value).apply()

    private fun decrypt(saved: String): String? = runCatching {
        val (iv, data) = saved.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        cipher.doFinal(data).decodeToString()
    }.getOrNull()

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return listOf(cipher.iv, cipher.doFinal(value.encodeToByteArray())).joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("sign-in", null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("sign-in", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private companion object { const val CIPHER = "AES/GCM/NoPadding"; const val PREFIX = "account:" }
}
