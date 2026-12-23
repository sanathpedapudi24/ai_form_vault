package com.aiformvault

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.assist.AssistStructure.ViewNode
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

/**
 * System-wide autofill (FR-AUTO). Offers only shareable facts (never Aadhaar, passport, voter ID, DL, vehicle numbers),
 * only for fields it can confidently match, and only as a suggestion the user taps (FR-AUTO-04/05).
 * Everything stays on the device: autofill is a local OS mechanism, not a network call.
 */
class VaultAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, signal: CancellationSignal, callback: FillCallback) {
        try {
            if (signal.isCanceled || request.fillContexts.isEmpty()) return callback.onSuccess(null)
        val structure = request.fillContexts.last().structure
        val lock = Lock(this)
        if (!lock.autofill || structure.activityComponent.packageName == packageName) return callback.onSuccess(null)
        val facts = runCatching { bestFacts(Store.load(this)) }.getOrDefault(emptyMap()).filterKeys { it.shareable }
        if (facts.isEmpty()) return callback.onSuccess(null)

        val matches = linkedMapOf<AutofillId, AutofillValue>()
        val matchedKeys = linkedMapOf<AutofillId, FactKey>()
        val authMatches = linkedMapOf<AutofillId, FactKey>()
        fun walk(n: ViewNode) {
            val id = n.autofillId
            val variation = n.inputType and InputType.TYPE_MASK_VARIATION
            val password = variation in setOf(
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            ) || n.autofillHints.orEmpty().any { matchAutofillField(it, null) == null && it.contains("password", true) }
            val labels = listOfNotNull(n.hint, n.idEntry, n.contentDescription?.toString())
            val htmlHints = n.htmlInfo?.attributes?.filter { it.first in setOf("name", "id", "label", "placeholder", "autocomplete") }
                ?.map { it.second }.orEmpty()
            if (id != null && n.autofillType in setOf(View.AUTOFILL_TYPE_TEXT, View.AUTOFILL_TYPE_LIST) && !password) {
                val key = (n.autofillHints.orEmpty().asList() + htmlHints).firstNotNullOfOrNull { hint ->
                    matchAutofillField(hint, labels.firstOrNull())
                } ?: labels.firstNotNullOfOrNull { label -> matchAutofillField(null, label) }
                val v = key?.let { facts[it] }
                if (v != null) when (n.autofillType) {
                    View.AUTOFILL_TYPE_TEXT -> { matches[id] = AutofillValue.forText(v); matchedKeys[id] = key!!; authMatches[id] = key }
                    else -> n.autofillOptions?.map { it.toString().trim() }?.let { opts ->
                        autofillOptionIndex(v, opts)?.let { i -> matches[id] = AutofillValue.forList(i); matchedKeys[id] = key!! }
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChildAt(i))
        }
        for (i in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(i).rootViewNode)
        if (matches.isEmpty()) return callback.onSuccess(null)

        val label = RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
            setTextViewText(android.R.id.text1, "Fill ${matches.size} field${if (matches.size > 1) "s" else ""} from AI Form & Vault")
        }
        @Suppress("DEPRECATION") // Presentations builder needs API 33; minSdk is 26.
        val ds = if (lock.hasPin) {
            if (authMatches.isEmpty()) return callback.onSuccess(null)
            val auth = Intent(this, AutofillAuthActivity::class.java).apply {
                val ids = ArrayList<ByteArray>()
                authMatches.keys.forEach { id ->
                    val parcel = android.os.Parcel.obtain()
                    id.writeToParcel(parcel, 0)
                    ids += parcel.marshall()
                    parcel.recycle()
                }
                putExtra(AutofillAuthActivity.EXTRA_IDS, ids)
                putExtra(AutofillAuthActivity.EXTRA_KEYS, authMatches.values.map { it.name }.toTypedArray())
            }
            val pending = PendingIntent.getActivity(this, System.currentTimeMillis().toInt(), auth,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            Dataset.Builder(label).setAuthentication(pending.intentSender).build()
        } else Dataset.Builder(label).apply { matches.forEach { (id, v) -> setValue(id, v) } }.build()
        callback.onSuccess(FillResponse.Builder().addDataset(ds).build())
        } catch (e: Exception) {
            callback.onFailure("Autofill couldn't read the vault")
        }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) = callback.onSuccess()
}

class AutofillAuthActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        showPinPrompt()
    }

    private fun showPinPrompt() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            hint = "4-digit PIN"
        }
        AlertDialog.Builder(this)
            .setTitle("Unlock AI Form & Vault")
            .setMessage("Confirm your PIN to fill these fields")
            .setView(input)
            .setNegativeButton("Cancel") { _, _ -> setResult(RESULT_CANCELED); finish() }
            .setPositiveButton("Unlock", null)
            .setOnCancelListener { setResult(RESULT_CANCELED); finish() }
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        if (!Lock(this).check(input.text.toString())) {
                            input.error = "Incorrect PIN"
                            return@setOnClickListener
                        }
                        returnDataset()
                    }
                }
                dialog.show()
                dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            }
    }

    private fun returnDataset() {
        val idBytes = intent.getSerializableExtra(EXTRA_IDS) as? ArrayList<ByteArray> ?: arrayListOf()
        val ids = idBytes.mapNotNull { bytes -> runCatching {
            val parcel = android.os.Parcel.obtain()
            parcel.unmarshall(bytes, 0, bytes.size); parcel.setDataPosition(0)
            val id = AutofillId.CREATOR.createFromParcel(parcel)
            parcel.recycle()
            id
        }.getOrNull() }
        val keys = intent.getStringArrayExtra(EXTRA_KEYS).orEmpty()
        val facts = runCatching { bestFacts(Store.load(this)) }.getOrNull()
        if (ids.size != idBytes.size || ids.size != keys.size || facts == null) {
            Toast.makeText(this, "Couldn't read the vault", Toast.LENGTH_SHORT).show()
            setResult(RESULT_CANCELED); finish(); return
        }
        val label = RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
            setTextViewText(android.R.id.text1, "AI Form & Vault")
        }
        val builder = Dataset.Builder(label)
        val resolved = keys.zip(ids).mapNotNull { (keyName, id) ->
            val key = runCatching { FactKey.valueOf(keyName) }.getOrNull() ?: return@mapNotNull null
            val value = facts[key]?.takeIf { key.shareable } ?: return@mapNotNull null
            id to value
        }
        if (resolved.size != ids.size || resolved.isEmpty()) { setResult(RESULT_CANCELED); finish(); return }
        resolved.forEach { (id, value) -> builder.setValue(id, AutofillValue.forText(value)) }
        setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, builder.build()))
        finish()
    }

    companion object {
        const val EXTRA_IDS = "autofill.ids"
        const val EXTRA_KEYS = "autofill.keys"
    }
}

