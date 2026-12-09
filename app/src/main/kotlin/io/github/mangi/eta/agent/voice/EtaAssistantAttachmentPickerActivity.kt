package io.github.mangi.eta.agent.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

internal enum class AssistantAttachmentPick { IMAGE, FILE, FOLDER }

internal class EtaAssistantAttachmentPickerActivity : ComponentActivity() {
    private class PickerSession : ViewModel() {
        var launched = false
        var resultDispatched = false
        val consumed = CompletableDeferred<Unit>()
    }

    private val session: PickerSession by viewModels {
        viewModelFactory { initializer { PickerSession() } }
    }
    private var requestId: String? = null
    private var pick: AssistantAttachmentPick? = null
    private var ready = false

    private val imagePicker = activityResultRegistry.register(
        "assistant.attachment.image", this, ActivityResultContracts.PickMultipleVisualMedia(),
    ) { dispatchResult(it) }
    private val filePicker = activityResultRegistry.register(
        "assistant.attachment.file", this, ActivityResultContracts.OpenMultipleDocuments(),
    ) { dispatchResult(it) }
    private val folderPicker = activityResultRegistry.register(
        "assistant.attachment.folder", this, ActivityResultContracts.OpenDocumentTree(),
    ) { dispatchResult(listOfNotNull(it)) }

    // Back in the external picker still cancels normally. Once it returns a result,
    // keep this activity (and its temporary URI grants) alive until consumption ends.
    private val waitForConsumptionOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_REQUEST_ID)?.takeIf { it.isNotBlank() }
        requestId = id
        val pickName = intent.getStringExtra(EXTRA_PICK)
        pick = AssistantAttachmentPick.entries.firstOrNull { it.name == pickName }
        if (id == null || pick == null) {
            finish()
            return
        }

        session.launched = session.launched || savedInstanceState?.getBoolean(STATE_LAUNCHED) == true
        waitForConsumptionOnBack.isEnabled = session.resultDispatched
        onBackPressedDispatcher.addCallback(this, waitForConsumptionOnBack)
        lifecycleScope.launch {
            session.consumed.await()
            finish()
        }

        // The service already owns this result. A recreated activity only waits for
        // consumption; it must not re-arm the overlay or launch another picker.
        if (session.resultDispatched) return
        ready = try {
            EtaAssistantOverlayService.onAttachmentPickerReady(id)
        } catch (e: Exception) {
            Log.w(TAG, "Attachment picker readiness check failed", e)
            false
        }
        if (!ready) finish()
    }

    override fun onPostResume() {
        super.onPostResume()
        if (!ready || isFinishing || session.launched || session.resultDispatched) return
        session.launched = true
        try {
            when (checkNotNull(pick)) {
                AssistantAttachmentPick.IMAGE -> imagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
                AssistantAttachmentPick.FILE -> filePicker.launch(arrayOf("*/*"))
                AssistantAttachmentPick.FOLDER -> folderPicker.launch(null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not launch attachment picker", e)
            dispatchResult(emptyList())
        }
    }

    private fun dispatchResult(uris: List<Uri>) {
        val id = requestId ?: return
        if (!ready || isFinishing || session.resultDispatched) return
        session.resultDispatched = true
        waitForConsumptionOnBack.isEnabled = true
        // Do not capture the activity in the service's callback. The retained signal
        // wakes the current instance on its lifecycle scope, even after rotation.
        val consumed = session.consumed
        try {
            EtaAssistantOverlayService.onAttachmentPickerResult(id, uris) { consumed.complete(Unit) }
        } catch (e: Exception) {
            Log.w(TAG, "Attachment picker result handoff failed", e)
            consumed.complete(Unit)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_LAUNCHED, session.launched)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        val id = requestId ?: return
        if (isFinishing) {
            try {
                EtaAssistantOverlayService.onAttachmentPickerClosed(id)
            } catch (e: Exception) {
                Log.w(TAG, "Attachment picker close notification failed", e)
            }
        }
    }

    companion object {
        private const val TAG = "EtaAttachmentPicker"
        private const val EXTRA_REQUEST_ID = "assistant_attachment_request_id"
        private const val EXTRA_PICK = "assistant_attachment_pick"
        private const val STATE_LAUNCHED = "assistant_attachment_picker_launched"

        fun intent(context: Context, requestId: String, pick: AssistantAttachmentPick): Intent =
            Intent(context, EtaAssistantAttachmentPickerActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                )
                .putExtra(EXTRA_REQUEST_ID, requestId)
                .putExtra(EXTRA_PICK, pick.name)
    }
}
