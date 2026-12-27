package com.apkmanager.app.installer

import android.os.Binder
import com.apkmanager.app.installer.OfflineSession.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineSessionTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before fun setup() {
        ShadowProcess.setUid(10123)
        context.applicationInfo.sourceDir = "/data/app/~~test_==/com.apkmanager.app-X+4==/base.apk"
    }

    @Test fun requiresOptInAndSingleUseTicket() = runBlocking {
        val session = OfflineSession(context)
        session.start { fail("Disabled") }
        assertEquals(State.OFF, session.state.value)
        session.enable()
        session.start { command ->
            val ticket = command.substringBefore(" </dev/null").substringAfterLast(' ')
            assertFalse(session.attach("wrong", Binder()))
            session.start { fail("Duplicate launch") }
            assertTrue(session.attach(ticket, Binder()))
            assertFalse(session.attach(ticket, Binder()))
        }
        assertEquals(State.READY, session.state.value)
        assertEquals(State.WAITING, OfflineSession(context).state.value)
        session.stop(disable = true)
        assertNull(session.service())
        assertEquals(State.OFF, OfflineSession(context).state.value)
    }

    @Test fun rejectLateCallbacksAndAllowRetry() = runBlocking {
        val session = OfflineSession(context)
        session.enable()
        session.start { error("No connection") }
        assertEquals(State.FAILED, session.state.value)
        session.enable()
        session.start { command ->
            val ticket = command.substringBefore(" </dev/null").substringAfterLast(' ')
            session.stop(disable = false)
            assertFalse(session.attach(ticket, Binder()))
        }
        assertEquals(State.WAITING, session.state.value)
    }

    @Test fun rejectSecondaryProfile() = runBlocking {
        ShadowProcess.setUid(1010123)
        val session = OfflineSession(context)
        session.enable()
        session.start { fail("Wrong user") }
        assertEquals(State.FAILED, session.state.value)
    }

    @Test fun serviceRejectsWrongCallerAndProfile() {
        val uid = Binder.getCallingUid()
        assertTrue(LocalPackageService(uid + 1).uninstall("invalid", 0).contains("Check failed"))
        assertTrue(LocalPackageService(uid).uninstall("invalid", 10).contains("Check failed"))
    }
}
