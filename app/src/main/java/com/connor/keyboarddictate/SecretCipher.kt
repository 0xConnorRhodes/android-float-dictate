package com.connor.keyboarddictate

/** Encrypt/decrypt short secrets (the sync password) for storage. */
interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(encoded: String): String
}
