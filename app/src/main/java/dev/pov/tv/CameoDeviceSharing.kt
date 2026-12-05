package dev.pov.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.DialogInterface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputFilter
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import dev.pov.tv.data.PlaybackIdentity

internal class CameoDeviceSharing(private val activity: Activity) {
    private val main = Handler(Looper.getMainLooper())
    private val app = activity.applicationContext
    private val kids = CameoKidsMode(app)

    fun show(
        theme: ThemeSpec,
        onChanged: () -> Unit = {},
        onOpenSources: (PlaybackIdentity) -> Unit,
    ) {
        val profile = CameoProfiles(app).active()
        if (!allowed(profile.id)) return
        val room = CameoWatchRoom.info(app)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "Create a library sync code" to { chooseSyncScope(theme, profile, null, onChanged) }
        actions += "Enter a library sync code" to { enter(theme, "Library sync", "Cameo sync code", true) {
            chooseSyncScope(theme, profile, it, onChanged)
        } }
        if (room == null) {
            actions += "Host Watch Together" to {
                if (CameoSharedCatalog.identity(InAppPlaybackSession.currentIdentity, progress = true) == null ||
                    InAppPlaybackSession.profileId != profile.id) {
                    notice("Open a movie or an exact episode first. Then create a private room.")
                } else enter(theme, "Host Watch Together", "Room name", false) { chooseRoomTransport(theme, profile.id, it) }
            }
            actions += "Join Watch Together" to { enter(theme, "Join Watch Together", "Private room code", true) {
                joinRoom(theme, profile.id, it, onOpenSources)
            } }
        } else {
            if (!room.host) actions += "Choose a local source for the room" to {
                if (allowed(profile.id)) onOpenSources(room.identity)
            }
            actions += (if (room.host) "End Watch Together" else "Leave Watch Together") to {
                CameoWatchRoom.leave()
                notice("Watch Together ended on this device.")
            }
        }
        actions += "Watch Together relay settings" to { relaySettings(theme, profile.id) }
        val detail = if (room == null) {
            "Profile: " + profile.name + " · Use the same private Wi-Fi or Ethernet network."
        } else {
            room.name + " · " + room.identity.title + "\n" +
                if (room.host) "Hosting a private room." else "Following the host when this exact title and a comparable runtime are open."
        }
        CameoPanels.builder(activity, theme).setTitle("Device sharing").setMessage(detail)
            .setItems(actions.map { it.first }.toTypedArray()) { _, index ->
                if (allowed(profile.id)) actions[index].second()
            }.setNegativeButton("Done", null).show()
    }

