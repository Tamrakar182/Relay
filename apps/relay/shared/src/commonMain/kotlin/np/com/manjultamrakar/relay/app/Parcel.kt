package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.Transfer
import np.com.manjultamrakar.relay.transfer.TransferStatus
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal val noCode = MutableStateFlow<String?>(null)

interface Parcel {
    val id: String
    val device: String
    val outgoing: Boolean
    val peer: String? get() = null
    val files: List<OfferedFile>
    val status: StateFlow<TransferStatus>
    val savedTo: StateFlow<List<String>>
    val code: StateFlow<String?> get() = noCode
    val canPause: Boolean get() = false
    fun pause() {}
    fun resume() {}
    fun cancel()
}

internal class RelayParcel(val transfer: Transfer, private val name: () -> String) : Parcel {
    override val id get() = transfer.id
    override val device get() = name()
    override val outgoing get() = transfer.outgoing
    override val peer get() = transfer.device.value
    override val files get() = transfer.files
    override val status get() = transfer.status
    override val savedTo get() = transfer.savedTo
    override val canPause get() = transfer.outgoing
    override fun pause() = transfer.pause()
    override fun resume() = transfer.resume()
    override fun cancel() = transfer.cancel()
}

internal class Progress(total: Long) {
    private val state = MutableStateFlow(TransferStatus(Phase.Waiting, bytesTotal = total))
    private var since = TimeSource.Monotonic.markNow()
    private var recent = 0L
    val status = state.asStateFlow()

    fun start() {
        since = TimeSource.Monotonic.markNow()
        state.update { if (it.phase == Phase.Waiting) it.copy(phase = Phase.Active) else it }
    }

    fun moved(bytes: Int) {
        recent += bytes
        val time = since.elapsedNow()
        val rate = if (time < 500.milliseconds) null else (recent * 1_000_000 / time.inWholeMicroseconds).also {
            recent = 0
            since = TimeSource.Monotonic.markNow()
        }
        state.update { s ->
            if (s.phase.isFinal) s else s.copy(
                bytesDone = s.bytesDone + bytes,
                bytesPerSecond = when {
                    rate == null -> s.bytesPerSecond
                    s.bytesPerSecond == 0L -> rate
                    else -> (s.bytesPerSecond * 3 + rate) / 4
                },
            )
        }
    }

    fun fileDone() = state.update { it.copy(filesDone = it.filesDone + 1) }

    fun end(phase: Phase, error: RelayError? = null) = state.update {
        if (it.phase.isFinal) it else it.copy(phase = phase, error = error, bytesPerSecond = 0, bytesDone = if (phase == Phase.Completed) it.bytesTotal else it.bytesDone)
    }
}
