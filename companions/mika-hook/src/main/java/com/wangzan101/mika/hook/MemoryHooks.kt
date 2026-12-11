package com.wangzan101.mika.hook

import android.content.ContentProvider
import android.database.Cursor
import android.os.Binder
import android.os.Bundle
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.io.File

/**
 * 小布记忆的进程内只读查询桥。
 *
 * hook `DataShareProvider.call(String,String,Bundle)`,只认我们约定的 method,
 * 只接受 root(uid 0) 调用,借[宿主的加密连接][MemoryHostDatabase]查询,结果塞回 Bundle。
 * 其它 method / 其它调用方一律放行给小布原逻辑——不干扰小布自己用这个 provider。
 */
internal class MemoryHooks(
    private val module: XposedModule,
    private val say: (String) -> Unit,
) {
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    @Volatile private var host: MemoryHostDatabase? = null

    fun install(loader: ClassLoader) {
        val cls = runCatching { Class.forName(MemoryBridge.PROVIDER_CLASS, false, loader) }.getOrNull()
        if (cls == null) { say("memory: provider class not found, skip"); return }
        val call = runCatching {
            cls.getMethod("call", String::class.java, String::class.java, Bundle::class.java)
        }.getOrNull()
        if (call == null) { say("memory: call method not found, skip"); return }

        // 宿主连接懒解析:provider 被加载时数据库可能还没初始化,等第一次查询再拿
        runCatching {
            module.hook(call).setId("mika-memory-call").intercept { chain -> onCall(chain) }
                .also { handles += it }
        }.onFailure { say("memory: hook failed ${it.javaClass.simpleName}") }
            .onSuccess { say("memory: provider call hooked") }
    }

    private fun onCall(chain: XposedInterface.Chain): Any? {
        val method = chain.args.getOrNull(0) as? String
        if (method != MemoryBridge.METHOD) return chain.proceed()

        // 只认 root。小布自己或其它 App 用这个 provider 时调用方 uid 不是 0,直接放行。
        if (Binder.getCallingUid() != 0) {
            say("memory: caller uid=${Binder.getCallingUid()} rejected")
            return chain.proceed()
        }
        val req = MemoryBridge.decodeRequest(chain.args.getOrNull(1) as? String)
        if (req == null) { say("memory: bad request"); return bundle(err("COLOROS_MEMORY_REQUEST_INVALID")) }

        val provider = chain.thisObject as? ContentProvider
        val ctx = provider?.context
        if (ctx == null) return bundle(err("COLOROS_MEMORY_CONTEXT_UNAVAILABLE"))

        // 拿到数据库文件:用 provider 自己的 context(指向小布记忆的私有目录)
        val dbFile = runCatching { ctx.getDatabasePath(MemoryBridge.DATABASE_NAME) }.getOrNull()
        if (dbFile == null || !dbFile.isFile) {
            say("memory: db file missing ${dbFile?.absolutePath}")
            return bundle(err("COLOROS_MEMORY_DATABASE_MISSING"))
        }

        val identity = Binder.clearCallingIdentity()
        try {
            if (host == null) host = MemoryHostDatabase.resolve(ctx.classLoader) { say(it) }
            val h = host ?: return bundle(err("COLOROS_MEMORY_HOST_UNAVAILABLE"))
            val handle = h.current(dbFile) ?: return bundle(err("COLOROS_MEMORY_NOT_READY"))

            val reader = object : MemoryQuery.Reader {
                override fun columns(table: String): Set<String> {
                    val c = handle.query("PRAGMA table_info(${MemoryQueryQ(table)})", null) ?: return emptySet()
                    return c.use { cur ->
                        val idx = cur.getColumnIndex("name")
                        if (idx < 0) return@use emptySet()
                        val set = mutableSetOf<String>()
                        while (cur.moveToNext()) set += runCatching { cur.getString(idx) }.getOrNull() ?: ""
                        set
                    }
                }
                override fun query(sql: String, args: Array<String>?): MemoryQuery.Rows =
                    wrap(handle.query(sql, args)) ?: EmptyRows
            }
            val json = MemoryQuery.execute(reader, req.operation, req)
            val encoded = MemoryBridge.encodeResponse(json)
                ?: return bundle(err("COLOROS_MEMORY_RESULT_TOO_LARGE"))
            say("memory: query ${req.operation} ok (${json.length}B)")
            return bundle(encoded)
        } catch (t: Throwable) {
            say("memory: query failed ${t.javaClass.simpleName}")
            return bundle(err("COLOROS_MEMORY_QUERY_FAILED"))
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun bundle(encoded: String): Bundle = Bundle().apply {
        putString(MemoryBridge.RESULT_KEY, encoded)
    }

    private fun err(code: String): String = "{\"ok\":false,\"code\":\"$code\"}"

    fun uninstall() {
        handles.forEach { runCatching { it.unhook() } }
        handles.clear()
    }

    /** 把 Android Cursor 包成 MemoryQuery.Rows。 */
    private fun wrap(cursor: Cursor?): MemoryQuery.Rows? {
        if (cursor == null) return null
        return object : MemoryQuery.Rows {
            override fun next() = cursor.moveToNext()
            override fun names(): List<String> = (0 until cursor.columnCount).map { cursor.getColumnName(it) }
            override fun string(i: Int): String? = cursor.getString(i)
            override fun longValue(i: Int): Long = cursor.getLong(i)
            override fun double(i: Int): Double = cursor.getDouble(i)
            override fun isNull(i: Int): Boolean = cursor.isNull(i)
            override fun kind(i: Int): Int = when (cursor.getType(i)) {
                Cursor.FIELD_TYPE_INTEGER -> 1
                Cursor.FIELD_TYPE_FLOAT -> 2
                Cursor.FIELD_TYPE_STRING -> 3
                else -> 0
            }
            override fun close() = cursor.close()
        }
    }

    private object EmptyRows : MemoryQuery.Rows {
        override fun next() = false
        override fun names() = emptyList<String>()
        override fun string(i: Int) = null
        override fun longValue(i: Int) = 0L
        override fun double(i: Int) = 0.0
        override fun isNull(i: Int) = true
        override fun kind(i: Int) = 0
        override fun close() = Unit
    }
}

/** PRAGMA 的表名也要转义,但不能带引号里的句号;这里简单包裹。 */
private fun MemoryQueryQ(table: String): String = "\"${table.replace("\"", "\"\"")}\""
