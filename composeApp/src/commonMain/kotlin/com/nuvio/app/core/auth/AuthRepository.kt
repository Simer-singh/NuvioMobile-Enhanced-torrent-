package com.nuvio.app.core.auth

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.storage.LocalAccountDataCleaner
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.functions.functions
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

private const val KEY_HAD_ACCOUNT_SESSION = "had_account_session"
private const val KEY_SIGNED_OUT_NOTICE = "signed_out_notice"

object AuthRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AuthRepository")

    private val _state = MutableStateFlow<AuthState>(AuthState.Loading)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var initialized = false
    private var sessionStatusJob: Job? = null
    private var validatedRemoteUserId: String? = null
    private var trustNextSessionWithoutValidation = false
    private val refreshMutex = Mutex()

    fun initialize() {
        if (initialized) return
        initialized = true

        val savedAnonId = AuthStorage.loadAnonymousUserId()
        if (savedAnonId != null) {
            _state.value = AuthState.Authenticated(
                userId = savedAnonId,
                email = null,
                isAnonymous = true,
            )
        }

        sessionStatusJob = scope.launch {
            if (AuthStorage.loadFlag(KEY_SIGNED_OUT_NOTICE)) {
                _error.value = getString(Res.string.auth_notice_signed_out)
            }
            if (!SupabaseProvider.isConfigured()) {
                val bootstrapped = com.nuvio.app.core.network.OfficialBackendBootstrap.ensureConfigured()
                if (!bootstrapped) {
                    log.e { "Supabase backend URL or anon key is empty and official discovery failed; account login is unavailable in this build" }
                    if (AuthStorage.loadAnonymousUserId() == null) {
                        _error.value = unconfiguredAuthMessage()
                        _state.value = AuthState.Unauthenticated
                    }
                    return@launch
                }
                _error.value = null
                scope.launch {
                    com.nuvio.app.features.profiles.AvatarRepository.refreshAvatars(force = true)
                }
            }
            try {
                SupabaseProvider.client.auth.sessionStatus.collect { status ->
                    if (AuthStorage.loadAnonymousUserId() != null) return@collect
                    when (status) {
                        is SessionStatus.Authenticated -> {
                            val user = status.session.user
                            val userId = user?.id.orEmpty()
                            if (!validateRemoteSession(userId)) return@collect
                            AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, true)
                            AuthStorage.saveFlag(KEY_SIGNED_OUT_NOTICE, false)
                            _state.value = AuthState.Authenticated(
                                userId = userId,
                                email = user?.email,
                                isAnonymous = false,
                            )
                        }
                        is SessionStatus.NotAuthenticated -> {
                            if (AuthStorage.loadFlag(KEY_HAD_ACCOUNT_SESSION)) {
                                resetAfterLostSession()
                            } else {
                                _state.value = AuthState.Unauthenticated
                            }
                        }
                        is SessionStatus.Initializing -> {
                            if (AuthStorage.loadAnonymousUserId() == null) {
                                _state.value = AuthState.Loading
                            }
                        }
                        is SessionStatus.RefreshFailure -> {
                            log.w { "Supabase session refresh failed (cause=${status.cause}); keeping current state until retry" }
                        }
                    }
                }
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                log.e(error) { "Supabase session status stream failed" }
                if (AuthStorage.loadAnonymousUserId() == null) {
                    _error.value = error.safeAuthErrorDescription() ?: getString(Res.string.auth_sign_in_failed)
                    _state.value = AuthState.Unauthenticated
                }
            }
        }
    }

    private suspend fun validateRemoteSession(userId: String): Boolean {
        if (userId.isBlank() || validatedRemoteUserId == userId) return true
        if (trustNextSessionWithoutValidation) {
            trustNextSessionWithoutValidation = false
            validatedRemoteUserId = userId
            return true
        }

        return try {
            SupabaseProvider.client.auth.retrieveUserForCurrentSession(false)
            validatedRemoteUserId = userId
            true
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (e: Throwable) {
            val invalid = if (e.isJwtExpiredError() || e.isInvalidSessionError()) {
                refreshRejected()
            } else {
                false
            }
            if (invalid) {
                log.w(e) { "Stored Supabase session no longer belongs to an active account; clearing local auth" }
                clearLocalSessionAfterRemoteInvalidation()
                false
            } else {
                log.w(e) { "Unable to validate stored Supabase session; keeping cached auth state" }
                true
            }
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    fun signInAnonymously() {
        _error.value = null
        val userId = Uuid.random().toString()
        AuthStorage.saveAnonymousUserId(userId)
        _state.value = AuthState.Authenticated(
            userId = userId,
            email = null,
            isAnonymous = true,
        )
    }

    private fun unconfiguredAuthMessage(): String =
        if (com.nuvio.app.core.build.AppFeaturePolicy.customServerConnectionsEnabled) {
            "Account service is not configured in this build (missing NUVIO_SUPABASE_URL / NUVIO_SUPABASE_ANON_KEY). Set them in local.properties or connect a custom server from the top-left menu (⋮)."
        } else {
            "Account service is not configured in this build (missing NUVIO_SUPABASE_URL / NUVIO_SUPABASE_ANON_KEY)."
        }

    suspend fun signUpWithEmail(email: String, password: String): Result<Unit> {
        _error.value = null
        if (!SupabaseProvider.isConfigured() &&
            !com.nuvio.app.core.network.OfficialBackendBootstrap.ensureConfigured()
        ) {
            val message = unconfiguredAuthMessage()
            _error.value = message
            return Result.failure(IllegalStateException(message))
        }
        trustNextSessionWithoutValidation = true
        return try {
            SupabaseProvider.client.auth.signUpWith(Email) {
                this.email = email
                this.password = password
            }
            if (SupabaseProvider.client.auth.currentSessionOrNull() == null) {
                trustNextSessionWithoutValidation = false
            }
            Result.success(Unit)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            trustNextSessionWithoutValidation = false
            throw cancellation
        } catch (e: Throwable) {
            trustNextSessionWithoutValidation = false
            log.e(e) { "Email sign-up failed" }
            _error.value = e.safeAuthErrorDescription()
                ?: getString(Res.string.auth_sign_up_failed)
            Result.failure(e)
        }
    }

    suspend fun signInWithEmail(email: String, password: String): Result<Unit> {
        _error.value = null
        if (!SupabaseProvider.isConfigured() &&
            !com.nuvio.app.core.network.OfficialBackendBootstrap.ensureConfigured()
        ) {
            val message = unconfiguredAuthMessage()
            _error.value = message
            return Result.failure(IllegalStateException(message))
        }
        trustNextSessionWithoutValidation = true
        return try {
            SupabaseProvider.client.auth.signInWith(Email) {
                this.email = email
                this.password = password
            }
            Result.success(Unit)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            trustNextSessionWithoutValidation = false
            throw cancellation
        } catch (e: Throwable) {
            trustNextSessionWithoutValidation = false
            log.e(e) { "Email sign-in failed" }
            _error.value = e.safeAuthErrorDescription()
                ?: getString(Res.string.auth_sign_in_failed)
            Result.failure(e)
        }
    }

    suspend fun signOut(): Result<Unit> {
        _error.value = null
        val accountUserId = (state.value as? AuthState.Authenticated)?.userId
        val anonymousRead = runCatching { AuthStorage.loadAnonymousUserId() }
        val wasAnonymous = anonymousRead.getOrNull() != null
        val anonymousClear = runCatching { AuthStorage.clearAnonymousUserId() }
        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        AuthStorage.saveFlag(KEY_SIGNED_OUT_NOTICE, false)
        validatedRemoteUserId = null
        val remoteSignOut = if (wasAnonymous || !SupabaseProvider.isConfigured()) {
            Result.success(Unit)
        } else {
            runCatching { SupabaseProvider.client.auth.signOut() }
        }

        val fallbackSessionClear = if (remoteSignOut.isFailure && SupabaseProvider.isConfigured()) {
            runCatching { SupabaseProvider.client.auth.clearSession() }
                .onFailure { error -> log.w(error) { "Failed to clear Supabase session after sign-out failure" } }
        } else {
            Result.success(Unit)
        }
        val localCleanup = runCatching { LocalAccountDataCleaner.wipe(accountUserId) }
        _state.value = AuthState.Unauthenticated

        val failure = anonymousRead.exceptionOrNull()
            ?: anonymousClear.exceptionOrNull()
            ?: remoteSignOut.exceptionOrNull()
            ?: fallbackSessionClear.exceptionOrNull()
            ?: localCleanup.exceptionOrNull()
        val cancellation = remoteSignOut.exceptionOrNull() as? CancellationException
            ?: fallbackSessionClear.exceptionOrNull() as? CancellationException
        if (cancellation != null) throw cancellation
        return if (failure == null) {
            Result.success(Unit)
        } else {
            log.e(failure) { "Sign-out did not complete cleanly; all local cleanup steps were attempted" }
            _error.value = failure.message ?: runCatching {
                getString(Res.string.auth_sign_out_failed)
            }.getOrDefault("Sign out failed")
            Result.failure(failure)
        }
    }

    suspend fun prepareForServerSwitch(): Result<Unit> {
        _error.value = null
        val anonymousClear = runCatching { AuthStorage.clearAnonymousUserId() }
        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        validatedRemoteUserId = null
        val sessionClear = if (SupabaseProvider.isConfigured()) {
            runCatching { SupabaseProvider.client.auth.clearSession() }
        } else {
            Result.success(Unit)
        }
        _state.value = AuthState.Unauthenticated
        val failure = anonymousClear.exceptionOrNull() ?: sessionClear.exceptionOrNull()
        val cancellation = sessionClear.exceptionOrNull() as? CancellationException
        if (cancellation != null) throw cancellation
        return if (failure == null) Result.success(Unit) else Result.failure(failure)
    }

    fun reinitialize() {
        sessionStatusJob?.cancel()
        sessionStatusJob = null
        initialized = false
        validatedRemoteUserId = null
        _state.value = AuthState.Loading
        initialize()
    }

    suspend fun signOutIfSessionInvalid(error: Throwable, source: String): Boolean {
        val invalid = if (error.isJwtExpiredError()) refreshRejected() else error.isDeletedAccountError()
        if (!invalid) return false

        log.w(error) { "$source failed because the current Supabase account/session is no longer valid; clearing local auth" }
        clearLocalSessionAfterRemoteInvalidation()
        return true
    }

    private suspend fun refreshRejected(): Boolean = refreshMutex.withLock {
        try {
            SupabaseProvider.client.auth.refreshCurrentSession()
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.w(e) { "Supabase session refresh failed" }
            e.isInvalidRefreshError()
        }
    }

    private suspend fun clearLocalSessionAfterRemoteInvalidation() {
        val accountUserId = (state.value as? AuthState.Authenticated)?.userId
        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        runCatching {
            SupabaseProvider.client.auth.clearSession()
        }.onFailure { e ->
            log.w(e) { "Failed to clear Supabase session after remote invalidation; continuing local reset" }
        }
        resetAfterLostSession(accountUserId)
    }

    private suspend fun resetAfterLostSession(
        accountUserId: String? = (state.value as? AuthState.Authenticated)?.userId,
    ) {
        val notice = runCatching { getString(Res.string.auth_notice_signed_out) }.getOrNull()
        AuthStorage.clearAnonymousUserId()
        validatedRemoteUserId = null
        val localCleanup = runCatching { LocalAccountDataCleaner.wipe(accountUserId) }
        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        AuthStorage.saveFlag(KEY_SIGNED_OUT_NOTICE, true)
        _error.value = notice
        _state.value = AuthState.Unauthenticated
        localCleanup.onFailure { error ->
            log.e(error) { "Local account cleanup failed after losing the session" }
        }
    }

    suspend fun deleteAccount(): Result<Unit> = try {
        _error.value = null
        if (!SupabaseProvider.isConfigured()) {
            val message = unconfiguredAuthMessage()
            _error.value = message
            return Result.failure(IllegalStateException(message))
        }
        val accountUserId = (state.value as? AuthState.Authenticated)?.userId
        SupabaseProvider.client.functions.invoke("delete-account")
        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        SupabaseProvider.client.auth.signOut()
        validatedRemoteUserId = null
        try {
            LocalAccountDataCleaner.wipe(accountUserId)
        } finally {
            _state.value = AuthState.Unauthenticated
        }
        Result.success(Unit)
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (e: Throwable) {
        log.e(e) { "Account deletion failed" }
        _error.value = e.safeAuthErrorDescription() ?: getString(Res.string.auth_account_deletion_failed)
        Result.failure(e)
    }

    fun clearError() {
        _error.value = null
    }

    private fun Throwable.safeAuthErrorDescription(): String? {
        findCause<AuthRestException>()
            ?.errorDescription
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }
        findCause<RestException>()
            ?.description
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }

        val chainText = generateSequence(this) { it.cause }
            .take(8)
            .mapNotNull { it.message?.trim()?.takeIf(String::isNotEmpty) }
            .joinToString(" | ")
            .lowercase()

        return when {
            "not configured" in chainText -> message?.trim()?.takeIf(String::isNotEmpty)
            "certificate" in chainText || "ssl" in chainText || "tls" in chainText || "trust anchor" in chainText ->
                "Secure connection (TLS/SSL) failed. Check device date/time, VPN, or server certificate."
            "unknownhost" in chainText || "unable to resolve host" in chainText || "no address" in chainText ->
                "Unable to reach the account server (DNS lookup failed). Check internet or DNS settings."
            "timeout" in chainText || "timed out" in chainText ->
                "Connection to account server timed out. Please try again."
            "connection refused" in chainText || "failed to connect" in chainText || "network is unreachable" in chainText ->
                "Could not connect to the account server. Check your network connection."
            else -> null
        }
    }
}
