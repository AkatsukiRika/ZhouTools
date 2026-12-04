package database.agent

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

internal const val AGENT_DATABASE_NAME = "agent_conversations.db"

@Database(
    entities = [
        AgentConversationEntity::class,
        AgentMessageEntity::class
    ],
    version = 1,
    exportSchema = true
)
@ConstructedBy(AgentDatabaseConstructor::class)
abstract class AgentDatabase : RoomDatabase() {
    abstract fun agentDao(): AgentDao
}

@Suppress("KotlinNoActualForExpect")
expect object AgentDatabaseConstructor : RoomDatabaseConstructor<AgentDatabase> {
    override fun initialize(): AgentDatabase
}

expect fun getAgentDatabaseBuilder(): RoomDatabase.Builder<AgentDatabase>

object AgentDatabaseProvider {
    val database: AgentDatabase by lazy {
        getAgentDatabaseBuilder()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }
}
