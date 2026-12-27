package com.apkmanager.app.installer

import org.junit.Assert.*
import org.junit.Test

class DownloadPolicyTest {
    private val installed = ApkIdentity("app.expected", 10, setOf("signer"))
    private val next = installed.copy(version = 11)
    private fun check(apk: ApkIdentity, old: ApkIdentity? = installed, update: Boolean = true) =
        DownloadPolicy.validate(apk, listOf(installed.name), old, update)

    @Test fun allowsSameSigner() { check(next) }
    @Test fun allowsFirstInstallFromExpectedPackage() { check(next, null, false) }
    @Test fun blocksWrongPackageEvenOnFirstInstall() {
        assertThrows(IllegalArgumentException::class.java) { check(next.copy(name = "wrong.app"), null, false) }
    }
    @Test fun blocksChangedOrAdditionalSigner() {
        listOf(emptySet(), setOf("other"), setOf("signer", "other")).forEach { signers ->
            assertThrows(IllegalArgumentException::class.java) { check(next.copy(signers = signers)) }
        }
    }
    @Test fun blocksDowngrade() {
        assertThrows(IllegalArgumentException::class.java) { check(next.copy(version = 9)) }
    }
    @Test fun blocksUnexpectedReinstall() {
        assertThrows(IllegalArgumentException::class.java) { check(next, null) }
    }
}
