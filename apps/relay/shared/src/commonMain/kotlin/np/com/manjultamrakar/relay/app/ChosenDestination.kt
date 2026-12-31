package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import np.com.manjultamrakar.relay.RelayStore
import np.com.manjultamrakar.relay.transfer.FileDestination

internal class ChosenDestination(
    private val platform: AppPlatform,
    private val store: () -> RelayStore,
    private val chosen: () -> String,
    private val unusable: (String) -> Unit,
) : FileDestination {
    private val lock = Mutex()
    private val opened = HashMap<String, FileDestination>()

    override suspend fun freeSpace(): Long? = current().second.freeSpace()

    override suspend fun open(key: String, path: String, size: Long): FileDestination.PartialFile {
        val note = "app-partial-$key"
        val startedIn = store().get(note)?.decodeToString()
        val (place, destination) = startedIn?.let { p -> at(p)?.let { p to it } } ?: current()
        val partial = destination.open(key, path, size)
        if (place != startedIn) {
            try {
                store().put(note, place.encodeToByteArray())
            } catch (e: Throwable) {
                partial.close()
                throw e
            }
        }
        return object : FileDestination.PartialFile by partial {
            override suspend fun commit() = partial.commit().also { store().remove(note) }

            override suspend fun discard() {
                partial.discard()
                store().remove(note)
            }
        }
    }

    private suspend fun current(): Pair<String, FileDestination> {
        val place = chosen()
        at(place)?.let { return place to it }
        unusable(place)
        return "" to platform.destination
    }

    private suspend fun at(place: String): FileDestination? = when {
        place.isEmpty() -> platform.destination
        !platform.canSaveIn(place) -> null
        else -> lock.withLock { opened.getOrPut(place) { platform.destinationIn(place) } }
    }
}
