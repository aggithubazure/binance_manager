package com.binancemanager.futures.data

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

data class UiMessage(val text: String, val isError: Boolean)

/** One-shot messages shown as Snackbars. */
class UiBus {
    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 16)
    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    fun error(text: String) {
        _messages.tryEmit(UiMessage(text, true))
    }

    fun info(text: String) {
        _messages.tryEmit(UiMessage(text, false))
    }
}

/** Biometric / device credential prompt, bound to the current activity. */
class Authenticator(private val context: Context) {
    @Volatile private var activity: FragmentActivity? = null
    private val mutex = Mutex()

    /** True while a system prompt is on screen (older devices stop the activity for the credential screen). */
    @Volatile var prompting = false
        private set

    fun attach(a: FragmentActivity) {
        activity = a
    }

    fun detach(a: FragmentActivity) {
        if (activity === a) activity = null
    }

    fun isAvailable(): Boolean =
        BiometricManager.from(context).canAuthenticate(ALLOWED) == BiometricManager.BIOMETRIC_SUCCESS

    /** @return true when the user authenticated. Returns false if no activity is available or the prompt is dismissed. */
    suspend fun authenticate(title: String, subtitle: String? = null): Boolean = mutex.withLock {
            prompting = true
            try {
                withContext(Dispatchers.Main) {
            val a = activity ?: return@withContext false
            if (!isAvailable()) return@withContext false
            suspendCancellableCoroutine { cont ->
                val prompt = BiometricPrompt(
                    a,
                    ContextCompat.getMainExecutor(a),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                )
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .apply { if (subtitle != null) setSubtitle(subtitle) }
                    .setAllowedAuthenticators(ALLOWED)
                    .build()
                prompt.authenticate(info)
                cont.invokeOnCancellation { prompt.cancelAuthentication() }
            }
            }
        } finally {
            prompting = false
        }
    }

    private companion object {
        const val ALLOWED = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}
