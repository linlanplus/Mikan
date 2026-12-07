package com.onebitmonochrome.blacksbbox.view.setting

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.onebitmonochrome.blacksbbox.R
import com.onebitmonochrome.blacksbbox.data.CloneStore
import com.onebitmonochrome.blacksbbox.util.toast
import com.onebitmonochrome.blacksbbox.view.gallery.BlackBoxGalleryActivity
import com.onebitmonochrome.blacksbbox.view.gallery.BlackBoxGalleryUserPicker
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.media.CloneMediaAccess
import top.niunaijun.blackbox.media.SystemGallery

class AlbumSettingsFragment : PreferenceFragmentCompat() {
    private var pendingAll: CloneStore.Clone? = null

    private val galleryPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val clone = pendingAll ?: return@registerForActivityResult
        pendingAll = null
        if (SystemGallery.hasPermission(requireContext())) {
            CloneMediaAccess.set(clone.userId, clone.packageName, CloneMediaAccess.ALL)
            showClones()
        } else toast(R.string.system_gallery_denied)
    }

    private data class Row(val clone: CloneStore.Clone, val name: String)

    private fun rows(): List<Row> = CloneStore.groups().flatMap { group ->
        CloneStore.groupClones(group.id).filterNot { CloneStore.isHelper(it.packageName) }.map { clone ->
            val app = clone.label ?: runCatching {
                val info = BlackBoxCore.getBPackageManager().getApplicationInfo(clone.packageName, 0, clone.userId)
                BlackBoxCore.getPackageManager().getApplicationLabel(info).toString()
            }.getOrDefault(clone.packageName)
            Row(clone, getString(R.string.clone_media_row, app, group.name))
        }
    }

    private fun stateName(state: Int) = getString(when (state) {
        CloneMediaAccess.ALL -> R.string.clone_media_all
        CloneMediaAccess.SELECTED -> R.string.clone_media_selected
        else -> R.string.clone_media_ask
    })

    private fun showClones() {
        val rows = rows()
        if (rows.isEmpty()) {
            toast(R.string.clone_media_empty)
            return
        }
        val items = rows.map { "${it.name}\n${stateName(CloneMediaAccess.state(it.clone.userId, it.clone.packageName))}" }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.clone_media_title)
            .setItems(items.toTypedArray()) { _, which -> chooseState(rows[which]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseState(row: Row) {
        val states = intArrayOf(CloneMediaAccess.ALL, CloneMediaAccess.SELECTED, CloneMediaAccess.ASK)
        val current = states.indexOf(CloneMediaAccess.state(row.clone.userId, row.clone.packageName))
        AlertDialog.Builder(requireContext())
            .setTitle(row.name)
            .setSingleChoiceItems(states.map(::stateName).toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                val state = states[which]
                if (state == CloneMediaAccess.ALL && !SystemGallery.hasPermission(requireContext())) {
                    pendingAll = row.clone
                    galleryPermission.launch(SystemGallery.permissions(requireContext()))
                } else {
                    CloneMediaAccess.set(row.clone.userId, row.clone.packageName, state)
                    showClones()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.album_management, rootKey)
        findPreference<Preference>("clone_media_access")?.setOnPreferenceClickListener {
            showClones()
            true
        }
        findPreference<Preference>("selected_photos")?.setOnPreferenceClickListener {
            BlackBoxGalleryUserPicker.show(requireContext(), { group ->
                BlackBoxGalleryActivity.start(requireContext(), group, manageGrants = true)
            }, {})
            true
        }
    }

    override fun onResume() {
        super.onResume()
        (requireActivity() as SettingActivity).setPageTitle(getString(R.string.album_management))
    }
}
