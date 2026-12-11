package com.devineai.zerophitriage.wear

import com.devineai.zerophitriage.data.TriageDatabase
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Receives live Chaos Eye fault injections over Bluetooth from Pixel Watch 5,
 * runs the real TraceShield firewall/verifier/retracer engines, records a SHA-256
 * Room audit entry, notifies the foreground UI, and returns a tactile BLE ACK to the wrist.
 */
class ChaosEyePhoneListenerService : WearableListenerService() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onMessageReceived(messageEvent: MessageEvent) {
    val liveEvent = ChaosEyeFaultRunner.execute(
      path = messageEvent.path,
      wirePayload = messageEvent.data
    ) ?: run {
      super.onMessageReceived(messageEvent)
      return
    }

    ChaosEyePhoneBus.emit(liveEvent)

    serviceScope.launch {
      liveEvent.auditEntity?.let { entity ->
        runCatching {
          TriageDatabase.getInstance(applicationContext).auditDao().insert(entity)
        }
      }
      runCatching {
        val ackBytes = ChaosEyeFaultRunner.encodeWireAck(liveEvent)
        Tasks.await(
          Wearable.getMessageClient(applicationContext).sendMessage(
            messageEvent.sourceNodeId,
            ChaosEyeFaultRunner.PATH_ACK,
            ackBytes
          ),
          2_000L,
          TimeUnit.MILLISECONDS
        )
      }
    }
  }

  override fun onDestroy() {
    serviceScope.cancel()
    super.onDestroy()
  }
}
