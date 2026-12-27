package com.enderthor.kghost.fake

import android.os.Build
import android.os.Environment
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowEnvironment

/** The counterpart of [ShadowNoAllFilesAccess]: access granted, over Robolectric's temporary shared storage. */
@Implements(Environment::class)
class ShadowAllFilesAccess : ShadowEnvironment() {
    companion object {
        @JvmStatic
        @Implementation(minSdk = Build.VERSION_CODES.R)
        fun isExternalStorageManager(): Boolean = true
    }
}
