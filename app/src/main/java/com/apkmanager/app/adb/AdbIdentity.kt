package com.apkmanager.app.adb

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.pkcs.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.Date
import java.util.concurrent.TimeUnit.DAYS

/** The PKCS#8 key is the paired identity. The self-signed TLS certificate is renewable. */
internal class AdbIdentity(private val directory: File) {
    private val keyFile = File(directory, "private_key.pem")
    private val certFile = File(directory, "certificate.pem")

    fun load(create: Boolean, now: Long = System.currentTimeMillis()): Pair<ByteArray, ByteArray> {
        if (create && Files.notExists(keyFile.toPath())) {
            Files.createDirectories(directory.toPath())
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            replace(keyFile, pem("PRIVATE KEY", pair.private.encoded))
        }

        // Keep the original Kadb file format. A read error must never rotate a saved key.
        val keyBytes = keyFile.readBytes()
        val encoded = keyBytes.decodeToString().lineSequence().filterNot { it.startsWith("-----") }.joinToString("")
        val factory = KeyFactory.getInstance("RSA")
        val der = Base64.getDecoder().decode(encoded)
        val key = factory.generatePrivate(PKCS8EncodedKeySpec(der))
        // Android Conscrypt does not always expose RSAPrivateCrtKey. Read the public
        // parameters encoded in the saved PKCS#8 using the packaged ASN.1 parser.
        val rsa = RSAPrivateKey.getInstance(PrivateKeyInfo.getInstance(der).parsePrivateKey())
        val publicKey = factory.generatePublic(RSAPublicKeySpec(rsa.modulus, rsa.publicExponent))
        val x509 = CertificateFactory.getInstance("X.509")
        if (certFile.exists()) {
            val saved = certFile.readBytes()
            val cert = try {
                x509.generateCertificate(saved.inputStream()) as X509Certificate
            } catch (_: CertificateException) {
                null
            }
            if (cert != null && cert.publicKey.encoded.contentEquals(publicKey.encoded) &&
                cert.notBefore.time <= now && cert.notAfter.time > now + DAYS.toMillis(7)) {
                return saved to keyBytes
            }
        }

        val name = X500Name("CN=APK Manager")
        val builder = JcaX509v3CertificateBuilder(
            name, BigInteger(128, SecureRandom()).setBit(127),
            Date(now - 60_000), Date(now + DAYS.toMillis(365)), name, publicKey
        )
        val signed = builder.build(JcaContentSignerBuilder("SHA256withRSA").build(key))
        val certificate = pem("CERTIFICATE", signed.encoded)
        x509.generateCertificate(certificate.inputStream()).verify(publicKey)
        replace(certFile, certificate)
        return certificate to keyBytes
    }

    /** Called only after the user explicitly forgets this pairing. */
    fun forget() {
        Files.deleteIfExists(keyFile.toPath())
        Files.deleteIfExists(certFile.toPath())
    }

    private fun pem(label: String, bytes: ByteArray): ByteArray =
        "-----BEGIN $label-----\n${Base64.getEncoder().encodeToString(bytes)}\n-----END $label-----".encodeToByteArray()

    private fun replace(target: File, data: ByteArray) {
        val temp = File(directory, "${target.name}.new")
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(data)
                stream.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }
}
