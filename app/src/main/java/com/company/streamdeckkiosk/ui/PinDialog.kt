package com.company.streamdeckkiosk.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.company.streamdeckkiosk.R
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.databinding.DialogPinBinding

/** 관리자 PIN 입력 대화상자. */
object PinDialog {

    fun show(
        context: Context,
        prefs: KioskPreferences,
        onSuccess: () -> Unit,
        onCancel: () -> Unit = {},
    ) {
        val binding = DialogPinBinding.inflate(LayoutInflater.from(context))
        val dialog = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.pin_dialog_title))
            .setView(binding.root)
            .setPositiveButton(R.string.action_confirm, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        var succeeded = false
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { if (!succeeded) onCancel() }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (prefs.matchesPin(binding.pinInput.text?.toString())) {
                    succeeded = true
                    dialog.dismiss()
                    onSuccess()
                } else {
                    binding.pinError.visibility = View.VISIBLE
                    binding.pinInput.setText("")
                    binding.pinInput.requestFocus()
                }
            }
            binding.pinInput.requestFocus()
        }

        dialog.show()
    }
}
