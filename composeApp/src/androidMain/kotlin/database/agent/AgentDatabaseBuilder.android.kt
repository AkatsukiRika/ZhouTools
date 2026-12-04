package database.agent

import android.annotation.SuppressLint
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.tangping.zhoujiang.MainActivity

@SuppressLint("StaticFieldLeak")
object AgentDatabaseAndroidBase {
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    internal fun requireContext(): Context {
        return appContext
            ?: MainActivity.context?.applicationContext
            ?: throw IllegalStateException("Android Context must be initialized before opening AgentDatabase!")
    }
}

actual fun getAgentDatabaseBuilder(): RoomDatabase.Builder<AgentDatabase> {
    val context = AgentDatabaseAndroidBase.requireContext()
    val dbFile = context.getDatabasePath(AGENT_DATABASE_NAME)
    return Room.databaseBuilder<AgentDatabase>(
        context = context,
        name = dbFile.absolutePath
    )
}