    private fun chooseSyncScope(theme: ThemeSpec, profile: CameoProfile, code: String?, onChanged: () -> Unit) {
        if (!allowed(profile.id)) return
        val labels = arrayOf("Sync this profile", "Include shared household playlists")
        CameoPanels.builder(activity, theme).setTitle("What to sync")
            .setMessage("Progress and watchlist belong to this profile. Household playlists are shared across profiles and are included only when both devices choose to include them.")
            .setItems(labels) { _, index -> sync(theme, profile, code, index == 1, onChanged) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun sync(theme: ThemeSpec, profile: CameoProfile, code: String?, allowPlaylists: Boolean, onChanged: () -> Unit) {
        if (!allowed(profile.id)) return
        val attempt = CameoLanAttempt(app, CameoLanLink.Purpose.LIBRARY)
        val status = progress(theme, "Library sync", "Connecting the selected viewing profiles…", attempt::close)
        val failure: (String) -> Unit = { error ->
            if (status.isShowing) status.dismiss()
            if (allowed(profile.id)) notice(error, longer = true)
        }
        val work: (CameoLanLink.Channel) -> Unit = { peer ->
            if (attempt.isClosed()) throw InterruptedException()
            peer.setReadTimeout(15_000)
            peer.send(byteArrayOf((if (allowPlaylists) 1 else 0).toByte()))
            val otherScope = peer.read()
            require(otherScope.contentEquals(byteArrayOf(0)) || otherScope.contentEquals(byteArrayOf(1))) {
                "The other device returned an unsupported sync scope."
            }
            val includePlaylists = allowPlaylists && otherScope[0] == 1.toByte()
            val store = CameoLibrarySync(app, profile.id, includePlaylists)
            val local = store.snapshot()
            val accepted = byteArrayOf(6)
            if (code == null) {
                peer.send(local)
                val remote = peer.read()
                if (attempt.isClosed()) throw InterruptedException()
                store.apply(remote)
                peer.send(accepted)
                check(peer.read().contentEquals(accepted)) { "The other device did not confirm its copy." }
            } else {
                val remote = peer.read()
                peer.send(local)
                check(peer.read().contentEquals(accepted)) { "The other device could not apply this library." }
                if (attempt.isClosed()) throw InterruptedException()
                store.apply(remote)
                peer.send(accepted)
            }
            main.post {
                if (!attempt.isClosed() && allowed(profile.id)) {
                    status.dismiss()
                    onChanged()
                    notice(if (includePlaylists) "Progress, watchlist and eligible household playlists synced." else "Profile progress and watchlist synced.")
                }
            }
        }
        if (code == null) attempt.host(
            onInvite = { invite ->
                val detail = "On the other device, choose Enter a library sync code for the intended profile.\n\n"
                revealCode(status, detail, invite)
            },
            connected = work, failed = failure,
        ) else attempt.join(code, work, failure)
    }

    private fun chooseRoomTransport(theme: ThemeSpec, profile: String, name: String) {
        if (!allowed(profile)) return
        val relay = runCatching { CameoWatchRelay.configuration(app, profile) }.getOrNull()
        if (relay == null) {
            hostRoom(theme, profile, name)
            return
        }
        CameoPanels.builder(activity, theme).setTitle("Host Watch Together")
            .setItems(arrayOf("Same local network", "Different homes · HTTPS relay")) { _, selected ->
                if (allowed(profile)) hostRoom(theme, profile, name, relay.takeIf { selected == 1 })
            }.setNegativeButton("Cancel", null).show()
    }

    private fun relaySettings(theme: ThemeSpec, profile: String) {
        if (!allowed(profile)) return
        val configured = runCatching { CameoWatchRelay.configuration(app, profile) }.getOrNull()
        val labels = if (configured == null) arrayOf("Set up a relay") else arrayOf("Change relay", "Remove relay")
        CameoPanels.builder(activity, theme).setTitle("Watch Together relay")
            .setMessage(configured?.endpoint ?: "Use a compatible relay that you host or trust. LAN rooms remain available.")
            .setItems(labels) { _, selected ->
                if (!allowed(profile)) return@setItems
                if (selected == 0) configureRelay(theme, profile)
                else {
                    if (runCatching { CameoWatchRelay.save(app, profile, null) }.isSuccess)
                        notice("Relay settings removed. Local Watch Together is available.")
                    else notice("The relay settings could not be removed.")
                }
            }.setNegativeButton("Done", null).show()
    }

    private fun configureRelay(theme: ThemeSpec, profile: String) {
        enter(theme, "Relay address", "HTTPS address", false, maxLength = 512) endpointEntry@{ address ->
            val endpoint = runCatching { CameoWatchRelay.origin(address) }.getOrElse {
                notice("Enter the relay’s HTTPS address without a path or login information.")
                return@endpointEntry
            }
            enter(theme, "Relay creation token", "Token from your relay operator", true, maxLength = 256) tokenEntry@{ token ->
                val configuration = runCatching { CameoWatchRelay.Configuration.create(endpoint, token) }.getOrElse {
                    notice("Enter a valid relay creation token.")
                    return@tokenEntry
                }
                val status = progress(theme, "Watch Together relay", "Checking the HTTPS endpoint…") {}
                Thread({
                    val ready = runCatching { CameoWatchRelay.verify(configuration.endpoint) }.isSuccess
                    main.post {
                        if (!allowed(profile) || !status.isShowing) return@post
                        status.dismiss()
                        if (!ready) {
                            notice("The relay did not respond over trusted HTTPS. Check its address and certificate.", longer = true)
                            return@post
                        }
                        if (runCatching { CameoWatchRelay.save(app, profile, configuration) }.isSuccess)
                            notice("HTTPS relay saved.")
                        else notice("The relay settings could not be saved.")
                    }
                }, "Cameo relay verification").apply { isDaemon = true; start() }
            }
        }
    }

    private fun hostRoom(theme: ThemeSpec, profile: String, name: String, relay: CameoWatchRelay.Configuration? = null) {
        if (!allowed(profile)) return
        val status = progress(theme, "Watch Together", "Opening a private room…", CameoWatchRoom::cancelPending)
        val hosted = CameoWatchRoom.host(app, name, profile, onInvite = { invite ->
            val detail = if (relay == null) "Invite one other Cameo device on this network." else "Share this private invite with one guest. They can join from another home."
            revealCode(status, detail + "\n\n", invite)
        }, onReady = {
            status.dismiss()
            if (allowed(profile)) notice("Your guest joined. Play or pause to lead the room.")
        }, onFailure = { error ->
            status.dismiss()
            if (allowed(profile)) notice(error, longer = true)
        }, relay = relay)
        if (!hosted) {
            status.dismiss()
            notice("Use a room name up to 40 characters and open a movie or exact episode first.")
        }
    }

    private fun joinRoom(theme: ThemeSpec, profile: String, code: String, open: (PlaybackIdentity) -> Unit) {
        if (!allowed(profile)) return
        if (CameoWatchRelay.isInvite(code)) {
            val endpoint = runCatching { CameoWatchRelay.parse(code).endpoint }.getOrElse {
                notice("Enter a valid Watch Together relay invite.")
                return
            }
            CameoPanels.builder(activity, theme).setTitle("Join through this relay?")
                .setMessage(endpoint + "\nThe relay carries encrypted room messages. Confirm that you trust this address.")
                .setPositiveButton("Join room") { _, _ -> connectRoom(theme, profile, code, open) }
                .setNegativeButton("Cancel", null).show()
        } else connectRoom(theme, profile, code, open)
    }

    private fun connectRoom(theme: ThemeSpec, profile: String, code: String, open: (PlaybackIdentity) -> Unit) {
        if (!allowed(profile)) return
        val status = progress(theme, "Watch Together", "Connecting to the room…", CameoWatchRoom::cancelPending)
        CameoWatchRoom.join(app, code, profile, onReady = {
            status.dismiss()
            val room = CameoWatchRoom.info(app)
            if (allowed(profile) && room != null) {
                CameoPanels.builder(activity, theme).setTitle(room.name)
                    .setMessage(room.identity.title + "\nChoose your own source. Use the same version length and normal playback speed.")
                    .setPositiveButton("Choose sources") { _, _ -> if (allowed(profile)) open(room.identity) }
                    .setNegativeButton("Stay here", null).show()
            }
        }, onFailure = { error ->
            status.dismiss()
            if (allowed(profile)) notice(error, longer = true)
        })
    }

    private fun progress(theme: ThemeSpec, title: String, detail: String, dismiss: () -> Unit): AlertDialog {
        val panel = CameoPanels.builder(activity, theme).setTitle(title).setMessage(detail)
            .setNeutralButton("Copy code", null).setNegativeButton("Cancel", null)
            .setOnDismissListener { dismiss() }.create()
        panel.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        panel.show()
        panel.getButton(DialogInterface.BUTTON_NEUTRAL)?.visibility = android.view.View.GONE
        return panel
    }

    private fun revealCode(panel: AlertDialog, detail: String, code: String) {
        if (!panel.isShowing || activity.isFinishing || activity.isDestroyed) return
        panel.setMessage(detail + code + "\n\nThis code expires in two minutes.")
        panel.getButton(DialogInterface.BUTTON_NEUTRAL)?.apply {
            visibility = android.view.View.VISIBLE
            setOnClickListener {
                val secret = ClipData.newPlainText("Cameo invite", code)
                if (Build.VERSION.SDK_INT >= 33) secret.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(secret)
            }
        }
    }

    private fun enter(
        theme: ThemeSpec, title: String, hint: String, secure: Boolean,
        maxLength: Int = if (secure) 1_500 else 40, submit: (String) -> Unit,
    ) {
        val input = EditText(activity).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(maxLength))
            setSingleLine()
            if (Build.VERSION.SDK_INT >= 26 && secure) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val dialog = CameoPanels.builder(activity, theme).setTitle(title).setView(input)
            .setPositiveButton("Continue", null).setNegativeButton("Cancel", null).create()
        if (secure) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().trim()
            if (value.isEmpty()) { input.error = "Enter a value"; return@setOnClickListener }
            dialog.dismiss()
            submit(value)
        }
    }

    private fun allowed(profile: String): Boolean = !activity.isFinishing && !activity.isDestroyed &&
        CameoProfiles.activeId(app) == profile && !kids.isChild(profile)

    private fun notice(value: String, longer: Boolean = false) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (CameoDevice.isTelevision(activity)) CameoTvNotices.show(activity, value, longer)
        else Toast.makeText(activity, value, if (longer) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }
}
