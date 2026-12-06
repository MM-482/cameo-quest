package dev.pov.tv

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import dev.pov.tv.data.ApiException
import dev.pov.tv.data.DeviceAuth
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executor

/** Owns the whole linking interaction, independent of the page's scrolling/loading state. */
internal class DeviceAuthorizationDialog(
    private val activity: Activity,
    private val service: String,
    private val executor: Executor,
    private val start: () -> DeviceAuth,
    private val poll: (DeviceAuth) -> Boolean,
    private val onConnected: () -> Unit,
    private val onCancel: (DeviceAuth?) -> Unit = {},
    private val configure: (() -> Unit)? = null
) {
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: Dialog? = null
    private val television = CameoDevice.isTelevision(activity)
    private var retryButton: View? = null
    private var configureButton: View? = null
    private var cancelButton: View? = null
    private var qr: ImageView? = null
    @Volatile private var active = false
    @Volatile private var attempt = 0
    private var auth: DeviceAuth? = null
    private var deadline = 0L
    private var pollTask: Runnable? = null
    private var tickTask: Runnable? = null
    private lateinit var message: TextView
    private lateinit var address: TextView
    private lateinit var code: TextView
    private lateinit var status: TextView
    private lateinit var spinner: ProgressBar

    val isShowing: Boolean get() = dialog?.isShowing == true

    fun show() {
        if (isShowing || activity.isFinishing || activity.isDestroyed) return
        if (television) showTelevision() else showDialog()
        active = true
        begin()
    }

    private fun showDialog() {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(25), dp(18), dp(25), dp(18))
        }
        message = label(17)
        address = label(21).apply { setTextColor(Color.rgb(101, 226, 237)) }
        code = label(38).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); letterSpacing = 0.12f }
        status = label(15).apply { setTextColor(Color.LTGRAY) }
        spinner = ProgressBar(activity).apply {
            if (CameoDevice.isTelevision(activity)) useCameoTvProgress(0xFFF5F5F7.toInt())
        }
        content.addView(message)
        content.addView(address, params(12))
        content.addView(code, params(14))
        content.addView(status, params(14))
        content.addView(spinner, LinearLayout.LayoutParams(dp(34), dp(34)).apply { topMargin = dp(14) })
        val scroll = ScrollView(activity).apply { addView(content); isFillViewport = true }
        val builder = CameoPanels.builder(activity).setTitle("Connect $service").setView(scroll)
            .setPositiveButton("Retry", null).setNegativeButton("Cancel", null)
        if (configure != null) builder.setNeutralButton("Set Client ID", null)
        dialog = builder.create().also { window ->
            window.setCanceledOnTouchOutside(false)
            window.setOnDismissListener {
                if (active) cancelAttempt()
                active = false
            }
            CameoSpatial.pointerFocus(window)
            window.show()
            retryButton = window.getButton(DialogInterface.BUTTON_POSITIVE).apply { setOnClickListener { begin() } }
            cancelButton = window.getButton(DialogInterface.BUTTON_NEGATIVE).apply { setOnClickListener { dismiss() } }
            if (configure != null) configureButton = window.getButton(DialogInterface.BUTTON_NEUTRAL).apply {
                setOnClickListener { dismiss(); configure.invoke() }
            }
        }
    }

    /**
     * The TV sign-in page follows tvOS: one full screen, a QR code for the phone on the left, the address and a large
     * code for any other device on the right, and nothing to type with the remote.
     */
    private fun showTelevision() {
        val white = 0xFFF5F5F7.toInt()
        val secondary = 0x99F5F5F7.toInt()
        val root = FrameLayout(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF1D1D22.toInt(), 0xFF101012.toInt()))
        }
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        column.addView(tvLabel("Sign in to $service", 32, white, 700).apply { gravity = Gravity.CENTER })
        message = tvLabel("", 15, secondary, 400).apply { gravity = Gravity.CENTER }
        column.addView(message, LinearLayout.LayoutParams(dp(640), -2).apply { topMargin = dp(10) })

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val phone = tvCard().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(tvLabel("Use your phone", 17, white, 600).apply { gravity = Gravity.CENTER })
            val frame = FrameLayout(activity).apply {
                background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.WHITE) }
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            qr = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            frame.addView(qr, FrameLayout.LayoutParams(dp(QR_DP), dp(QR_DP)))
            addView(frame, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
            addView(tvLabel("Point your camera at the code", 13, secondary, 400).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        row.addView(phone, LinearLayout.LayoutParams(dp(290), dp(296)))
        row.addView(tvLabel("or", 14, 0x73F5F5F7, 500), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(26); rightMargin = dp(26) })
        val other = tvCard().apply {
            addView(tvLabel("Use another device", 17, white, 600))
            addView(tvLabel("Go to", 14, secondary, 400), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
            address = tvLabel("", 22, 0xFF64D2FF.toInt(), 600).apply { maxLines = 2 }
            addView(address, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            addView(tvLabel("and enter this code", 14, secondary, 400), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
            code = tvLabel("", 44, white, 700).apply { letterSpacing = 0.16f; maxLines = 1 }
            addView(code, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            val waiting = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            spinner = ProgressBar(activity).apply { useCameoTvProgress(white) }
            waiting.addView(spinner, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(10) })
            status = tvLabel("", 14, secondary, 400)
            waiting.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
            addView(waiting, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        }
        row.addView(other, LinearLayout.LayoutParams(dp(380), dp(296)))
        column.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(26) })

        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            // Room for the focused button's slight lift, so its round ends are never cut.
            setPadding(dp(8), dp(6), dp(8), dp(6)); clipChildren = false; clipToPadding = false
        }
        retryButton = tvButton("Get a new code") { begin() }.also { buttons.addView(it, buttonParams()) }
        if (configure != null) configureButton = tvButton("Set Client ID") { dismiss(); configure.invoke() }.also { buttons.addView(it, buttonParams()) }
        cancelButton = tvButton("Cancel") { dismiss() }.also { buttons.addView(it, buttonParams()) }
        column.addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
        root.addView(column, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen).also { window ->
            window.setContentView(root)
            window.window?.setBackgroundDrawable(ColorDrawable(0xFF101012.toInt()))
            window.setCancelable(true)
            window.setOnDismissListener {
                if (active) cancelAttempt()
                active = false
            }
            CameoSpatial.pointerFocus(window)
            window.show()
        }
        cancelButton?.requestFocus()
    }

    private fun tvCard() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(26), dp(24), dp(26), dp(24))
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat(); setColor(0x14FFFFFF); setStroke(dp(1).coerceAtLeast(1), 0x24FFFFFF)
        }
    }

    private fun tvLabel(value: String, size: Int, color: Int, weight: Int) = TextView(activity).apply {
        text = value; textSize = size.toFloat(); setTextColor(color); typeface = interFont(weight)
        includeFontPadding = false
    }

    private fun tvButton(label: String, action: () -> Unit) = TextView(activity).apply {
        text = label; textSize = 17f; gravity = Gravity.CENTER; typeface = interFont(600)
        isFocusable = true; isClickable = true
        setPadding(dp(30), 0, dp(30), 0)
        setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(0xFF1C1C1E.toInt(), 0xFFF5F5F7.toInt())))
        val radius = dp(26).toFloat()
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFE6E6EB.toInt())).apply { cornerRadius = radius })
            addState(intArrayOf(), GradientDrawable().apply {
                cornerRadius = radius; setColor(0x24FFFFFF); setStroke(dp(1).coerceAtLeast(1), 0x38FFFFFF)
            })
        }
        setOnFocusChangeListener { view, focused ->
            view.animate().scaleX(if (focused) 1.06f else 1f).scaleY(if (focused) 1.06f else 1f).setDuration(140L).start()
        }
        setOnClickListener { action() }
    }

    private fun buttonParams() = LinearLayout.LayoutParams(-2, dp(52)).apply { leftMargin = dp(10); rightMargin = dp(10) }

    private fun interFont(weight: Int): Typeface = synchronized(FONTS) {
        FONTS.getOrPut(weight) {
            runCatching {
                Typeface.Builder(activity.assets, "fonts/Inter-Variable.ttf").setFontVariationSettings("'wght' $weight").setWeight(weight).build()
            }.getOrElse { Typeface.create(Typeface.DEFAULT, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL) }
        }
    }

    fun dismiss() {
        if (active) cancelAttempt()
        active = false
        dialog?.dismiss()
    }

    private fun begin() {
        if (!active) return
        cancelAttempt()
        val request = ++attempt
        message.text = if (television) "Getting a sign-in code from $service…" else "Requesting a $service activation code…"
        message.setTextColor(if (television) 0x99F5F5F7.toInt() else Color.WHITE)
        address.text = ""; code.text = ""
        if (television) { address.text = " "; code.text = PLACEHOLDER; qr?.setImageDrawable(null) }
        else { address.visibility = View.GONE; code.visibility = View.GONE }
        status.text = if (television) "One moment" else "Keep this window open. This can take a few seconds."
        spinner.visibility = View.VISIBLE
        retryButton?.visibility = View.GONE
        configureButton?.visibility = View.GONE
        if (television) cancelButton?.requestFocus()
        submit(request, start) { value ->
            val uri = try { URI(value.verificationUrl) } catch (_: Exception) { null }
            if (value.deviceCode.isBlank() || value.userCode.isBlank() || value.expiresSeconds !in 1..86400 ||
                value.intervalSeconds !in 1..300 || uri?.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
                fail(ApiException(0, "$service did not return a usable activation code. Retry to request a new code."))
                return@submit
            }
            auth = value
            deadline = SystemClock.elapsedRealtime() + value.expiresSeconds * 1000L
            if (television) {
                message.text = "Approve Cameo on your $service account. There is no key or password to type."
                // The QR code carries the full address; the screen shows just the part a person would type.
                address.text = value.verificationUrl.removePrefix("https://").substringBefore('?').removeSuffix("/")
                code.text = value.userCode
                qr?.setImageBitmap(CameoQrCode.bitmap(value.verificationUrl, dp(QR_DP)))
            } else {
                spinner.visibility = View.GONE
                message.text = "On your phone or computer, visit this address and enter the code:"
                address.text = value.verificationUrl; address.visibility = View.VISIBLE
                code.text = value.userCode; code.visibility = View.VISIBLE
            }
            tick(request)
            schedulePoll(request, value.intervalSeconds * 1000L)
        }
    }

    private fun tick(request: Int) {
        if (!current(request)) return
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) { fail(ApiException(410, "This $service activation code expired. Choose Retry to request a new code.")); return }
        val seconds = (remaining + 999) / 1000
        status.text = "Waiting for approval · ${String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)}${if (television) "" else " remaining"}"
        tickTask = Runnable { tick(request) }.also { handler.postDelayed(it, 1000) }
    }

    private fun schedulePoll(request: Int, delay: Long) {
        if (!current(request)) return
        pollTask = Runnable {
            if (!current(request)) return@Runnable
            if (SystemClock.elapsedRealtime() >= deadline) {
                fail(ApiException(410, "This $service activation code expired. Choose Retry to request a new code.")); return@Runnable
            }
            val value = auth ?: return@Runnable
            submit(request, { poll(value) }, onFailure = { error ->
                if (error is ApiException && error.code == 429) {
                    status.text = "$service asked us to wait. Your code is still valid."
                    schedulePoll(request, maxOf((value.intervalSeconds + 5) * 1000L, error.retryAfterSeconds * 1000L))
                } else fail(error)
            }) { connected ->
                if (connected) {
                    stopTimers()
                    status.text = "$service connected."
                    // Closing a successful dialog must not cancel a completed authorization.
                    active = false
                    auth = null
                    dialog?.dismiss()
                    onConnected()
                } else schedulePoll(request, value.intervalSeconds * 1000L)
            }
        }.also { handler.postDelayed(it, delay) }
    }

    private fun fail(error: Exception) {
        if (!active) return
        cancelAttempt()
        spinner.visibility = View.GONE
        if (television) { code.text = PLACEHOLDER; qr?.setImageDrawable(null) }
        else { address.visibility = View.GONE; code.visibility = View.GONE }
        message.text = "$service could not connect"
        message.setTextColor(Color.rgb(255, 185, 170))
        // Only our API's sanitized errors are shown; arbitrary exception messages can contain data.
        status.text = when (error) {
            is ApiException -> error.message?.takeIf { it.isNotBlank() } ?: "No activation code was received. Check your connection, then choose Retry."
            is IllegalStateException -> "Saved account settings could not be read or saved. Open account settings and try again."
            else -> "An activation code could not be requested. Check your connection and choose Retry."
        }
        retryButton?.visibility = View.VISIBLE
        configureButton?.visibility = if (configure != null) View.VISIBLE else View.GONE
        retryButton?.requestFocus()
    }

    private fun <T> submit(request: Int, work: () -> T, onFailure: (Exception) -> Unit = ::fail, done: (T) -> Unit) {
        try {
            executor.execute {
                if (!current(request)) return@execute
                try {
                    val result = work()
                    handler.post { if (current(request)) done(result) }
                } catch (error: Exception) {
                    handler.post { if (current(request)) onFailure(error) }
                }
            }
        } catch (error: RuntimeException) { if (current(request)) onFailure(error) }
    }

    private fun cancelAttempt() {
        attempt++
        stopTimers()
        val previous = auth
        auth = null
        // Service cancellation uses a short state lock, never a network wait.
        onCancel(previous)
    }

    private fun stopTimers() {
        pollTask?.let(handler::removeCallbacks); pollTask = null
        tickTask?.let(handler::removeCallbacks); tickTask = null
    }
    private fun current(request: Int) = active && request == attempt && !activity.isFinishing && !activity.isDestroyed
    private fun label(size: Int) = TextView(activity).apply { textSize = size.toFloat(); setTextColor(Color.WHITE) }
    private fun params(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        const val QR_DP = 160
        const val PLACEHOLDER = "· · · · · ·"
        val FONTS = mutableMapOf<Int, Typeface>()
    }
}
