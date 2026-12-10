package io.github.icexxl.etax.enhance.mcp

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.mcp.McpServerManager
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.toDomain
import io.github.mangi.eta.data.db.toEntity
import io.github.mangi.eta.data.model.McpAuthConfig
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpSecretPlacement
import io.github.mangi.eta.data.model.McpServerSetting
import java.net.InetSocketAddress
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpEntitiesMigrationTest {
    @Test
    fun migration30To31PreservesExistingServersAndRoundTripsNewFields() {
        val context = RuntimeEnvironment.getApplication() as Context
        val dbName = "mcp-mig-${UUID.randomUUID()}.db"

        // Create authentic current Room tables first, then downgrade sqlite file to exact v30 mcp_servers schema.
        val bootstrap = Room.databaseBuilder(context, EtaDatabase::class.java, dbName).build()
        bootstrap.openHelper.writableDatabase
        bootstrap.close()

        val dbPath = context.getDatabasePath(dbName).path
        SQLiteDatabase.openDatabase(dbPath, null, SQLiteDatabase.OPEN_READWRITE).use { sqlDb ->
            sqlDb.execSQL("DROP TABLE mcp_servers")
            sqlDb.execSQL(
                "CREATE TABLE mcp_servers (" +
                    "id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, url TEXT NOT NULL, " +
                    "enabled INTEGER NOT NULL, protocol_mode TEXT NOT NULL, authorization_type TEXT NOT NULL, " +
                    "tools_json TEXT NOT NULL, enabled_tool_names_json TEXT NOT NULL, created_at INTEGER NOT NULL, " +
                    "sort_order INTEGER NOT NULL, last_refreshed_at INTEGER, last_protocol_version TEXT, " +
                    "tools_expire_at INTEGER, tools_truncation_reason TEXT)",
            )
            sqlDb.execSQL(
                "INSERT INTO mcp_servers (id, name, url, enabled, protocol_mode, " +
                    "authorization_type, tools_json, enabled_tool_names_json, created_at, " +
                    "sort_order, last_refreshed_at, last_protocol_version, tools_expire_at, " +
                    "tools_truncation_reason) VALUES " +
                    "('legacy-1', 'Legacy', 'https://example.com/mcp', 1, 'auto', 'bearer', " +
                    "'[]', '[]', 100, 0, 200, '2026-07-28', null, null)",
            )
            sqlDb.version = 30
        }

        val db = Room.databaseBuilder(context, EtaDatabase::class.java, dbName)
            .addMigrations(EtaDatabase.MIGRATION_30_31)
            .build()
        try {
            val loadedLegacy = runBlocking(Dispatchers.IO) {
                db.mcpServerDao().serverById("legacy-1")!!.toDomain()
            }
            assertEquals("legacy-1", loadedLegacy.id)
            assertEquals(McpAuthorizationType.BEARER, loadedLegacy.authorizationType)
            assertEquals("", loadedLegacy.presetId)
            assertEquals(McpAuthConfig(), loadedLegacy.authConfig)
            assertTrue(loadedLegacy.approvalOverrides.isEmpty())

            val custom = McpServerSetting(
                id = "amap-1",
                name = "Amap",
                url = "https://mcp.amap.com/mcp",
                authorizationType = McpAuthorizationType.API_KEY,
                presetId = "amap",
                authConfig = McpAuthConfig(
                    placement = McpSecretPlacement.QUERY,
                    paramName = "key",
                    valuePrefix = "",
                ),
                approvalOverrides = mapOf("route" to false, "delete_fav" to true),
            )
            runBlocking(Dispatchers.IO) {
                db.mcpServerDao().insert(custom.toEntity())
            }
            val roundTripped = runBlocking(Dispatchers.IO) {
                db.mcpServerDao().serverById("amap-1")!!.toDomain()
            }
            assertEquals("amap", roundTripped.presetId)
            assertEquals(McpSecretPlacement.QUERY, roundTripped.authConfig.placement)
            assertEquals("key", roundTripped.authConfig.paramName)
            assertEquals(mapOf("route" to false, "delete_fav" to true), roundTripped.approvalOverrides)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun discoverPrunesOrphanApprovalOverridesForRemovedTools() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp") { exchange: HttpExchange ->
                val body = """{"jsonrpc":"2.0","id":1,"result":{"resultType":"complete","tools":[{"name":"keep_tool","inputSchema":{"type":"object"}}]}}"""
                exchange.responseHeaders.set("Content-Type", "application/json")
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
        try {
            val initial = McpServerSetting(
                id = "srv",
                name = "Srv",
                url = "http://127.0.0.1:${server.address.port}/mcp",
                enabledToolNames = setOf("keep_tool", "gone_tool"),
                approvalOverrides = mapOf("keep_tool" to true, "gone_tool" to false),
            )
            val updated = McpServerManager.discover(initial, bearerToken = null)
            assertEquals(setOf("keep_tool"), updated.enabledToolNames)
            assertEquals(mapOf("keep_tool" to true), updated.approvalOverrides)
            assertFalse(updated.approvalOverrides.containsKey("gone_tool"))
        } finally {
            server.stop(0)
        }
    }
}
