package app.homing.data

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Reads and changes the single [SafetyStateEntity] row. Each change is read-modify-write under one lock. */
object SafetyStore {
    private val lock = Mutex()

    suspend fun get(context: Context): SafetyStateEntity = HomingDatabase.get(context).dao().safetyState() ?: SafetyStateEntity()

    fun flow(context: Context): Flow<SafetyStateEntity> =
        HomingDatabase.get(context).dao().safetyStateFlow().map { it ?: SafetyStateEntity() }

    suspend fun update(context: Context, change: (SafetyStateEntity) -> SafetyStateEntity): SafetyStateEntity =
        update(HomingDatabase.get(context).dao(), change)

    suspend fun update(dao: HomingDao, change: (SafetyStateEntity) -> SafetyStateEntity): SafetyStateEntity = lock.withLock {
        val before = dao.safetyState() ?: SafetyStateEntity()
        val after = change(before)
        if (after != before) dao.saveSafetyState(after)
        after
    }

    /** Safety events are timed to the whole second, so the same event arriving by internet and by text matches. */
    fun wholeSecond(time: Long) = time / 1000 * 1000
}
