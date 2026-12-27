package com.apkmanager.app.adb

import com.flyfishxu.kadb.cert.KadbCert
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit.DAYS

class AdbIdentityTest {
    @get:Rule val temp = TemporaryFolder()

    private fun parse(bytes: ByteArray) =
        CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate

    @Test fun legacyKeySurvivesExpiryAndRestart() {
        val directory = temp.newFolder()
        val (oldCert, oldKey) = KadbCert.get()
        File(directory, "private_key.pem").writeBytes(oldKey)
        File(directory, "certificate.pem").writeBytes(oldCert)
        val original = parse(oldCert)
        val now = original.notAfter.time + DAYS.toMillis(1)
        val (renewed, key) = AdbIdentity(directory).load(false, now)
        assertArrayEquals(oldKey, key)
        parse(renewed).checkValidity(Date(now))
        parse(renewed).verify(original.publicKey)
        assertArrayEquals(original.publicKey.encoded, parse(renewed).publicKey.encoded)
        assertArrayEquals(renewed, AdbIdentity(directory).load(false, now + DAYS.toMillis(30)).first)
    }

    @Test fun newIdentityWorksWithKadbAndSurvivesDamagedCertificate() {
        val directory = temp.newFolder()
        val identity = AdbIdentity(directory)
        val (cert, key) = identity.load(true)
        KadbCert.set(cert, key)
        assertArrayEquals(cert, identity.load(false).first)
        File(directory, "certificate.pem").writeText("interrupted write")
        val (restored, savedKey) = identity.load(false)
        parse(restored).verify(parse(cert).publicKey)
        assertArrayEquals(key, savedKey)
        identity.forget()
        assertTrue(runCatching { identity.load(false) }.isFailure)
        assertFalse(identity.load(true).second.contentEquals(key))
    }

    @Test fun unreadableKeyIsNotSilentlyReplaced() {
        val directory = temp.newFolder()
        val file = File(directory, "private_key.pem").apply { writeText("invalid") }
        assertTrue(runCatching { AdbIdentity(directory).load(true) }.isFailure)
        assertEquals("invalid", file.readText())
    }
}