/** Daily check: one local notification as each document crosses 90, 30, 7 and 0 days before expiry. */
class ExpiryWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        if (!Lock(ctx).reminders) return Result.success()
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33) return Result.success()
        val sent = ctx.getSharedPreferences("reminded", Context.MODE_PRIVATE)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("expiry", "Document expiry", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val today = LocalDate.now()
        for (d in Store.load(ctx).documents) {
            val left = d.expiry()?.let { ChronoUnit.DAYS.between(today, it) } ?: continue
            val threshold = listOf(0L, 7L, 30L, 90L).firstOrNull { left <= it } ?: continue
            val tag = "${d.id}_$threshold"
            if (sent.getBoolean(tag, false)) continue
            val text = if (left < 0) "Expired ${-left} days ago" else if (left == 0L) "Expires today" else "Expires in $left days"
            nm.notify(tag.hashCode(), NotificationCompat.Builder(ctx, "expiry")
                .setSmallIcon(R.drawable.ic_stat).setContentTitle(d.title).setContentText("$text. Time to renew.")
                .setContentIntent(open).setAutoCancel(true).build())
            sent.edit().putBoolean(tag, true).apply()
        }
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) = WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            "expiry", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<ExpiryWorker>(1, TimeUnit.DAYS).build()
        )
    }
}
