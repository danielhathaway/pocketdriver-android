package com.example.wifibluetoothrecorder

import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun AppCompatActivity.showPrivacyPolicy() {
    val html = assets.open("privacy-policy.html").bufferedReader().use { it.readText() }
    val policyBody = html.substringAfter("</h1>").substringBefore("</main>").trim()
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(R.string.privacy_policy)
        .setMessage(HtmlCompat.fromHtml(policyBody, HtmlCompat.FROM_HTML_MODE_LEGACY))
        .setPositiveButton(R.string.about_action, null)
        .show()
    dialog.findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance()
}
