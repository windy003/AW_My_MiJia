package com.mymijia.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.mymijia.R
import com.mymijia.data.ControlCache
import com.mymijia.data.ControlSnapshot
import com.mymijia.data.HomeRef
import com.mymijia.data.MiHomeRepository
import com.mymijia.data.SessionStore
import com.mymijia.data.causes
import com.mymijia.data.isAuthFailure
import com.mymijia.data.isNetworkFailure
import com.mymijia.data.needsVerification
import com.mymijia.databinding.ActivityMainBinding
import com.mymijia.databinding.ViewControlsBinding
import com.mymijia.databinding.ViewLoginBinding
import com.mymijia.model.ManualControl
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import miwu.miot.exception.MiotBusinessException
import miwu.miot.model.MiotUser

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val sessionStore by lazy { SessionStore(this) }
    private val controlCache by lazy { ControlCache(this) }
    private val repository by lazy { MiHomeRepository() }

    private var currentUser: MiotUser? = null
    private var controlsView: ViewControlsBinding? = null
    private var adapter: ControlAdapter? = null
    private var controls: List<ManualControl> = emptyList()
    private val runningKeys = mutableSetOf<String>()
    private var loading = false
    private var qrJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val savedUser = sessionStore.read()
        if (savedUser == null) {
            showLogin()
        } else {
            currentUser = savedUser
            // Show the last known list right away; refresh it in the background.
            val cached = controlCache.read(savedUser.userId)
            val hasCachedControls = cached?.controls?.isNotEmpty() == true
            showControls(loading = !hasCachedControls)
            if (cached != null && hasCachedControls) {
                controls = cached.controls
                adapter?.submit(controls)
            }
            loadControls(cachedHomes = cached?.homes, showSpinner = !hasCachedControls)
        }
    }

    override fun onDestroy() {
        qrJob?.cancel()
        repository.close()
        super.onDestroy()
    }

    // ----- QR login -----

    private fun showLogin() {
        qrJob?.cancel()
        loading = false
        adapter = null
        controlsView = null
        binding.container.removeAllViews()

        val view = ViewLoginBinding.inflate(layoutInflater, binding.container, false)
        binding.container.addView(view.root)

        // Keep the QR inside the circular screen: ~70% of the shorter side.
        val side = (minOf(
            resources.displayMetrics.widthPixels,
            resources.displayMetrics.heightPixels
        ) * 0.7f).toInt()
        view.qrFrame.layoutParams = view.qrFrame.layoutParams.apply {
            width = side
            height = side
        }

        view.retry.setOnClickListener { startQrLogin(view) }
        startQrLogin(view)
    }

    private fun startQrLogin(view: ViewLoginBinding) {
        qrJob?.cancel()
        view.error.visibility = View.GONE
        view.retry.visibility = View.GONE
        view.qrProgress.visibility = View.VISIBLE
        view.qrcode.setImageDrawable(null)
        view.hint.setText(R.string.login_generating)

        qrJob = lifecycleScope.launch {
            while (isActive) {
                val qr = repository.generateLoginQrCode().getOrElse { error ->
                    showQrError(view, qrErrorText(error))
                    return@launch
                }
                if (isFinishing || isDestroyed) return@launch

                val bitmap = QrCodeBitmap.create(qr.content)
                if (bitmap == null) {
                    showQrError(view, getString(R.string.login_qr_failed))
                    return@launch
                }
                view.qrcode.setImageBitmap(bitmap)
                view.qrProgress.visibility = View.GONE
                view.hint.setText(R.string.login_waiting)

                val result = repository.loginByQrCode(qr.loginUrl)
                if (isFinishing || isDestroyed) return@launch

                result.onSuccess { user ->
                    sessionStore.write(user)
                    currentUser = user
                    showControls()
                    loadControls()
                    return@launch
                }

                val error = result.exceptionOrNull()
                if (error is SocketTimeoutException || error is TimeoutException) {
                    // The QR code expired; request a new one.
                    view.qrProgress.visibility = View.VISIBLE
                    view.qrcode.setImageDrawable(null)
                    view.hint.setText(R.string.login_generating)
                    continue
                }
                showQrError(view, qrErrorText(error))
                return@launch
            }
        }
    }

    private fun showQrError(view: ViewLoginBinding, message: String) {
        view.qrProgress.visibility = View.GONE
        view.hint.setText(R.string.login_scan_hint)
        view.error.text = message
        view.error.visibility = View.VISIBLE
        view.retry.visibility = View.VISIBLE
    }

    private fun qrErrorText(error: Throwable?): String = when {
        error == null -> getString(R.string.error_unknown)
        error.needsVerification() -> getString(R.string.error_need_verification)
        error.isAuthFailure() -> getString(R.string.error_login_expired)
        error.isNetworkFailure() -> getString(R.string.error_network)
        else -> businessText(error) ?: getString(R.string.login_qr_failed)
    }

    // ----- Manual controls -----

    private fun showControls(loading: Boolean = true) {
        binding.container.removeAllViews()

        val view = ViewControlsBinding.inflate(layoutInflater, binding.container, false)
        binding.container.addView(view.root)
        controlsView = view

        val listAdapter = ControlAdapter(::runControl)
        adapter = listAdapter
        view.recycler.layoutManager = LinearLayoutManager(this)
        view.recycler.adapter = listAdapter
        view.retry.setOnClickListener { loadControls() }
        // Hidden entry points: long-press the title to refresh or sign out.
        view.title.setOnLongClickListener {
            showOptions()
            true
        }

        if (loading) setLoading(view, true) else view.statusBox.visibility = View.GONE
    }

    private fun loadControls(
        cachedHomes: List<HomeRef>? = null,
        showSpinner: Boolean = true,
    ) {
        val user = currentUser ?: run {
            showLogin()
            return
        }
        if (loading) return
        val view = controlsView ?: return

        loading = true
        if (showSpinner) setLoading(view, true)

        lifecycleScope.launch {
            val result = repository.loadManualControls(user, cachedHomes)
            loading = false
            if (isFinishing || isDestroyed) return@launch
            val currentView = controlsView ?: return@launch

            result.onSuccess { loaded ->
                currentUser = loaded.user
                sessionStore.write(loaded.user)
                controlCache.write(
                    ControlSnapshot(
                        userId = loaded.user.userId,
                        savedAt = System.currentTimeMillis(),
                        homes = loaded.homes,
                        controls = loaded.controls,
                    )
                )
                controls = loaded.controls
                adapter?.submit(controls)
                if (controls.isEmpty()) {
                    showStatus(currentView, getString(R.string.no_controls), showRetry = true)
                } else {
                    currentView.statusBox.visibility = View.GONE
                }
            }.onFailure { error ->
                if (error.isAuthFailure()) {
                    sessionStore.clear()
                    controlCache.clear()
                    currentUser = null
                    controls = emptyList()
                    showLogin()
                    Toast.makeText(this@MainActivity, R.string.error_login_expired, Toast.LENGTH_SHORT)
                        .show()
                } else if (controls.isEmpty()) {
                    controls = emptyList()
                    adapter?.submit(emptyList())
                    showStatus(currentView, loadErrorText(error), showRetry = true)
                }
                // Otherwise keep showing the cached list; the refresh just failed.
            }
        }
    }

    private fun runControl(control: ManualControl) {
        val user = currentUser ?: return
        if (!runningKeys.add(control.key)) return

        lifecycleScope.launch {
            val result = repository.runControl(user, control)
            runningKeys.remove(control.key)
            if (isFinishing || isDestroyed) return@launch
            result.onSuccess { refreshed ->
                currentUser = refreshed
                sessionStore.write(refreshed)
                Toast.makeText(
                    this@MainActivity,
                    control.name.ifBlank { getString(R.string.control_executed) },
                    Toast.LENGTH_SHORT
                ).show()
            }.onFailure { error ->
                if (error.isAuthFailure()) {
                    sessionStore.clear()
                    controlCache.clear()
                    currentUser = null
                    controls = emptyList()
                    showLogin()
                    Toast.makeText(this@MainActivity, R.string.error_login_expired, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    Toast.makeText(this@MainActivity, loadErrorText(error), Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }
    }

    private fun setLoading(view: ViewControlsBinding, isLoading: Boolean) {
        view.statusBox.visibility = View.VISIBLE
        view.progress.visibility = if (isLoading) View.VISIBLE else View.GONE
        view.retry.visibility = View.GONE
        if (isLoading) {
            view.status.setText(R.string.loading)
        }
    }

    private fun showStatus(view: ViewControlsBinding, message: String, showRetry: Boolean) {
        view.statusBox.visibility = View.VISIBLE
        view.progress.visibility = View.GONE
        view.status.text = message
        view.retry.visibility = if (showRetry) View.VISIBLE else View.GONE
    }

    private fun showOptions() {
        if (controlsView == null) return
        AlertDialog.Builder(this)
            .setItems(
                arrayOf(
                    getString(R.string.action_refresh),
                    getString(R.string.action_logout)
                )
            ) { _, which ->
                when (which) {
                    0 -> loadControls()
                    1 -> confirmLogout()
                }
            }
            .show()
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setMessage(R.string.logout_confirm)
            .setPositiveButton(R.string.action_logout) { _, _ ->
                repository.close()
                sessionStore.clear()
                controlCache.clear()
                currentUser = null
                controls = emptyList()
                showLogin()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ----- Helpers -----

    private fun loadErrorText(error: Throwable?): String = when {
        error == null -> getString(R.string.error_unknown)
        error.needsVerification() -> getString(R.string.error_need_verification)
        error.isAuthFailure() -> getString(R.string.error_login_expired)
        error.isNetworkFailure() -> getString(R.string.error_network)
        else -> businessText(error) ?: getString(R.string.error_unknown)
    }

    private fun businessText(error: Throwable): String? =
        error.causes().firstNotNullOfOrNull { cause ->
            (cause as? MiotBusinessException)?.let { getString(R.string.error_business, it.code) }
        }
}
