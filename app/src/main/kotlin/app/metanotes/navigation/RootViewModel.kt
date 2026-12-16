package app.metanotes.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.data.NotesRepository
import app.metanotes.data.TasksRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.sync.SyncScheduler
import app.metanotes.tasks.TaskTicks
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Whether there is an account yet; decides between the setup screen and the notes. */
sealed interface RootState {
    data object Loading : RootState
    data object NoAccount : RootState
    data class Ready(val account: AccountEntity) : RootState
}

@HiltViewModel
class RootViewModel @Inject constructor(private val repo: NotesRepository, private val sync: SyncScheduler, val ticks: TaskTicks, tasks: TasksRepository) : ViewModel() {
    val state: StateFlow<RootState> = repo.currentAccount
        .map { if (it == null) RootState.NoAccount else RootState.Ready(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, RootState.Loading)

    init {
        // A note or task deleted just before the app was closed (while Undo was offered) is removed for good now.
        viewModelScope.launch {
            repo.finishDeletes()
            tasks.finishDeletes()
        }
        // A server account that was already there when the app opened: bring its notes up to date.
        // (A new login starts its own first sync. Background sync runs from WorkManager, see SyncScheduler.)
        viewModelScope.launch {
            if (repo.currentAccount.first()?.type == AccountType.NEXTCLOUD) sync.syncOnOpen()
        }
    }

    /** "You're not on Wi-Fi. Sync once anyway?", asked over whatever screen is open. */
    val askWithoutWifi: StateFlow<Boolean> = sync.askWithoutWifi

    fun answerWithoutWifi(yes: Boolean) = sync.answerWithoutWifi(yes)

    fun useLocal() {
        viewModelScope.launch { repo.createLocalAccount() }
    }
}
