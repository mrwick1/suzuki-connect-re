package dev.mrwick.redline.safety

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** [SosController.fire] without an emergency contact must tell the rider, not fail silently. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SosControllerTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()

    private fun resultTitle(): String? {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val n = shadowOf(nm).getNotification(SosController.NOTIF_ID_RESULT) ?: return null
        return n.extras.getString(NotificationCompat.EXTRA_TITLE)
    }

    @Test fun missingContactPostsFailure() {
        SosController(ctx).fire(null, null)
        assertEquals("SOS FAILED", resultTitle())
    }

    @Test fun blankContactPostsFailure() {
        SosController(ctx).fire("  ", null)
        assertEquals("SOS FAILED", resultTitle())
    }
}
