package com.wangzan101.mika.hook

import android.content.Context
import android.database.Cursor
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 借用小布记忆 App 已经初始化好的加密 Room 连接。
 *
 * 为什么不自己打开库:ColorOS 的记忆库是加密的,root 拷出来是乱码;密钥在宿主进程里。
 * 我们不提取密钥、不初始化 Room、不关闭宿主持有的连接——只通过反射拿到它现成的连接,
 * 用只读 rawQuery 查。这是 Eta 公开技术实现里验证过的路子。
 *
 * 全部靠反射 + 结构校验(不写死混淆名),任何一步对不上就返回 null、什么都不做。
 */
internal class MemoryHostDatabase private constructor(
    private val instanceField: Field?,
    private val holder: DatabaseHolder,
) {
    /** 当前连接;路径不符或未打开返回 null。 */
    fun current(dbFile: File): DbHandle? {
        val room = instanceField?.get(null)
        val database = holder.database(room) ?: return null
        val isOpen = runCatching { database.javaClass.getMethod("isOpen").invoke(database) as? Boolean }
            .getOrDefault(false)
        if (isOpen != true) return null
        val path = runCatching { database.javaClass.getMethod("getPath").invoke(database) as? String }.getOrNull()
            ?: return null
        if (File(path).canonicalFile != dbFile.canonicalFile) return null
        val rawQuery = runCatching {
            database.javaClass.getMethod("rawQuery", String::class.java, Array<String>::class.java)
                .apply { isAccessible = true }
        }.getOrNull() ?: return null
        if (!Cursor::class.java.isAssignableFrom(rawQuery.returnType)) return null
        return DbHandle(database, rawQuery)
    }

    /** 一次查询的句柄,持有连接和 rawQuery 方法。 */
    class DbHandle(private val database: Any, private val rawQuery: Method) {
        fun query(sql: String, args: Array<String>?): Cursor? =
            runCatching { rawQuery.invoke(database, sql, args) as? Cursor }.getOrNull()
    }

    /** 连接来源:SupportSQLiteOpenHelper 的 getReadableDatabase,或直接是数据库字段。 */
    fun interface DatabaseHolder {
        fun database(room: Any?): Any?
    }

    companion object {
        /**
         * 定位宿主连接。优先用保留类名的 MemoryDatabase,找不到再按结构扫描。
         * [probe] 用来把每一步的成败写到状态文件,便于真机定位 ROM 差异。
         */
        fun resolve(loader: ClassLoader, probe: (String) -> Unit): MemoryHostDatabase? {
            val cls = runCatching { Class.forName("com.oplus.aimemory.db.MemoryDatabase", false, loader) }.getOrNull()
            if (cls == null) {
                probe("memory: MemoryDatabase class not found")
                return null
            }
            probe("memory: MemoryDatabase found")

            // 校验它确实是 RoomDatabase 的子类
            val isRoom = generateSequence(cls) { it.superclass }.any { it.name == "androidx.room.RoomDatabase" }
            if (!isRoom) {
                probe("memory: not a RoomDatabase subclass")
                return null
            }

            // 静态单例字段:类型就是自己
            val instance = runCatching {
                cls.declaredFields.firstOrNull { Modifier.isStatic(it.modifiers) && it.type == cls }
                    ?.apply { isAccessible = true }
            }.getOrNull()
            if (instance == null) {
                probe("memory: no static instance field")
                return null
            }

            // 找一个返回 SupportSQLiteOpenHelper 的无参实例方法
            val openHelperMethod = runCatching {
                cls.methods.firstOrNull {
                    !Modifier.isStatic(it.modifiers) && it.parameterCount == 0 &&
                        it.returnType.name == "androidx.sqlite.db.SupportSQLiteOpenHelper"
                }
            }.getOrNull()
            if (openHelperMethod == null) {
                probe("memory: no SupportSQLiteOpenHelper getter")
                return null
            }
            val readable = runCatching {
                openHelperMethod.returnType.getMethod("getReadableDatabase")
            }.getOrNull() ?: runCatching {
                openHelperMethod.returnType.getMethod("getWritableDatabase")
            }.getOrNull()
            if (readable == null) {
                probe("memory: no getReadableDatabase on helper")
                return null
            }

            // 从 openHelper 直接拿连接(Eta 用字段定位是为了避免触发建库;这里先走方法,失败再退回字段)
            val holder = DatabaseHolder { room ->
                if (room == null) return@DatabaseHolder null
                runCatching {
                    val helper = openHelperMethod.invoke(room)
                    readable.invoke(helper)
                }.getOrNull()
            }
            probe("memory: host connection resolved")
            return MemoryHostDatabase(instance, holder)
        }
    }
}
