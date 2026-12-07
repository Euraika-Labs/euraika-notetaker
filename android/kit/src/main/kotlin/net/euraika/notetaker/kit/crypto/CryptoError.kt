package net.euraika.notetaker.kit.crypto

/** Every failure in EuraikaNotetakerKit's crypto; the kinds say what went wrong, never which bytes. Mirrors CryptoError in Sodium.swift. */
enum class CryptoError {
    BadPoint, BadKey, BadLength, Decrypt, HandshakeFailed, HandshakeDone, NotYourTurn, NotDone, AlreadySplit, NonceExhausted, SecretUsed
}

/** Thrown by the crypto code; [error] is the kind. No stack trace: these are expected outcomes, not bugs. */
class CryptoException(val error: CryptoError) : Exception(error.name, null, false, false) {
    override fun equals(other: Any?) = other is CryptoException && other.error == error
    override fun hashCode() = error.hashCode()
}

internal fun fail(e: CryptoError): Nothing = throw CryptoException(e)
